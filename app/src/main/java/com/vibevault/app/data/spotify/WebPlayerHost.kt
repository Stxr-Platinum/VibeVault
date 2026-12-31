// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.music.spotify.SpotifyHashProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What the Web Player plays, as its page last said. */
data class WebPlaybackState(
    /** `spotify:track:<id>`, or an ad's or episode's uri; null when nothing is loaded. */
    val uri: String?,
    val isAd: Boolean,
    val isPaused: Boolean,
    val isBuffering: Boolean,
    val positionMs: Long,
    /** Epoch milliseconds [positionMs] was true at. */
    val timestamp: Long,
    val durationMs: Long,
) {
    val trackId: String? get() = uri?.takeIf { it.startsWith(TRACK) }?.removePrefix(TRACK)

    fun positionAt(now: Long): Long {
        val moved = if (isPaused || isBuffering) 0 else (now - timestamp).coerceAtLeast(0)
        return (positionMs + moved).coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE)
    }

    companion object {
        const val TRACK = "spotify:track:"

        /** The bridge's `state` payload; null when the page has no player state. */
        fun parse(state: JsonElement?, now: Long): WebPlaybackState? {
            val s = state as? JsonObject ?: return null
            fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull?.toLong()
            fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
            val track = s["track"] as? JsonObject
            return WebPlaybackState(
                uri = (track?.get("uri") as? JsonPrimitive)?.contentOrNull,
                isAd = (track?.get("kind") as? JsonPrimitive)?.contentOrNull == "ad",
                isPaused = s.flag("isPaused"),
                isBuffering = s.flag("isBuffering"),
                positionMs = s.long("positionMs") ?: 0,
                timestamp = s.long("timestamp") ?: now,
                durationMs = s.long("durationMs") ?: track?.long("durationMs") ?: 0,
            )
        }
    }
}

sealed interface WebPlayerEvent {
    /** The song is about to end on an ad whichever way it goes: play the next one now. */
    data object AdAhead : WebPlayerEvent

    /** A command was acknowledged by the page but had no device to go to: send the play again. */
    data object CommandLost : WebPlayerEvent

    /** Spotify refused a playback command on every route. */
    data class Refused(val status: Int) : WebPlayerEvent
}

/** The web player as [WebPlaybackEngine] uses it (a fake in tests). Commands return false when they did not reach the page. */
interface WebPlayer {
    /** Signed in, bridge attached and the page's device joined: commands will be delivered. */
    val isReady: StateFlow<Boolean>
    val loginRequired: StateFlow<Boolean>
    val playbackState: StateFlow<WebPlaybackState?>
    val events: SharedFlow<WebPlayerEvent>

    fun ensureStarted(spDc: String?)
    suspend fun playTrack(trackId: String, positionMs: Long = 0, upcoming: List<String> = emptyList()): Boolean
    suspend fun pause(): Boolean
    suspend fun resume(): Boolean
    suspend fun seekTo(positionMs: Long): Boolean
    suspend fun setVolume(level: Float): Boolean
    /** The page answers a call it needs nothing for; a frozen one does not. */
    suspend fun isAlive(): Boolean
    /** Loads the page again: the only way out once an ad is its current song. */
    fun reload()
}

/**
 * The official Spotify Web Player in a hidden, app-scoped WebView. The page plays (Widevine
 * included); this class loads it with the user's session, talks to it through the injected bridge
 * (`assets/bridge/player-bridge.js`) and keeps it alive.
 *
 * Built only once [ensureStarted] is called, so nothing exists while Spotify is not connected.
 */
class WebPlayerHost(
    private val context: Context,
    private val fingerprint: Fingerprint,
    private val http: OkHttpClient,
    /** The page is signed in with this sp_dc cookie (a new one after a login in the page). */
    private val onSignedIn: (spDc: String) -> Unit,
) : WebPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bridgeSource by lazy {
        context.assets.open("bridge/player-bridge.js").bufferedReader().use { it.readText() }
    }

    private val _isReady = MutableStateFlow(false)
    override val isReady = _isReady.asStateFlow()
    private val _loginRequired = MutableStateFlow(false)
    override val loginRequired = _loginRequired.asStateFlow()
    private val _playbackState = MutableStateFlow<WebPlaybackState?>(null)
    override val playbackState = _playbackState.asStateFlow()
    private val _events = MutableSharedFlow<WebPlayerEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events = _events.asSharedFlow()

    private var view: WebView? = null
    private var relay: ControlRelay? = null
    private var media: MediaProxy? = null
    private var hostChannel: PlayerChannel? = null
    private var container: ViewGroup? = null
    private var containerVisible = false

    /** Counts page loads: a call made for one page is refused by the next instead of running there. */
    @Volatile private var pageGeneration = 0
    private var bridgeReady = false
    private var signedIn = false
    private var deviceJoined = false
    private var loginIdentity = false
    private var pageFailures = 0
    private var loadStartedAt = 0L
    private var mainFrameFailed = false
    private var playerStarted = false
    private var signInCheck: Job? = null
    private var rebuilds = ArrayDeque<Long>()
    private val unauthorized = ArrayDeque<Long>()
    private val licenses = LicenseBackoff(SystemClock::elapsedRealtime)

    private val callIds = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()

    init {
        scope.launch { AdBlock.ahead.collect { scheduleAdSkip() } }
    }

    // --- page life ------------------------------------------------------------

    override fun ensureStarted(spDc: String?) {
        main.post {
            if (view != null) return@post
            if (!spDc.isNullOrBlank()) setSessionCookie(spDc)
            runCatching { createView() }
                .onSuccess { loadPlayer() }
                // A device without a usable WebView: the engine's timeout tells the user.
                .onFailure { Logbook.log("web player: no WebView (${it.message})") }
            watchNetwork()
        }
    }

    private fun setSessionCookie(spDc: String) {
        // A cookie value never holds these; anything after one would be read as an attribute.
        if (spDc.any { it == ';' || it.isWhitespace() }) return
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        if (sessionCookie() == spDc) return
        cookies.setCookie("https://open.spotify.com", "sp_dc=$spDc; Domain=.spotify.com; Path=/; Secure; HttpOnly; Max-Age=31536000")
        cookies.flush()
    }

    private fun sessionCookie(): String? = CookieManager.getInstance().getCookie(PLAYER_URL)
        ?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("sp_dc=") }?.removePrefix("sp_dc=")?.takeIf { it.isNotEmpty() }

    /** Drops the page and everything it held; [ensureStarted] brings a new one. */
    fun shutdown() {
        main.post {
            pageGone()
            view?.let(::destroy)
            view = null
            _loginRequired.value = false
            _playbackState.value = null
            // The next account may have another language.
            roots.edit().remove(ROOT_KEY).apply()
            AdBlock.premium = null
            AdBlock.ahead.value = null
            networkCallback?.let { runCatching { connectivity?.unregisterNetworkCallback(it) } }
            networkCallback = null
            main.removeCallbacks(retryPage)
            main.removeCallbacks(loadTimeout)
        }
    }

    private fun destroy(old: WebView) {
        (old.parent as? ViewGroup)?.removeView(old)
        (old as? AwakeWebView)?.releaseFromWindow()
        runCatching { old.stopLoading() }
        runCatching { old.destroy() }
    }

    private fun loadPlayer() {
        val v = view ?: return
        mainFrameFailed = false
        main.removeCallbacks(retryPage)
        loadStartedAt = SystemClock.elapsedRealtime()
        v.loadUrl(playerRoot())
        main.removeCallbacks(loadTimeout)
        main.postDelayed(loadTimeout, PAGE_LOAD_TIMEOUT_MS)
    }

    private val roots by lazy { context.getSharedPreferences("web_player", Context.MODE_PRIVATE) }

    /**
     * Where Spotify sends "/" for this account's language (".../intl-fr/"), learnt from the last
     * load and asked for directly: the redirect costs a whole navigation on every start.
     */
    private fun playerRoot(): String = roots.getString(ROOT_KEY, null)?.takeIf(PLAYER_ROOT::matches) ?: PLAYER_URL

    /** A new WebView in the same place: one whose renderer died can never be used again. */
    private fun rebuild(why: String) {
        val old = view ?: return
        Logbook.log("web player rebuilt: $why")
        pageGone()
        view = null
        destroy(old)
        runCatching { createView() }.onSuccess { loadPlayer() }
            .onFailure { Logbook.log("web player: rebuild failed (${it.message})") }
    }

    /** The page is going away: its calls fail now instead of each timing out. */
    private fun pageGone() {
        pageGeneration++
        bridgeReady = false
        signedIn = false
        deviceJoined = false
        playerStarted = false
        signInCheck?.cancel()
        main.removeCallbacks(adSkip)
        main.removeCallbacks(startWatch)
        AdBlock.ahead.value = null
        _isReady.value = false
        pending.values.forEach { it.completeExceptionally(IllegalStateException("page reloaded")) }
        pending.clear()
    }

    private val retryPage = Runnable { Logbook.log("web player: loading the page again"); loadPlayer() }
    private val loadTimeout = Runnable {
        if (_loginRequired.value) return@Runnable
        view?.stopLoading()
        pageFailed("still loading after ${PAGE_LOAD_TIMEOUT_MS / 1000} s")
    }

    private fun pageFailed(why: String) {
        mainFrameFailed = true
        val wait = RETRY_PAGE_MS[pageFailures.coerceAtMost(RETRY_PAGE_MS.lastIndex)]
        pageFailures++
        Logbook.log("web player page failed ($why): again in ${wait / 1000} s")
        main.removeCallbacks(loadTimeout)
        main.removeCallbacks(retryPage)
        main.postDelayed(retryPage, wait)
    }

    /** A page whose player never started never registers its device; only a new renderer helps. */
    private val startWatch = Runnable {
        if (playerStarted || _loginRequired.value || view == null) return@Runnable
        val now = SystemClock.elapsedRealtime()
        while (rebuilds.isNotEmpty() && now - rebuilds.first() > REBUILD_WINDOW_MS) rebuilds.removeFirst()
        if (rebuilds.size >= REBUILDS_MAX) return@Runnable
        rebuilds.addLast(now)
        rebuild("its player never started")
    }

    private val connectivity get() = context.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** On another network the pooled connections belong to the old one: a command sent on them only waits for its timeout. */
    private fun watchNetwork() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            override fun onAvailable(network: Network) {
                val was = current
                current = network
                if (was != null && was != network) http.connectionPool.evictAll()
                main.post { if (mainFrameFailed) { pageFailures = 0; loadPlayer() } }
            }
        }
        runCatching { connectivity?.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    // --- the WebView ----------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createView() {
        val v = AwakeWebView(MutableContextWrapper(context.applicationContext))
        v.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        // The WebView stamps its requests with the app's package name; no browser does. A no-op on
        // current WebViews, which is why the playback requests go through ControlRelay.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(v.settings, emptySet())
        }
        useIdentity(v, login = false)
        // The page plays the audio: its renderer keeps its priority when the screen is off.
        v.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(v, true) }
        val r = ControlRelay(v, fingerprint, http, relayListener)
        r.install()
        relay = r
        media = MediaProxy(MediaProxy.client()) { r.identityPair() }
        hostChannel = v.exposeToPlayer("MyspotiHost") { json -> main.post { onMessage(json) } }
        v.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                // Widevine only; the page gets no camera, microphone or MIDI.
                if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in request.resources) {
                    playerStarted = true
                    request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
                } else request.deny()
            }
        }
        v.webViewClient = Client()
        view = v
        container?.let { place(it, containerVisible) }
    }

    private val relayListener = object : RelayListener {
        override fun deviceRegistered() { main.post { playerStarted = true } }
        override fun deviceJoined() { main.post { deviceJoined = true; updateReady() } }
        override fun commandLost() { _events.tryEmit(WebPlayerEvent.CommandLost) }
        override fun unauthorized() { main.post { onUnauthorized() } }
    }

    /** Several 401s in a row: the page's token went stale and it does not renew it by itself. */
    private fun onUnauthorized() {
        val now = SystemClock.elapsedRealtime()
        unauthorized.addLast(now)
        while (now - unauthorized.first() > 30_000) unauthorized.removeFirst()
        if (unauthorized.size < 3) return
        unauthorized.clear()
        Logbook.log("web player: token stale, page loaded again")
        loadPlayer()
    }

    /**
     * The player page: desktop Chrome (a phone is only offered the app). The sign-in page: mobile
     * Chrome, what the device is; a desktop claim there fails Spotify's browser check.
     */
    private fun useIdentity(v: WebView, login: Boolean) {
        loginIdentity = login
        v.settings.userAgentString = if (login) {
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${fingerprint.major}.0.0.0 Mobile Safari/537.36"
        } else fingerprint.userAgent
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val metadata = UserAgentMetadata.Builder()
            .setBrandVersionList(fingerprint.brands.map {
                UserAgentMetadata.BrandVersion.Builder().setBrand(it.name).setMajorVersion(it.major).setFullVersion(it.fullVersion).build()
            })
            .setFullVersion(fingerprint.fullVersion)
        if (login) metadata.setPlatform("Android").setPlatformVersion(Build.VERSION.RELEASE).setMobile(true).setModel(Build.MODEL)
        else metadata.setPlatform("Linux").setPlatformVersion(fingerprint.kernel).setArchitecture("x86").setBitness(64).setMobile(false).setModel("")
        WebSettingsCompat.setUserAgentMetadata(v.settings, metadata.build())
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (AdBlock.isBlocked(url)) return answer(403, "Blocked")
            // While Spotify limits licences the page would ask again for every song it skips to.
            val held = licenses.remainingMs()
            if (held > 0 && request.method == "POST" && LICENSE_PATH in url) {
                // The CORS headers of Spotify's own answer: without them the page reads a network error.
                return answer(429, "Too Many Requests", mapOf(
                    "Access-Control-Allow-Origin" to PLAYER_ORIGIN,
                    "Access-Control-Allow-Credentials" to "true",
                    "Access-Control-Expose-Headers" to "Retry-After",
                    "Retry-After" to "${(held / 1000).coerceAtLeast(1)}",
                ))
            }
            return media?.takeIf { it.handles(url) }?.fetch(request)
        }

        private fun answer(code: Int, reason: String, headers: Map<String, String> = emptyMap()) =
            WebResourceResponse("text/plain", "utf-8", code, reason, headers, ByteArrayInputStream(ByteArray(0)))

        override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
            if (v !== view) return
            pageGone()
            mainFrameFailed = false
            val login = isLoginUrl(url)
            if (login) { main.removeCallbacks(loadTimeout); _loginRequired.value = true }
            if (!url.startsWith(PLAYER_URL)) return
            if (PLAYER_ROOT.matches(url) && url != roots.getString(ROOT_KEY, null)) roots.edit().putString(ROOT_KEY, url).apply()
            // Signed in: the player gets its desktop identity back (the change loads the page again).
            if (loginIdentity) { _loginRequired.value = false; main.post { if (loginIdentity) { useIdentity(v, login = false); loadPlayer() } }; return }
            armChannels(v, renew = true)
            relay?.injectNow()
        }

        override fun onPageFinished(v: WebView, url: String) {
            if (v !== view || !url.startsWith(PLAYER_URL) || loginIdentity) return
            main.removeCallbacks(loadTimeout)
            if (mainFrameFailed) return
            pageFailures = 0
            armChannels(v, renew = false)
            v.evaluateJavascript("window.__mspPage = $pageGeneration; window.__mspReannounce = ${!bridgeReady}; window.__mspKeepAds = ${AdBlock.premium == true}; $bridgeSource", null)
            main.removeCallbacks(startWatch)
            main.postDelayed(startWatch, START_WATCH_MS)
        }

        override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
            // ERR_ABORTED: a load this app stopped itself, not a failure.
            if (v === view && request.isForMainFrame && request.url.host == PLAYER_HOST && "ERR_ABORTED" !in error.description.toString()) {
                pageFailed("load error ${error.errorCode}")
            }
        }

        override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (v !== view) return
            val code = response.statusCode
            if (request.isForMainFrame && request.url.host == PLAYER_HOST && (code >= 500 || code == 429)) pageFailed("http $code")
            if (code == 429 && request.url.path?.contains("widevine-license") == true) {
                licenses.limited()?.let { Logbook.log("Spotify is limiting audio licences: held ${it / 1000} s") }
            }
            if (code == 401 && request.url.host?.endsWith(".spotify.com") == true && !_loginRequired.value) onUnauthorized()
        }

        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
            val host = request.url.host.orEmpty()
            val allowed = ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }
            return !(allowed && request.url.scheme == "https")
        }

        override fun onRenderProcessGone(gone: WebView, detail: RenderProcessGoneDetail): Boolean {
            // A late callback from a view already replaced must not tear down the new one.
            if (gone === view) rebuild("renderer gone (crashed=${detail.didCrash()})")
            return true
        }
    }

    /** Hands the page its secret for the fallback channels (see [PlayerChannel]). */
    private fun armChannels(v: WebView, renew: Boolean) {
        for (channel in listOfNotNull(hostChannel, relay?.channel)) {
            if (renew) channel.newPage()
            v.evaluateJavascript(channel.shim(), null)
        }
    }

    /**
     * Keeps the page in [group]: full size for the sign-in, else an invisible 1 px view (a drawn
     * WebView is replayed on every frame the app draws).
     */
    fun attach(group: ViewGroup, visible: Boolean) {
        main.post { container = group; containerVisible = visible; place(group, visible) }
    }

    /** Only the owner of the current attachment may release it. */
    fun detach(group: ViewGroup) {
        main.post {
            if (container !== group) return@post
            container = null
            containerVisible = false
            val v = view ?: return@post
            (v.parent as? ViewGroup)?.removeView(v)
            (v.context as? MutableContextWrapper)?.baseContext = context.applicationContext
        }
    }

    private fun place(group: ViewGroup, visible: Boolean) {
        val v = view ?: return
        // Shown, a <select> opens a dialog, which needs the activity; hidden, no activity is kept.
        (v.context as? MutableContextWrapper)?.baseContext = if (visible) group.context else context.applicationContext
        (v.parent as? ViewGroup)?.removeView(v)
        val size = if (visible) ViewGroup.LayoutParams.MATCH_PARENT else 1
        group.addView(v, ViewGroup.LayoutParams(size, size))
        v.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        v.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        v.isFocusable = visible
        v.isFocusableInTouchMode = visible
        v.descendantFocusability = if (visible) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (visible) v.requestFocus()
    }

    // --- sign-in --------------------------------------------------------------

    private fun openLogin() {
        val v = view ?: return
        main.removeCallbacks(loadTimeout)
        main.removeCallbacks(retryPage)
        main.removeCallbacks(startWatch)
        _loginRequired.value = true
        useIdentity(v, login = true)
        v.loadUrl(LOGIN_URL)
    }

    /** An anonymous token means the session cookie is no longer good. */
    private fun checkSignIn() {
        signInCheck?.cancel()
        signInCheck = scope.launch {
            repeat(SIGN_IN_TRIES) { attempt ->
                val token = runCatching { call("token.get") as? JsonObject }.getOrElse { if (it is CancellationException) throw it else null }
                if (token != null) {
                    if ((token["isAnonymous"] as? JsonPrimitive)?.booleanOrNull != true) return@launch onSignedInPage()
                    // The page can start anonymous for a moment before it reads its cookie.
                    if (attempt >= 1) return@launch openLogin()
                }
                delay(1_500)
            }
        }
    }

    private suspend fun onSignedInPage() {
        signedIn = true
        _loginRequired.value = false
        withContext(Dispatchers.IO) { sessionCookie() }?.let(onSignedIn)
        updateReady()
        // The page says "ready" before its device joins; a join missed must not hold playback for ever.
        scope.launch {
            val page = pageGeneration
            delay(JOIN_WAIT_MS)
            if (page == pageGeneration && !deviceJoined) { deviceJoined = true; updateReady() }
        }
        runCatching {
            val answer = call("gql.query", buildJsonObject {
                put("name", "accountAttributes")
                put("hash", SpotifyHashProvider.getHash("accountAttributes"))
                put("variables", JsonObject(emptyMap()))
            }) as? JsonObject
            // The page's loader answers with or without the `data` envelope.
            AdBlock.premium = AdBlock.premiumFrom(answer) ?: AdBlock.premiumFrom(answer?.let { JsonObject(mapOf("data" to it)) })
        }
    }

    private fun updateReady() {
        val ready = bridgeReady && signedIn && deviceJoined
        if (ready && !_isReady.value) Logbook.log("web player ready ${SystemClock.elapsedRealtime() - loadStartedAt} ms after its page was asked for")
        _isReady.value = ready
    }

    // --- bridge ---------------------------------------------------------------

    private fun onMessage(raw: String) {
        val msg = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        fun field(name: String) = msg[name] as? JsonPrimitive
        when (field("type")?.contentOrNull) {
            "ready" -> if (!bridgeReady) { bridgeReady = true; checkSignIn() }
            "state" -> {
                val state = WebPlaybackState.parse(msg["state"], System.currentTimeMillis())
                _playbackState.value = state
                scheduleAdSkip()
            }
            "result" -> {
                val waiter = pending.remove(field("id")?.intOrNull ?: return) ?: return
                if (field("ok")?.booleanOrNull == true) waiter.complete(msg["value"] ?: JsonNull)
                else waiter.completeExceptionally(IllegalStateException(field("error")?.contentOrNull ?: "bridge error"))
            }
            "refused" -> _events.tryEmit(WebPlayerEvent.Refused(field("status")?.intOrNull ?: 402))
            "error" -> Logbook.log("bridge: ${field("error")?.contentOrNull}")
        }
    }

    /** Calls one of the bridge's commands and waits for its answer. */
    suspend fun call(method: String, args: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = CALL_TIMEOUT_MS): JsonElement = withContext(Dispatchers.Main.immediate) {
        val v = view
        check(v != null && bridgeReady) { "web player not ready" }
        val id = callIds.incrementAndGet()
        val waiter = CompletableDeferred<JsonElement>()
        pending[id] = waiter
        try {
            val script = "(window.Myspoti && window.__mspPage === $pageGeneration) ? (window.Myspoti.call($id, ${JsonPrimitive(method)}, $args).catch(() => {}), true) : false"
            v.evaluateJavascript(script) { value ->
                if (value != "true") waiter.completeExceptionally(IllegalStateException("the bridge is not in this page"))
            }
            withTimeoutOrNull(timeoutMs) { waiter.await() } ?: error("no answer to $method")
        } finally {
            pending.remove(id)
        }
    }

    private suspend fun command(method: String, args: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = CALL_TIMEOUT_MS): Boolean = try {
        call(method, args, timeoutMs)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logbook.log("$method failed: ${e.message}")
        false
    }

    override suspend fun playTrack(trackId: String, positionMs: Long, upcoming: List<String>): Boolean {
        val uri = WebPlaybackState.TRACK + trackId
        return command("player.play", buildJsonObject {
            put("contextUri", uri)
            put("trackUri", uri)
            put("index", 0)
            put("order", JsonArray((listOf(trackId) + upcoming).map { JsonPrimitive(WebPlaybackState.TRACK + it) }))
            if (positionMs > 0) put("positionMs", positionMs)
        })
    }

    override suspend fun pause() = command("player.pause")
    override suspend fun resume() = command("player.resume")
    override suspend fun seekTo(positionMs: Long) = command("player.seek", buildJsonObject { put("positionMs", positionMs) })
    override suspend fun setVolume(level: Float) = command("volume.set", buildJsonObject { put("level", level.coerceIn(0f, 1f)) })
    override suspend fun isAlive() = command("bridge.version", timeoutMs = PING_MS)
    override fun reload() {
        if (_loginRequired.value) return
        // At once: nothing more is to be sent to the old page.
        pageGone()
        loadPlayer()
    }

    // --- ads ------------------------------------------------------------------

    private val adSkip = Runnable {
        if (AdBlock.ahead.value == null) return@Runnable
        AdBlock.ahead.value = null
        _events.tryEmit(WebPlayerEvent.AdAhead)
    }

    /** Both ways on from this song lead to an ad: the next song is played just before its end. */
    private fun scheduleAdSkip() {
        main.removeCallbacks(adSkip)
        val ahead = AdBlock.ahead.value ?: return
        val state = _playbackState.value ?: return
        if (state.uri != ahead.songUri || state.isPaused || state.isBuffering || state.durationMs <= 0) return
        val left = state.durationMs - state.positionAt(System.currentTimeMillis())
        main.postDelayed(adSkip, (left - AD_SKIP_BEFORE_END_MS).coerceAtLeast(0))
    }

    companion object {
        const val PLAYER_URL = "https://open.spotify.com/"
        private const val PLAYER_ORIGIN = "https://open.spotify.com"
        private const val PLAYER_HOST = "open.spotify.com"
        private const val LOGIN_URL = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        private const val LICENSE_PATH = "/widevine-license/v1/audio/license"
        private const val AD_SKIP_BEFORE_END_MS = 1_200L
        private val PLAYER_ROOT = Regex("https://open\\.spotify\\.com/intl-[a-z]{2,3}(-[a-zA-Z]{2,4})?/")
        private const val ROOT_KEY = "player_root"
        private const val CALL_TIMEOUT_MS = 15_000L
        private const val PING_MS = 3_000L
        private const val PAGE_LOAD_TIMEOUT_MS = 25_000L
        private const val START_WATCH_MS = 10_000L
        private const val JOIN_WAIT_MS = 5_000L
        private const val SIGN_IN_TRIES = 6
        private const val REBUILDS_MAX = 2
        private const val REBUILD_WINDOW_MS = 600_000L
        private val RETRY_PAGE_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)
        // Spotify's own pages and the "Continue with..." ones.
        private val ALLOWED_HOSTS = listOf("spotify.com", "spotify.net", "scdn.co", "google.com", "facebook.com", "apple.com")

        /** A page of the sign-in, judged on host and path only: a `continue=` in a query is not one. */
        fun isLoginUrl(url: String?): Boolean {
            val uri = runCatching { java.net.URI((url ?: return false).substringBefore('#').substringBefore('?')) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return host == "accounts.spotify.com" || host == "challenge.spotify.com" || uri.path?.contains("/login") == true ||
                host == "accounts.google.com" || host == "facebook.com" || host.endsWith(".facebook.com") || host == "appleid.apple.com"
        }
    }
}

/**
 * The engine's WebView, never hidden as far as Chromium knows. A page Chromium sees hidden has
 * its timers held to one wake-up a second, then to one a minute once it has been hidden five
 * minutes without sound (measured on the test phone, app in the background: eight 38 ms steps
 * took 7.8 s). Everything the page does on a timer waited on that: the fades (a song resumed
 * after a pause stayed nearly silent for seconds), Spotify's own hand-over at the end of a song,
 * and the work behind a command sent after a long pause.
 *
 * Only Chromium is told: the framework still sees the view's real visibility, so a hidden page
 * is never drawn (see [WebPlayerHost.attach]). Chromium reads the view's visibility through
 * [getVisibility], and the window's through [getWindowVisibility] when the view is set up and
 * [onWindowVisibilityChanged] afterwards (the callback alone left the page hidden).
 */
private class AwakeWebView(context: Context) : WebView(context) {
    override fun getVisibility(): Int = View.VISIBLE
    override fun getWindowVisibility(): Int = View.VISIBLE
    override fun onWindowVisibilityChanged(visibility: Int) = super.onWindowVisibilityChanged(View.VISIBLE)

    /**
     * Closing the app (swiped from recents, back) destroys the activity and its window, and the
     * view leaves the window with it. Chromium then marks the page's view and window hidden and
     * tears down its compositor: the music stopped for a moment until the player's repair
     * restarted it (reported on build 2022), while the foreground service was still there. The
     * departure is kept from Chromium, as the visibility above is: the page keeps playing as in
     * a window that is on screen, and Chromium is told for real when the view is attached
     * again (the new window needs a fresh attach) or destroyed.
     */
    private var detachHeld = false

    override fun onDetachedFromWindow() {
        detachHeld = true
    }

    override fun onAttachedToWindow() {
        releaseFromWindow()
        super.onAttachedToWindow()
    }

    /** Tells Chromium about a detach that was held back; no-op when none is pending. */
    fun releaseFromWindow() {
        if (!detachHeld) return
        detachHeld = false
        super.onDetachedFromWindow()
    }
}
