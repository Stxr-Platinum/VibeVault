package com.vibevault.app.core.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.vibevault.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private const val LATEST_RELEASE_URL = "https://api.github.com/repos/Stxr-Platinum/VibeVault/releases/latest"

data class ChangelogItem(val title: String, val description: String? = null)

data class AppRelease(
    val versionName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
    val publishedAt: String,
    val changelog: List<ChangelogItem>,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val release: AppRelease?) : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState
    data class Ready(val release: AppRelease, val file: File) : UpdateState

    /** [release] is set when the download failed, so it can be tried again without a new check. */
    data class Failed(val message: String, val release: AppRelease? = null) : UpdateState
}

/** The release this state offers to install, if any. */
val UpdateState.newRelease: AppRelease?
    get() = when (this) {
        is UpdateState.Available -> release
        is UpdateState.Downloading -> release
        is UpdateState.Ready -> release
        is UpdateState.Failed -> release
        UpdateState.Idle, UpdateState.Checking, is UpdateState.UpToDate -> null
    }

/** Carries a message meant for the user. */
private class UpdateException(message: String) : IOException(message)

/** Reads GitHub's "latest release" answer; throws when it holds no version or no APK. */
internal fun parseRelease(json: String): AppRelease {
    val release = JSONObject(json)
    val version = Regex("^v?(\\d+(\\.\\d+)*)", RegexOption.IGNORE_CASE).find(release.getString("tag_name"))
        ?: throw UpdateException("The latest release has no version number")
    val assets = release.getJSONArray("assets")
    val apk = (0 until assets.length()).map(assets::getJSONObject)
        .firstOrNull { it.getString("name").endsWith(".apk", ignoreCase = true) }
        ?: throw UpdateException("The latest release has no APK")
    return AppRelease(
        versionName = version.groupValues[1],
        downloadUrl = apk.getString("browser_download_url"),
        sizeBytes = apk.getLong("size"),
        sha256 = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
        publishedAt = release.optString("published_at"),
        changelog = parseChangelog(if (release.isNull("body")) "" else release.optString("body")),
    )
}

/** Headings and list lines each start an item, "Title: text" splits, and other lines continue the item above. */
internal fun parseChangelog(notes: String): List<ChangelogItem> {
    val items = mutableListOf<ChangelogItem>()
    for (line in notes.lines().map(String::trim)) {
        val text = line.trimStart('#', '-', '*', '•', ' ').replace("**", "").replace("`", "")
        if (text.isEmpty()) continue
        if (items.isEmpty() || line.first() in "#-*•") {
            items += ChangelogItem(
                title = text.substringBefore(": "),
                description = text.substringAfter(": ", "").ifEmpty { null },
            )
        } else {
            val last = items.removeAt(items.lastIndex)
            items += last.copy(description = listOfNotNull(last.description, text).joinToString("\n"))
        }
    }
    return items
}

internal fun isNewerVersion(candidate: String, current: String): Boolean {
    val new = candidate.split('.').map { it.toIntOrNull() ?: 0 }
    val old = current.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(new.size, old.size)) {
        val difference = new.getOrElse(i) { 0 }.compareTo(old.getOrElse(i) { 0 })
        if (difference != 0) return difference > 0
    }
    return false
}

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
) {
    // Its own scope, so a download goes on when the user leaves the screen.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    @Volatile
    private var downloadCall: Call? = null

    private val updatesDir get() = File(context.cacheDir, "updates")

    fun check() {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Checking
        scope.launch {
            _state.value = try {
                findUpdate()
            } catch (e: UpdateException) {
                UpdateState.Failed(e.message.orEmpty())
            } catch (e: Exception) {
                UpdateState.Failed("Couldn't check for updates. Check your connection and try again.")
            }
        }
    }

    private fun findUpdate(): UpdateState {
        val request = Request.Builder().url(LATEST_RELEASE_URL).header("Accept", "application/vnd.github+json").build()
        val release = okHttpClient.newCall(request).execute().use { response ->
            when {
                response.code == 404 -> null // nothing published yet
                !response.isSuccessful -> throw UpdateException("GitHub didn't answer (${response.code}). Try again later.")
                else -> parseRelease(response.body?.string().orEmpty())
            }
        }
        if (release == null || !isNewerVersion(release.versionName, BuildConfig.VERSION_NAME)) {
            updatesDir.deleteRecursively()
            return UpdateState.UpToDate(release)
        }
        val file = apkFile(release)
        return if (file.exists() && matches(file, release)) UpdateState.Ready(release, file) else UpdateState.Available(release)
    }

    fun download(release: AppRelease) {
        if (_state.value is UpdateState.Downloading) return
        val call = okHttpClient.newCall(Request.Builder().url(release.downloadUrl).build())
        downloadCall = call
        _state.value = UpdateState.Downloading(release, 0f)
        scope.launch {
            try {
                val file = fetchApk(release, call)
                _state.value = UpdateState.Ready(release, file)
                install()
            } catch (e: UpdateException) {
                _state.value = UpdateState.Failed(e.message.orEmpty(), release)
            } catch (e: Exception) {
                _state.value = if (call.isCanceled()) {
                    UpdateState.Available(release)
                } else {
                    UpdateState.Failed("Download failed. Check your connection and free space.", release)
                }
            }
        }
    }

    fun cancelDownload() {
        downloadCall?.cancel()
    }

    private fun fetchApk(release: AppRelease, call: Call): File {
        updatesDir.deleteRecursively()
        updatesDir.mkdirs()
        val part = File(updatesDir, "download.part")
        try {
            call.execute().use { response ->
                val body = response.body
                if (!response.isSuccessful) throw UpdateException("Download failed (${response.code})")
                part.outputStream().use { output ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var percent = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        val now = (100 * copied / release.sizeBytes.coerceAtLeast(1)).toInt().coerceAtMost(100)
                        if (now != percent) {
                            percent = now
                            _state.value = UpdateState.Downloading(release, now / 100f)
                        }
                    }
                }
            }
            if (!matches(part, release)) throw UpdateException("The download was damaged. Try again.")
            val apk = context.packageManager.getPackageArchiveInfo(part.absolutePath, 0)
            when {
                apk == null -> throw UpdateException("The downloaded file is not an Android app")
                apk.packageName != context.packageName ->
                    throw UpdateException("This update is for ${apk.packageName}, but you have ${context.packageName}")
                PackageInfoCompat.getLongVersionCode(apk) <= BuildConfig.VERSION_CODE ->
                    throw UpdateException("This update has no higher build number than your app")
            }
            val file = apkFile(release)
            if (!part.renameTo(file)) throw IOException("rename failed")
            return file
        } finally {
            part.delete()
        }
    }

    /** Opens Android's installer, or first the page where the user lets this app install updates. */
    fun install() {
        val ready = _state.value as? UpdateState.Ready ?: return
        if (!ready.file.exists()) { // Android may clear the cache at any time
            _state.value = UpdateState.Available(ready.release)
            return
        }
        val intent = if (context.packageManager.canRequestPackageInstalls()) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", ready.file)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        }
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { _state.value = UpdateState.Failed("Couldn't open Android's installer", ready.release) }
    }

    private fun apkFile(release: AppRelease) = File(updatesDir, "VibeVault-${release.versionName}.apk")

    private fun matches(file: File, release: AppRelease): Boolean {
        if (file.length() != release.sizeBytes) return false
        if (release.sha256 == null) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(release.sha256, ignoreCase = true)
    }
}
