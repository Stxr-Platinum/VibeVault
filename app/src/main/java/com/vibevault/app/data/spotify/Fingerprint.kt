// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.random.Random

/**
 * The desktop Chrome this install presents, the same for the page ([WebPlayerHost]), the relay
 * ([ControlRelay]) and the media proxy: a client whose requests disagree with each other stands out.
 *
 * The version is the WebView's own (its network stack is what is really under the requests). What
 * the version cannot give is drawn once per install and kept ([load]).
 */
data class Fingerprint(val major: Int, val build: Int, val patch: Int, val kernel: String) {

    /** Reduced, like every desktop Chrome: the full version only exists in the client hints. */
    val userAgent: String
        get() = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"

    val fullVersion: String get() = "$major.0.$build.$patch"

    val brands: List<Brand> get() = brandsOf(major, fullVersion)

    /** The `sec-ch-ua` header these brands make, as Chromium writes it. */
    val secChUa: String get() = brands.joinToString(", ") { "\"${it.name}\";v=\"${it.major}\"" }

    data class Brand(val name: String, val major: String, val fullVersion: String)

    companion object {
        /** Linux versions a desktop Chrome would report. */
        val KERNELS = listOf("6.8.0", "6.7.2", "6.6.9", "6.5.7", "6.9.1", "6.4.12")

        /** Used only when the WebView's version cannot be read. */
        private const val FALLBACK_MAJOR = 155
        private const val FALLBACK_BUILD = 8160

        // Chromium's GREASE (components/embedder_support/user_agent_utils.cc): the fake brand, its
        // version and the order of the three brands all follow from the major version.
        private val GREASE_CHARS = listOf(" ", "(", ":", "-", ".", "/", ")", ";", "=", "?", "_")
        private val GREASE_VERSIONS = listOf("8", "99", "24")
        private val ORDERS = listOf(
            intArrayOf(0, 1, 2), intArrayOf(0, 2, 1), intArrayOf(1, 0, 2),
            intArrayOf(1, 2, 0), intArrayOf(2, 0, 1), intArrayOf(2, 1, 0),
        )

        fun brandsOf(major: Int, fullVersion: String): List<Brand> {
            val greaseVersion = GREASE_VERSIONS[major % GREASE_VERSIONS.size]
            val grease = Brand(
                "Not${GREASE_CHARS[major % GREASE_CHARS.size]}A${GREASE_CHARS[(major + 1) % GREASE_CHARS.size]}Brand",
                greaseVersion,
                "$greaseVersion.0.0.0",
            )
            val order = ORDERS[major % ORDERS.size]
            val out = arrayOfNulls<Brand>(3)
            out[order[0]] = grease
            out[order[1]] = Brand("Chromium", "$major", fullVersion)
            out[order[2]] = Brand("Google Chrome", "$major", fullVersion)
            return out.map { it!! }
        }

        /** A Chrome version string ("141.0.7390.122") as (major, build, patch); null if it is not one. */
        fun parseEngine(version: String?): Triple<Int, Int, Int>? {
            val parts = version?.trim()?.split('.')?.map { it.toIntOrNull() } ?: return null
            if (parts.size != 4 || parts.any { it == null }) return null
            val (major, _, build, patch) = parts.map { it!! }
            return if (major in 100..300 && build > 0) Triple(major, build, patch) else null
        }

        /**
         * `Accept-Language` as Chromium writes it from a language list: the first plain, then
         * q=0.9, 0.8… down to 0.1, joined by a bare comma ("fr-CH,fr;q=0.9,en;q=0.8").
         */
        fun acceptLanguage(tags: List<String>): String = tags.filter { it.isNotBlank() }
            .mapIndexed { i, tag -> if (i == 0) tag else "$tag;q=0.${maxOf(1, 10 - i)}" }
            .joinToString(",")

        /** The phone's languages, as this browser announces them. */
        fun deviceAcceptLanguage(): String =
            acceptLanguage(android.os.LocaleList.getDefault().toLanguageTags().split(','))

        /**
         * This install's browser on the WebView [engineVersion]. The draw is read from [file], or
         * made and written there the first time, so the identity survives restarts.
         */
        fun load(file: File, engineVersion: String?, random: Random = Random.Default): Fingerprint {
            val saved = runCatching {
                val json = Json.parseToJsonElement(file.readText()).jsonObject
                val kernel = json["kernel"]?.jsonPrimitive?.contentOrNull?.takeIf { it in KERNELS }
                val patch = json["patch"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
                if (kernel != null && patch != null) kernel to patch else null
            }.getOrNull()
            val (kernel, patch) = saved ?: (KERNELS.random(random) to random.nextInt(1, 200)).also { (k, p) ->
                runCatching {
                    file.parentFile?.mkdirs()
                    file.writeText(buildJsonObject { put("kernel", k); put("patch", p) }.toString())
                }
            }
            val (major, build, enginePatch) = parseEngine(engineVersion) ?: Triple(FALLBACK_MAJOR, FALLBACK_BUILD, patch)
            return Fingerprint(major, build, enginePatch, kernel)
        }

        fun of(context: Context): Fingerprint = load(
            File(context.filesDir, "spotify/browser.json"),
            runCatching { androidx.webkit.WebViewCompat.getCurrentWebViewPackage(context)?.versionName }.getOrNull(),
        )
    }
}
