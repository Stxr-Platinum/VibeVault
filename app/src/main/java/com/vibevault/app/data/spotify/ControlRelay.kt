// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

/** What the relay learns about the page's player from Spotify's answers. */
internal interface RelayListener {
    /** The page registered its playback device: its player started. */
    fun deviceRegistered()

    /** The page's device joined Spotify Connect: it now takes commands. */
    fun deviceJoined()

    /** A playback command was answered DEVICE_NOT_FOUND: nothing will play from it. */
    fun commandLost()

    /** Spotify answered 401: the page's token may be stale. */
    fun unauthorized()
}

/**
 * Sends the Web Player's playback control requests (Connect commands, transfers, device and
 * track-playback state, play reports) from the app instead of the WebView.
 *
 * Every WebView request carries "X-Requested-With: <package>". Spotify acknowledges Connect
 * commands that carry it but never delivers them to the player, so nothing plays. The page's
 * `fetch` is wrapped at document start ([SCRIPT]); matching requests come here through
 * `MyspotiNet.postMessage`, are repeated with the page's own headers over HTTP/2, and the answer
 * is handed back with `__mspNetDone`.
 */
internal class ControlRelay(
    private val view: WebView,
    private val fingerprint: Fingerprint,
    http: OkHttpClient,
    private val listener: RelayListener,
) {
    private val main = Handler(Looper.getMainLooper())
    private val app = view.context.applicationContext

    /** The guarded fallback channel of a WebView without web message listeners (see [PlayerChannel]). */
    var channel: PlayerChannel? = null
        private set

    // One pool, pinned to one address family each (see RelayRoutes).
    private val v4Client = http.newBuilder().dns(FamilyDns(IpFamily.V4)).build()
    private val v6Client = http.newBuilder().dns(FamilyDns(IpFamily.V6)).build()

    /** The last page's playback device, kept across starts (see [PlayerDeviceRecord]). */
    private val devices = PlayerDeviceRecord(File(app.filesDir, "spotify/player-device"))

    /** The identity the page presents, as the browser itself states it; null until it arrives. */
    @Volatile private var identity: JsonObject? = null
    private val fallbackLanguage by lazy { Fingerprint.deviceAcceptLanguage() }

    /** The page's user agent and languages, for [MediaProxy]. */
    fun identityPair(): Pair<String, String>? {
        val page = identity ?: return null
        return (page.text("userAgent") ?: return null) to page.text("acceptLanguage").orEmpty()
    }

    /** The name the phone's owner gave it: this device's name in Spotify's device lists. */
    private val deviceName: String by lazy {
        runCatching { Settings.Global.getString(app.contentResolver, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: Build.MODEL.ifBlank { "Spotify" }
    }

    fun install() {
        // Before Android 14: Cronet from Play services, ready before any refusal needs it.
        CronetStack.prepare(app)
        channel = view.exposeToPlayer("MyspotiNet", ::onMessage)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, SCRIPT, setOf("https://open.spotify.com"))
        }
    }

    /** Fallback for WebViews without document-start scripts; harmless when already installed. */
    fun injectNow() = view.evaluateJavascript(SCRIPT, null)

    private fun onMessage(json: String) {
        val m = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return
        when (m.text("type")) {
            "identity" -> identity = m["value"] as? JsonObject
            "stale", "direct" -> Logbook.log("relay: ${m.text("type")} ${m["id"] ?: m["status"] ?: m["kept"]}")
            null -> {
                val id = (m["id"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return
                send(id, m.text("doc").orEmpty(), m.text("url").orEmpty(), m.text("method") ?: "GET",
                    m["headers"] as? JsonObject ?: JsonObject(emptyMap()), m.text("body"))
            }
        }
    }

    private fun send(id: Int, doc: String, url: String, method: String, given: JsonObject, body: String?) {
        if (!isRelayed(url)) return reply(id, doc, 0, "{}", "")
        val headers = relayHeaders(given, identity, fingerprint.userAgent, fallbackLanguage, fingerprint.secChUa)
        val registration = body != null && AdBlock.isDeviceRegistration(method, url)
        if (registration) {
            // The device the previous page left behind (app killed before its unload handler ran)
            // is taken off the account: Spotify refuses commands on some accounts while it is there.
            registeredDevice(body!!)?.let(devices::registering)?.let { (old, seq) -> sayGoodbye(url, headers, old, seq) }
        } else if (method != "DELETE") devices.sent(url, body)
        val sent = if (registration) AdBlock.withDeviceName(body!!, deviceName) else body
        val retriable = registration || COMMAND.containsMatchIn(url)
        val tried = ArrayList<RelayRoute>()
        var refusal: Answer? = null

        fun attempt(route: RelayRoute) {
            tried += route
            fetch(route, url, method, headers, sent) { answer, error, unsent ->
                if (answer == null) {
                    Logbook.log("relay $method ${shortPath(url)} failed via $route: $error")
                    // Sent again only when it surely never left, or Spotify already refused it.
                    val next = if (unsent || refusal != null) ROUTES.next(tried) else null
                    if (next != null) attempt(next)
                    else refusal?.let { handle(id, doc, url, method, registration, it) } ?: reply(id, doc, 0, "{}", "")
                    return@fetch
                }
                val refused = answer.code == 402 || (registration && answer.code == 403)
                if (refused && retriable) {
                    refusal = refusal ?: answer
                    ROUTES.next(tried)?.let { next ->
                        Logbook.log("relay $method ${shortPath(url)} -> ${answer.code} via $route: sent again via $next")
                        return@fetch attempt(next)
                    }
                }
                if (answer.code in 200..299 && route != ROUTES.kept) ROUTES.won(route)
                handle(id, doc, url, method, registration, answer)
            }
        }
        attempt(ROUTES.kept)
    }

    private class Answer(val code: Int, val headers: List<Pair<String, String>>, val text: String)

    /** Sends one request over [route]; [done] gets the answer, or null, why, and whether it surely never left. */
    private fun fetch(route: RelayRoute, url: String, method: String, headers: Headers, sent: String?, done: (Answer?, String?, Boolean) -> Unit) {
        if (route == RelayRoute.CHROMIUM) {
            val chromium = { code: Int, heads: List<Pair<String, String>>, text: String, _: String, error: String? ->
                if (error == null) done(Answer(code, heads, text), null, false)
                else done(null, error, UNSENT.any { it in error })
            }
            if (Build.VERSION.SDK_INT >= 34) PlatformStack.fetch(app, url, method, headers, sent, chromium)
            else CronetStack.fetch(url, method, headers, sent, chromium)
            return
        }
        // Bytes, not a String body: OkHttp would append "; charset=utf-8" to the content type.
        val payload = if (method == "GET" || method == "HEAD") null else sent.orEmpty().toByteArray().toRequestBody(null)
        val request = runCatching { Request.Builder().url(url).headers(headers).method(method, payload).build() }
            .getOrElse { return done(null, it.message, false) }
        (if (route == RelayRoute.V6) v6Client else v4Client).newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) =
                done(null, e.toString(), e is UnknownHostException || e is ConnectException || e is NoRouteToHostException)

            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching { response.use { r -> Answer(r.code, r.headers.map { it.first to it.second }, r.body.string()) } }
                done(answer.getOrNull(), answer.exceptionOrNull()?.toString(), false)
            }
        })
    }

    /** What the answer says about the page's player, then the answer itself with its ads left out. */
    private fun handle(id: Int, doc: String, url: String, method: String, registration: Boolean, answer: Answer) {
        val ok = answer.code in 200..299
        if (!ok) Logbook.log("relay $method ${shortPath(url)} -> ${answer.code}")
        if (answer.code == 401) listener.unauthorized()
        if (answer.code == 404 && COMMAND.containsMatchIn(url) && "DEVICE_NOT_FOUND" in answer.text) listener.commandLost()
        if (ok && registration) {
            listener.deviceRegistered()
            runCatching { (Json.parseToJsonElement(answer.text).jsonObject["initial_seq_num"] as? JsonPrimitive)?.longOrNull }
                .getOrNull()?.let(devices::answered)
        }
        if (ok && method == "PUT" && "/connect-state/v1/devices/" in url) listener.deviceJoined()
        if (ok && method == "DELETE" && "/track-playback/v1/devices/" in url) devices.deregistered(url)

        var text = answer.text
        if ("/track-playback/" in url) {
            // An ad in the queue Spotify sends: the song before it goes on to the next song
            // instead, before the page sees the queue.
            AdBlock.withoutAds(text)?.let { (rewritten, notes) ->
                notes.forEach { Logbook.log("ad left out: $it") }
                text = rewritten
            }
            AdBlock.adAhead(text)?.let { AdBlock.ahead.value = it }
        }
        reply(id, doc, answer.code, formatHeadersJson(answer.headers), text)
    }

    private fun reply(id: Int, doc: String, status: Int, headersJson: String, body: String) {
        // Quoted here, on the network thread: a state machine is large.
        val script = doneScript(id, status, headersJson, body, doc)
        main.post { runCatching { view.evaluateJavascript(script, null) } }
    }

    private fun sayGoodbye(registrationUrl: String, headers: Headers, old: String, seq: Long) {
        val body = PlayerDeviceRecord.goodbye(seq)
        fetch(ROUTES.kept, PlayerDeviceRecord.deviceUrl(registrationUrl, old), "DELETE", headers, body) { answer, error, _ ->
            Logbook.log("previous player device taken off -> ${answer?.code ?: error}")
        }
    }

    companion object {
        private val RELAYED = Regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.spotify\\.com/(connect-state|track-playback)/v1/")

        /** The play reports: what puts a song in the account's history. */
        private val REPORTS = Regex("^https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.spotify\\.com/melody/v1/msg/")
        private val NOT_RELAYED = Regex("^https://(accounts|challenge|www)\\.spotify\\.com/")
        private val COMMAND = Regex("/connect-state/v1/(player/command|connect/transfer)/")

        /** Chromium's errors for a request that never left the phone. */
        private val UNSENT = listOf("ERR_NAME_NOT_RESOLVED", "ERR_INTERNET_DISCONNECTED", "ERR_ADDRESS_UNREACHABLE", "ERR_CONNECTION_REFUSED", "Cronet ")

        /** Header names the page's `fetch` must not carry over (transport, cookies, the WebView's mark). */
        private val NOT_CARRIED = setOf("host", "content-length", "connection", "accept-encoding", "x-requested-with", "cookie")

        /** The route kept for this session, shared by every page of the process. */
        private val ROUTES = RelayRoutes { Build.VERSION.SDK_INT >= 34 || CronetStack.available }

        fun isRelayed(url: String) = (RELAYED.containsMatchIn(url) || REPORTS.containsMatchIn(url)) && !NOT_RELAYED.containsMatchIn(url)

        /**
         * The headers a relayed request carries: the page's own (its token, client token...), then
         * what Chrome adds by itself, which neither the page's `fetch` nor OkHttp sets. [page] is
         * the identity the page presents; the fallbacks stand in for it until it arrives.
         */
        fun relayHeaders(given: JsonObject, page: JsonObject?, userAgent: String, language: String, secChUa: String): Headers {
            val headers = Headers.Builder()
            given.forEach { (key, value) ->
                val text = (value as? JsonPrimitive)?.contentOrNull
                // Not every header the page may set is one OkHttp takes.
                if (text != null && key.lowercase() !in NOT_CARRIED) runCatching { headers.add(key, text) }
            }
            fun fromPage(name: String, fallback: String) = page?.text(name)?.takeIf { it.isNotEmpty() } ?: fallback
            headers["User-Agent"] = fromPage("userAgent", userAgent)
            headers["Origin"] = "https://open.spotify.com"
            headers["Referer"] = "https://open.spotify.com/"
            if (headers["Accept"] == null) headers["Accept"] = "*/*"
            // RFC 9218: what Chromium sends with a fetch() from a page.
            if (headers["Priority"] == null) headers["Priority"] = "u=1, i"
            headers["Sec-Fetch-Site"] = "same-site"
            headers["Sec-Fetch-Mode"] = "cors"
            headers["Sec-Fetch-Dest"] = "empty"
            headers["Accept-Language"] = fromPage("acceptLanguage", language)
            headers["sec-ch-ua"] = fromPage("brands", secChUa)
            headers["sec-ch-ua-mobile"] = fromPage("mobile", "?0")
            headers["sec-ch-ua-platform"] = "\"${fromPage("platform", "Linux")}\""
            return headers.build()
        }

        /** An answer's headers as the JSON object the page's `new Response(...)` takes. */
        fun formatHeadersJson(headers: List<Pair<String, String>>): String =
            buildJsonObject { headers.forEach { (name, value) -> put(name, value) } }.toString()

        /** The call that hands an answer back to the page; every value is quoted as JSON. */
        fun doneScript(id: Int, status: Int, headersJson: String, body: String, doc: String): String =
            "window.__mspNetDone && window.__mspNetDone($id, $status, ${JsonPrimitive(headersJson)}, ${JsonPrimitive(body)}, ${JsonPrimitive(doc)})"

        private fun registeredDevice(body: String): String? = runCatching {
            (Json.parseToJsonElement(body).jsonObject["device"] as? JsonObject)?.text("device_id")
        }.getOrNull()?.takeIf { it.isNotEmpty() }

        /** The path with device ids hidden, for the log. */
        private fun shortPath(url: String) = url.substringBefore('?').substringAfter(".com").replace(Regex("[0-9a-f]{20,}"), "…")

        private fun JsonObject.text(key: String): String? =
            (this[key] as JsonElement?)?.takeIf { it !is JsonNull }?.let { (it as? JsonPrimitive)?.contentOrNull }

        /** Wraps window.fetch; the same pattern as [RELAYED]. */
        private val SCRIPT = """
            (() => {
              if (window.__mspNetInstalled || !window.MyspotiNet) return;
              window.__mspNetInstalled = true;
              // The identity this page really presents, read from the browser itself and handed to
              // the host, which echoes it on every relayed request. Written by hand before, the
              // relayed headers contradicted the page's own (a grease brand that read
              // "Not:A-Brand" against the page's "Not?A_Brand", and "en" against its "fr-CH"):
              // a client whose headers disagree with its page is what a server-side gate can spot.
              try {
                const d = navigator.userAgentData || {};
                const langs = (navigator.languages && navigator.languages.length) ? navigator.languages : [navigator.language];
                window.MyspotiNet.postMessage(JSON.stringify({ type: 'identity', value: {
                  userAgent: navigator.userAgent,
                  brands: (d.brands || []).map(b => '"' + b.brand + '";v="' + b.version + '"').join(', '),
                  mobile: d.mobile === true ? '?1' : '?0',
                  platform: d.platform || 'Linux',
                  // Chromium's own shape: the first language plain, then q=0.9, 0.8, ...
                  acceptLanguage: langs.map((l, i) => i === 0 ? l : l + ';q=0.' + Math.max(1, 10 - i)).join(','),
                }}));
              } catch (e) { /* the host keeps its fallback identity */ }
              // The player's media elements, often never added to the document: the bridge
              // silences them during an ad ("media.mute") or while the song is unheard here
              // ("media.hush"); one started then starts silent.
              // Silent is a tiny volume, never muted: Chromium pauses muted media of a hidden page.
              const media = new Set();
              window.__mspMedia = media;
              // Held silent from its first play while the flags stand: the page raises its own
              // volume after a mute (a new song, its fade-in, a Connect volume), which left an ad heard.
              const silence = el => {
                if (el.__mspGuard) return;
                el.__mspGuard = () => { if ((window.__mspMuted || window.__mspHushed) && !el.muted && el.volume > 0.001) el.volume = 0.001; };
                el.addEventListener('volumechange', el.__mspGuard);
                el.addEventListener('playing', el.__mspGuard);
              };
              window.__mspSilence = silence;
              const play = HTMLMediaElement.prototype.play;
              HTMLMediaElement.prototype.play = function () {
                media.add(this);
                silence(this);
                if (window.__mspMuted || window.__mspHushed) { this.muted = false; this.volume = 0.001; }
                return play.apply(this, arguments);
              };
              const relayed = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/(connect-state|track-playback)\/v1\//;
              const notRelayed = /^https:\/\/(accounts|challenge|www)\.spotify\.com\//;
              // The play reports (REPORTS on the host side), relayed only once this page's device
              // is registered: until then the page boots exactly as in 2.0.1.
              const reports = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/melody\/v1\/msg\//;
              const registration = /^https:\/\/([a-z0-9-]+\.)*spotify\.com\/track-playback\/v1\/devices(\?|$)/;
              let registered = false;
              const pending = new Map();
              let seq = 0;
              // This document's own mark on its requests: ids start again at 1 in every page, and an
              // answer relayed for the page before a reload must not resolve the new page's request
              // of the same id.
              const doc = Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
              const original = window.fetch;
              const command = /player\/command|connect\/transfer/;
              // A refused play or transfer (free accounts in some countries): the app tries another way.
              // late: the command was acknowledged but nothing played (see trust): the host judges it
              // more than its usual few seconds after the play.
              // kind: what was refused (a transfer, or the command's endpoint: play, seek_to...). The
              // app stops trying other ways once two kinds were refused: the account is refused everything.
              const kindOf = (url, body) => {
                if (/connect\/transfer/.test(url)) return 'transfer';
                try { const c = JSON.parse(body).command; return (c && c.endpoint) || 'command'; } catch (e) { return 'command'; }
              };
              const tell = (status, url, late, body) => {
                if ((status === 402 || status === 403) && command.test(url) && window.MyspotiHost) {
                  try { window.MyspotiHost.postMessage(JSON.stringify({ type: 'refused', status, late: !!late, kind: kindOf(url, body), path: url.split('?')[0].replace(/^.*\/v1\//, '').replace(/\/from\/.*$/, '') })); } catch (e) { /* host gone */ }
                }
              };
              const note = (value) => { try { window.MyspotiNet.postMessage(JSON.stringify(Object.assign({ type: 'direct' }, value))); } catch (e) { /* host gone */ } };
              // Some free accounts get every relayed command refused (402 COMMAND_FAILED) while the
              // same account plays in apps that send them from the page itself (Spotui): a refused
              // command is sent once more that way, and the page's commands keep going that way if
              // it took. Kept only if something plays within 10 s: a command sent from the page can
              // be acknowledged and never delivered (X-Requested-With, see above).
              const plays = () => [...media].some(m => !m.paused && !m.ended && m.readyState > 2);
              const trust = (url, body) => {
                if (window.__mspDirect) return;
                window.__mspDirect = true;
                setTimeout(() => {
                  const kept = plays();
                  if (!kept) window.__mspDirect = false;
                  note({ kept });
                  // Acknowledged and never delivered: the page showed a song at 0:00 that never
                  // started (reported after 2.0.1: "I can press play, the clock moves, nothing
                  // plays"). Told as a refusal, so the app's fallbacks run and, failing all of
                  // them, the user is told instead of left on a silent player.
                  if (!kept) tell(402, url, true, body);
                }, 10000);
              };
              const direct = (url, init) => original.call(window, url, init).then(r => { tell(r.status, url, false, init && init.body); return r; });
              window.__mspNetDone = (id, status, headers, body, from) => {
                if (from !== doc) {
                  try { window.MyspotiNet.postMessage(JSON.stringify({ type: 'stale', id })); } catch (e) { /* host gone */ }
                  return;
                }
                const p = pending.get(id);
                if (!p) return;
                pending.delete(id);
                if (!status) return p.reject(new TypeError('Failed to fetch'));
                if (status >= 200 && status < 300 && p.method === 'POST' && registration.test(p.url)) registered = true;
                const relayedAnswer = () => {
                  const noBody = status === 204 || status === 205 || status === 304;
                  return new Response(noBody ? null : body, { status, headers: JSON.parse(headers) });
                };
                if (status === 402 && command.test(p.url) && !window.__mspDirect) {
                  original.call(window, p.url, p.init).then(r => {
                    note({ status: r.status });
                    const sentBody = p.init && p.init.body;
                    if (r.ok) trust(p.url, sentBody); else tell(r.status, p.url, false, sentBody);
                    p.resolve(r);
                  }, () => { tell(status, p.url, false, p.init && p.init.body); p.resolve(relayedAnswer()); });
                  return;
                }
                tell(status, p.url, false, p.init && p.init.body);
                p.resolve(relayedAnswer());
              };
              window.fetch = function (input, init) {
                const url = typeof input === 'string' ? input : (input instanceof URL ? input.href : null);
                const body = init && init.body;
                const report = registered && !!url && reports.test(url) && typeof body === 'string' &&
                  ((init && init.method) || 'GET').toUpperCase() === 'POST';
                if (!url || !(relayed.test(url) || report) || notRelayed.test(url) || (body != null && typeof body !== 'string')) return original.apply(this, arguments);
                if (window.__mspDirect && command.test(url)) return direct(url, init);
                const headers = {};
                new Headers((init && init.headers) || {}).forEach((v, k) => { headers[k] = v; });
                const method = ((init && init.method) || 'GET').toUpperCase();
                return new Promise((resolve, reject) => {
                  const id = ++seq;
                  pending.set(id, { resolve, reject, url, init, method });
                  window.MyspotiNet.postMessage(JSON.stringify({ id, doc, url, method, headers, body: body == null ? null : body }));
                });
              };
            })();
        """.trimIndent()
    }
}
