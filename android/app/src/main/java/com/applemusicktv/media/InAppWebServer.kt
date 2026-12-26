package com.applemusicktv.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.applemusicktv.data.CrossfadePreferences
import com.applemusicktv.data.ServerPreferences
import com.applemusicktv.data.StandalonePreferences
import com.applemusicktv.data.LyricsOffsetPreferences
import com.applemusicktv.data.MutPreferences
import com.applemusicktv.data.NetworkLog
import com.applemusicktv.data.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.*
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyStore
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import java.text.SimpleDateFormat
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class InAppWebServer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: MutPreferences,
    private val repo: MusicRepository,
    private val lyricsOffsetPrefs: LyricsOffsetPreferences,
    private val crossfadePrefs: CrossfadePreferences,
    private val standalonePrefs: StandalonePreferences,
    private val serverPrefs: ServerPreferences,
    private val beatAnalyzer: BeatAnalyzer,
    private val appleClient: AppleDirectClient,
    private val guestPrefs: com.applemusicktv.data.GuestQueuePreferences,
) {
    private val logs = ArrayDeque<String>(300)
    private val sseClients = java.util.concurrent.CopyOnWriteArrayList<java.io.OutputStream>()
    // Port 8001: live event stream for curl
    private val eventClients = java.util.concurrent.CopyOnWriteArrayList<java.io.OutputStream>()
    private var job: Job? = null
    private var eventJob: Job? = null
    private var appScope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var eventSocket: ServerSocket? = null
    // True only when the main listener actually came up over TLS. serverUrl() reads this so the
    // scheme it advertises (guest QR/link, sign-in banner, :8080 status url) matches the real
    // socket — on this Fire TV the PKCS12 unwrap fails and we fall back to plain HTTP, and an
    // https:// link at a plain-HTTP socket is exactly the "site can't be reached" the guest hit.
    @Volatile private var tlsActive = false
    @Volatile private var listenerReady = false
    private val _serverUrlFlow = MutableStateFlow("")
    val serverUrlFlow: StateFlow<String> get() = _serverUrlFlow
    val port = 8080
    val eventPort = 8081

    /**
     * Phone-keyboard relay for the on-TV Apple sign-in WebView (AppleSignInScreen).
     * While that dialog is open it registers a handler here; the /signin page on this server
     * POSTs {target, text, enter} to /relay-input and the handler mirrors the text into the
     * focused web field via JS — so the password is typed on the phone, not mangled by the
     * Fire TV on-screen keyboard. Returns false when no usable field/WebView exists.
     * CRITICAL: [text] is a password — never log it (length + target only, see handleRelay).
     */
    @Volatile var signInRelay: ((target: String, text: String, enter: Boolean) -> Boolean)? = null

    /**
     * "Open the Apple sign-in on the TV" requests from the phone page (POST /request-signin).
     * Onboarding and Dev-menu ViewModels collect this and open their AppleSignInScreen dialog, so
     * choosing the keyboard option on the phone brings the login up on the TV by itself — the user
     * never has to hunt for the on-TV button first. Replay 0: a request with nobody listening
     * (app on the home screen) is dropped, not queued to pop a dialog later at a weird time.
     */
    val signInRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)

    // ── Guest Queue (S6) ────────────────────────────────────────────────────
    // PlayerViewModel registers these (it owns the queue); the /guest* routes below enforce the
    // TV-set permission level server-side before ever invoking them. Token rotates per QR display.
    @Volatile var guestAddToQueue: ((com.applemusicktv.data.model.Song) -> Unit)? = null
    @Volatile var guestPlayNext: ((com.applemusicktv.data.model.Song) -> Unit)? = null
    @Volatile var guestMoveUserQueue: ((from: Int, to: Int) -> Unit)? = null
    @Volatile var guestTogglePlayPause: (() -> Unit)? = null
    @Volatile var guestPlayUserQueue: ((index: Int) -> Unit)? = null
    @Volatile var guestJumpMainQueue: ((offset: Int) -> Unit)? = null
    @Volatile var guestStateProvider: (() -> GuestSnapshot)? = null

    /** Read-only view of playback for the guest page (now-playing + the guest-managed queue). */
    data class GuestSnapshot(
        val nowTitle: String?,
        val nowArtist: String?,
        val nowArtworkUrl: String?,
        val isPlaying: Boolean,
        val queue: List<com.applemusicktv.data.model.Song>,          // guest-added "Up Next"
        val mainQueue: List<com.applemusicktv.data.model.Song> = emptyList(),  // the TV's own upcoming queue
    )

    private val wsPrefs = context.getSharedPreferences("webserver_prefs", Context.MODE_PRIVATE)
    /** User toggle (Dev → Web Server). Default ON. */
    val isEnabled: Boolean get() = wsPrefs.getBoolean("web_enabled", true)
    val running: Boolean get() = job?.isActive == true

    /** Called once at app start: remember the scope and start only if enabled. */
    fun boot(scope: CoroutineScope) {
        appScope = scope
        if (isEnabled || guestPrefs.enabled()) start(scope)
        // Keep the server reachable for GUESTS even when the phone web server is toggled off. If
        // Guest Queue gets enabled from the TV while the web server is off, bring the socket up.
        scope.launch {
            guestPrefs.enabled.collect { on -> if (on && job?.isActive != true) appScope?.let { start(it) } }
        }
    }

    /** Toggle from Settings — starts or stops the phone web server and persists the choice. */
    fun setEnabled(on: Boolean) {
        wsPrefs.edit().putBoolean("web_enabled", on).apply()
        if (on) appScope?.let { start(it) }
        else if (!guestPrefs.enabled()) stop()  // keep serving /guest* when guests still need it
    }

    /**
     * HTTPS listener using the self-signed keystore shipped in assets (server.jks).
     * The phone browser warns once about the untrusted cert — tap proceed. This stops the
     * sign-in relay password (and token pastes) travelling the LAN in plaintext; it is NOT
     * verification-grade TLS (the keystore password is in the APK, so anyone with the APK
     * could mint a lookalike cert — passive sniffing is what's being prevented).
     * Falls back to plain HTTP if TLS init fails for any reason, so the page never bricks.
     */
    private fun createListenerSocket(): ServerSocket {
        // TLS on this Fire TV (MTK, API 30) is a proven dead end: Conscrypt has no PBKDF2 so the
        // bundled PKCS12 can't unwrap, framework BouncyCastle is stripped, and runtime AndroidKeyStore
        // keygen hung the box twice. So :8080 serves plain HTTP (LAN-only, trusted home network). We
        // still TRY the bundled PKCS12 first in case a future ROM can parse it, then fall back to HTTP.
        try {
            val pw = "amtvtls".toCharArray()
            // keytool emits PKCS12 by default; Android's default type (BKS) rejects it
            // with "Wrong version of key store" (seen live 2026-12-10), so ask for PKCS12.
            val ks = try { KeyStore.getInstance("PKCS12") } catch (_: Exception) { KeyStore.getInstance(KeyStore.getDefaultType()) }
            context.assets.open("server.jks").use { ks.load(it, pw) }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, pw)
            val sslCtx = SSLContext.getInstance("TLS")
            sslCtx.init(kmf.keyManagers, null, null)
            val sock = sslCtx.serverSocketFactory.createServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port))
            }
            serverSocket = sock
            tlsActive = true
            return sock
        } catch (e: Exception) {
            addLog("WARN", "TLS init failed (${e.message}) — serving plain HTTP")
            val sock = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress("0.0.0.0", port))
            }
            serverSocket = sock
            tlsActive = false
            return sock
        }
    }

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) {
            if (listenerReady) refreshServerUrl()
            return
        }
        appScope = scope
        // Stream network-request lines live too, so :8081 and the web page show ALL logs, not just app logs.
        NetworkLog.listener = { line -> broadcastLive(line) }
        // Let any class log to this stream without injecting the server (nav, data loads, lyrics source…).
        com.applemusicktv.data.AppLog.sink = { level, msg -> addLog(level, msg) }
        job = scope.launch(Dispatchers.IO) {
            val server = try {
                createListenerSocket()
            } catch (e: Exception) {
                listenerReady = false
                tlsActive = false
                _serverUrlFlow.value = ""
                addLog("ERROR", "Web server bind failed on 0.0.0.0:$port: ${e.message}")
                return@launch
            }
            listenerReady = true
            val boundUrl = computeServerUrl()
            _serverUrlFlow.value = boundUrl
            if (boundUrl.isNotEmpty()) {
                addLog("OK", "Web server started — open $boundUrl on your phone (tls=$tlsActive)")
                val ip = boundUrl.substringAfter("://").substringBefore(":")
                addLog("OK", "Event stream: curl http://$ip:$eventPort")
            } else {
                addLog("WARN", "Web server bound on 0.0.0.0:$port (tls=$tlsActive) — no LAN IPv4 detected yet")
            }
            while (isActive) {
                try {
                    val s = server.accept()
                    launch { handle(s) }
                } catch (_: Exception) {
                    if (!isActive) break
                }
            }
            listenerReady = false
            _serverUrlFlow.value = ""
            runCatching { server.close() }
        }
        eventJob = scope.launch(Dispatchers.IO) {
            val server = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", eventPort))
                }.also { eventSocket = it }
            } catch (e: Exception) {
                addLog("WARN", "Event port $eventPort bind failed: ${e.message}")
                return@launch
            }
            while (isActive) {
                try {
                    val s = server.accept()
                    launch { handleEvent(s) }
                } catch (_: Exception) {
                    if (!isActive) break
                }
            }
            runCatching { server.close() }
        }
    }

    /** Ensure the listener is active and refresh the advertised LAN URL once bound. */
    fun ensureRunning(fallbackScope: CoroutineScope? = null) {
        val targetScope = appScope ?: fallbackScope
        if (job?.isActive != true && targetScope != null) {
            start(targetScope)
        } else if (listenerReady) {
            refreshServerUrl()
        }
    }

    // Close the sockets too — cancelling the job alone leaves accept() blocked and the port bound.
    fun stop() {
        job?.cancel(); eventJob?.cancel()
        listenerReady = false
        tlsActive = false
        _serverUrlFlow.value = ""
        runCatching { serverSocket?.close() }; serverSocket = null
        runCatching { eventSocket?.close() }; eventSocket = null
        addLog("OK", "Web server stopped")
    }

    fun addLog(level: String, msg: String) {
        val t = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "[$t][$level] $msg"
        synchronized(logs) {
            if (logs.size >= 300) logs.removeFirst()
            logs.addLast(line)
        }
        broadcastLive(line)
        // Debug mirror to the PC proxy console. SKIP when the proxy isn't reachable —
        // otherwise every log line blocks an IO thread up to connectTimeout (1s) trying
        // to reach a dead host. In standalone-primary mode the app logs constantly during
        // playback, which saturated the IO dispatcher and starved Coil image decode →
        // stuttery menu scroll. The :8081 SSE stream still carries logs live.
        if (!serverPrefs.serverReachable) return
        appScope?.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val body = """{"level":"$level","msg":${org.json.JSONObject.quote(msg)}}"""
                val conn = java.net.URL("${repo.serverBaseUrl()}/api/log")
                    .openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 1000
                conn.readTimeout = 1000
                conn.outputStream.write(body.toByteArray())
                conn.responseCode
                conn.disconnect()
            } catch (_: Exception) {}
        }
    }

    /** Push one line to every live listener — SSE (web page) and the raw :8081 event stream. */
    private fun broadcastLive(line: String) {
        val sseData = "data: ${line.replace("\n", " ")}\n\n".toByteArray()
        val deadSse = mutableListOf<java.io.OutputStream>()
        for (out in sseClients) { try { out.write(sseData); out.flush() } catch (_: Exception) { deadSse.add(out) } }
        sseClients.removeAll(deadSse)
        val eventLine = "${line.replace("\n", " ")}\n".toByteArray()
        appScope?.launch(kotlinx.coroutines.Dispatchers.IO) {
            val dead = mutableListOf<java.io.OutputStream>()
            for (out in eventClients) { try { out.write(eventLine); out.flush() } catch (_: Exception) { dead.add(out) } }
            eventClients.removeAll(dead)
        }
    }

    fun getLogs(): List<String> = synchronized(logs) { logs.toList() }

    /** Resolves real LAN IPv4 (Ethernet, Wi-Fi, then legacy WifiManager). Compatible with minSdk 23. */
    private fun resolveLocalIpv4(): String {
        // 1. ConnectivityManager (API 23+): prefers active Ethernet / Wi-Fi link
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val isLan = caps != null && (
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                )
            if (active != null && isLan) {
                val addrs = cm.getLinkProperties(active)?.linkAddresses.orEmpty()
                    .mapNotNull { it.address as? Inet4Address }
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
                val best = addrs.firstOrNull { it.isSiteLocalAddress } ?: addrs.firstOrNull()
                if (best != null && !best.hostAddress.isNullOrBlank()) return best.hostAddress!!
            }
        }

        // 2. NetworkInterface enumeration (works on Ethernet/Wi-Fi on all Android TVs)
        runCatching {
            val skipPrefixes = listOf("lo", "tun", "tap", "ppp", "rmnet", "ccmni", "pdp", "dummy", "v4-", "ipsec", "utun", "wg")
            val candidates = mutableListOf<Pair<Int, String>>()
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name?.lowercase(Locale.US).orEmpty()
                if (skipPrefixes.any { name.startsWith(it) }) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address) continue
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
                    val host = addr.hostAddress ?: continue
                    val priority = when {
                        (name.startsWith("eth") || name.startsWith("en")) && addr.isSiteLocalAddress -> 0
                        (name.startsWith("wlan") || name.startsWith("wl")) && addr.isSiteLocalAddress -> 1
                        addr.isSiteLocalAddress -> 2
                        else -> 3
                    }
                    candidates += priority to host
                }
            }
            val best = candidates.minByOrNull { it.first }?.second
            if (!best.isNullOrBlank()) return best
        }

        // 3. Last fallback: legacy WifiManager (ignore 0.0.0.0)
        runCatching {
            @Suppress("DEPRECATION")
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val ip = wm?.connectionInfo?.ipAddress ?: 0
            if (ip != 0) {
                return "${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}.${ip shr 24 and 0xff}"
            }
        }
        return ""
    }

    private fun computeServerUrl(): String {
        val ip = resolveLocalIpv4()
        if (ip.isEmpty()) return ""
        val scheme = if (tlsActive) "https" else "http"
        return "$scheme://$ip:$port"
    }

    fun refreshServerUrl(): String {
        val url = if (listenerReady) computeServerUrl() else ""
        _serverUrlFlow.value = url
        return url
    }

    fun serverUrl(): String {
        if (!listenerReady) return ""
        val url = computeServerUrl()
        if (_serverUrlFlow.value != url) _serverUrlFlow.value = url
        return url
    }

    private fun readHttpLine(input: InputStream, maxBytes: Int = 8192): String? {
        val buf = ByteArrayOutputStream(128)
        var count = 0
        while (count < maxBytes) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                buf.write(b)
                count++
            }
        }
        return buf.toString("ISO-8859-1")
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(data, offset, length - offset)
            if (n == -1) break
            offset += n
        }
        return if (offset == length) data else data.copyOf(offset)
    }

    private suspend fun handle(socket: Socket) {
        var keepOpenForSse = false
        try {
            socket.soTimeout = 12_000
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream(), 8192)
            val out = BufferedOutputStream(socket.getOutputStream())
            val reqLine = readHttpLine(input) ?: return
            val parts = reqLine.trim().split(" ")
            val method = parts.getOrNull(0)?.uppercase(Locale.US) ?: "GET"
            val path   = parts.getOrNull(1) ?: "/"
            val hdrs = mutableMapOf<String, String>()
            while (true) {
                val line = readHttpLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    hdrs[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                }
            }
            if (hdrs["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            var body = ""
            if (method == "POST") {
                val len = (hdrs["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 1_048_576)
                if (len > 0) {
                    body = String(readExactBytes(input, len), Charsets.UTF_8)
                }
            }
            val route = path.substringBefore('?')
            val query = path.substringAfter('?', "").split('&').filter { it.contains('=') }
                .associate { pair ->
                    val k = pair.substringBefore('=')
                    val rawV = pair.substringAfter('=')
                    k to runCatching { URLDecoder.decode(rawV, "UTF-8") }.getOrDefault(rawV)
                }
            when {
                route == "/favicon.ico" ->
                    send(out, 204, "text/plain", "")
                // Web server toggled OFF but still up for guests: block every management route,
                // keep only the /guest* surface reachable.
                !isEnabled && !route.startsWith("/guest") ->
                    send(out, if (method == "GET") 200 else 403, "text/html",
                        if (com.applemusicktv.util.AppLocale.isPortuguese())
                            "<!DOCTYPE html><meta charset=UTF-8><body style='font-family:-apple-system,sans-serif;background:#0a0a0a;color:#888;padding:40px;text-align:center'><h2>Servidor web do celular desativado</h2><p>Ative na TV (Configurações &rarr; Sistema) para gerenciar seu token aqui.<br>A Fila de Convidados continua acessível.</p></body>"
                        else
                            "<!DOCTYPE html><meta charset=UTF-8><body style='font-family:-apple-system,sans-serif;background:#0a0a0a;color:#888;padding:40px;text-align:center'><h2>Phone web server is off</h2><p>Turn it on from the TV (Settings &rarr; System) to manage your token here.<br>The Guest Queue is still reachable.</p></body>")
                method == "GET"  && route == "/"             -> send(out, 200, "text/html", html())
                method == "GET"  && route == "/status"       -> send(out, 200, "application/json", status())
                method == "GET"  && route == "/logs"         -> send(out, 200, "application/json", logsJson())
                method == "GET"  && route == "/stream"       -> { keepOpenForSse = true; handleSse(socket, out); return }

                method == "GET"  && route == "/netlogs"      -> send(out, 200, "application/json", netLogsJson())
                method == "GET"  && route == "/signin"       -> send(out, 200, "text/html", signInHtml(), "Cache-Control: no-store\r\n")
                method == "GET"  && route == "/relay-status" -> send(out, 200, "application/json", "{\"active\":${signInRelay != null}}", "Cache-Control: no-store\r\n")
                method == "GET"  && route == "/report"       -> send(out, 200, "text/plain", bugReport(), "Content-Disposition: attachment; filename=\"amtv-bugreport.txt\"\r\n")
                method == "POST" && route == "/clear-crash"        -> { com.applemusicktv.util.CrashReporter.clear(context); addLog("OK", "Crash log cleared"); redirect(out, "/") }
                method == "POST" && route == "/set-token"          -> { applyToken(parseField(body, "mut")); redirect(out, "/") }
                method == "POST" && route == "/relay-input"        -> handleRelay(out, body)
                method == "POST" && route == "/request-signin"     -> { signInRequests.tryEmit(Unit); redirect(out, "/signin") }
                method == "POST" && route == "/clear-token"        -> { prefs.setMUT(""); addLog("WARN", "Token cleared"); redirect(out, "/") }
                method == "POST" && route == "/set-lyrics-offset"  -> { applyLyricsOffset(parseField(body, "offset")); redirect(out, "/") }
                method == "POST" && route == "/set-beat-latency"   -> { applyBeatLatency(parseField(body, "latency")); redirect(out, "/") }
                method == "POST" && route == "/set-crossfade"      -> { applyCrossfade(parseField(body, "crossfade")); redirect(out, "/") }
                method == "POST" && route == "/set-standalone"     -> { applyStandalone(parseField(body, "standalone")); redirect(out, "/") }
                method == "POST" && route == "/set-server-ip"      -> { applyServerIp(parseField(body, "serverip")); redirect(out, "/") }
                method == "POST" && route == "/set-volume-leveling" -> { applyVolumeLeveling(parseField(body, "vol")); redirect(out, "/") }
                method == "POST" && route == "/set-background-play" -> { applyBackgroundPlay(parseField(body, "bg")); redirect(out, "/") }
                method == "POST" && route == "/set-guest-level"    -> { applyGuestLevel(parseField(body, "level")); redirect(out, "/") }
                // Guest Queue (S6) — all routes 403 unless level != Off AND the ?t= token is current.
                method == "GET"  && route == "/guest"          -> if (guestAuthorized(query)) send(out, 200, "text/html", guestHtml(query["t"] ?: ""), "Cache-Control: no-store\r\n") else send(out, 403, "text/plain", if (com.applemusicktv.util.AppLocale.isPortuguese()) "A Fila de Convidados está desativada ou este link expirou. Peça para a TV mostrar um novo QR code." else "Guest queue is off, or this link expired. Ask the TV to show a fresh QR code.")
                method == "GET"  && route == "/guest-api"      -> if (guestAuthorized(query)) send(out, 200, "application/json", guestApiJson(), "Cache-Control: no-store\r\n") else send(out, 403, "application/json", "{\"error\":\"forbidden\"}")
                method == "GET"  && route == "/guest-search"   -> if (guestAuthorized(query)) send(out, 200, "application/json", guestSearchJson(query["q"] ?: ""), "Cache-Control: no-store\r\n") else send(out, 403, "application/json", "{\"error\":\"forbidden\"}")
                method == "POST" && route == "/guest-add"      -> handleGuestAdd(out, query, body)
                method == "POST" && route == "/guest-move"     -> handleGuestMove(out, query, body)
                method == "POST" && route == "/guest-transport" -> handleGuestTransport(out, query, body)
                method == "POST" && route == "/guest-play"     -> handleGuestPlay(out, query, body)
                else -> send(out, 404, "text/plain", "Not found")
            }
            out.flush()
            if (socket !is SSLSocket) runCatching { socket.shutdownOutput() }
        } catch (_: Exception) {
        } finally {
            if (!keepOpenForSse) runCatching { socket.close() }
        }
    }

    private fun applyBeatLatency(raw: String) {
        val ms = raw.trim().toLongOrNull()
        if (ms == null || ms < 0) { addLog("ERROR", "Invalid beat latency: $raw"); return }
        beatAnalyzer.latencyMs = ms
        beatAnalyzer.resetBeat()
        addLog("OK", "Beat latency set to ${ms}ms — buffer reset")
    }

    /** Player settings live in the "player_state" prefs the ViewModel owns. */
    private fun playerPrefs() = context.getSharedPreferences("player_state", Context.MODE_PRIVATE)

    private fun applyVolumeLeveling(raw: String) {
        val on = raw.trim() == "1"
        GainProcessor.enabled = on   // takes effect on the audio thread immediately
        playerPrefs().edit().putBoolean("volume_leveling", on).apply()
        addLog("OK", "Volume leveling ${if (on) "ON" else "OFF"}")
    }

    private fun applyBackgroundPlay(raw: String) {
        val on = raw.trim() == "1"
        playerPrefs().edit().putBoolean("background_play", on).apply()
        addLog("OK", "Background play ${if (on) "ON" else "OFF"} — applies on next launch")
    }

    private fun applyServerIp(raw: String) {
        val ip = raw.trim()
        serverPrefs.setPcServerIp(ip)
        addLog("OK", if (ip.isEmpty()) "Proxy IP cleared — using the built-in default"
                     else "Proxy IP set to $ip")
    }

    private fun applyStandalone(raw: String) {
        val on = raw.trim() == "1" || raw.trim().equals("true", ignoreCase = true)
        standalonePrefs.setEnabled(on)
        addLog("OK", "Standalone playback ${if (on) "ON" else "OFF"} — applies from next song")
    }

    private fun applyCrossfade(raw: String) {
        val ms = raw.trim().toLongOrNull()
        if (ms == null) { addLog("ERROR", "Invalid crossfade: $raw"); return }
        crossfadePrefs.setDuration(ms)
        addLog("OK", "Crossfade set to ${crossfadePrefs.getDuration()}ms — applies from next song")
    }

    private fun applyLyricsOffset(raw: String) {
        val ms = raw.trim().toLongOrNull()
        if (ms == null) { addLog("ERROR", "Invalid offset: $raw"); return }
        lyricsOffsetPrefs.setOffset(ms)
        addLog("OK", "Lyrics offset set to ${ms}ms")
    }

    private fun applyToken(mut: String) {
        if (mut.length < 20) { addLog("ERROR", "Token too short"); return }
        prefs.setMUT(mut)
        addLog("OK", "Music-User-Token saved (${mut.length} chars)")
        appScope?.launch {
            runCatching { repo.syncMUTToServer(mut) }.onFailure { addLog("WARN", "Server MUT sync failed: ${it.message}") }
        }
    }


    private suspend fun handleEvent(socket: Socket) {
        try {
            socket.soTimeout = 0
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream(), 4096)
            val out = socket.getOutputStream()
            // Drain HTTP request headers
            while (true) {
                val line = readHttpLine(input) ?: break
                if (line.isEmpty()) break
            }
            val header = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nAccess-Control-Allow-Origin: *\r\n\r\n"
            out.write(header.toByteArray()); out.flush()
            // Dump EVERYTHING on connect: network request log + full app log backlog,
            // then keep streaming live app logs. `curl http://<firetv-ip>:8081`.
            out.write("===== NETWORK REQUESTS =====\n".toByteArray())
            for (n in NetworkLog.getAll()) { out.write("${n}\n".toByteArray()) }
            out.write("===== APP LOG =====\n".toByteArray())
            val backlog = synchronized(logs) { logs.toList() }
            for (l in backlog) { out.write("${l}\n".toByteArray()) }
            out.write("===== LIVE =====\n".toByteArray()); out.flush()
            eventClients.add(out)
            try { while (!socket.isClosed) delay(500) } catch (_: Exception) {}
            eventClients.remove(out)
        } catch (_: Exception) {
        } finally {
            runCatching { socket.close() }
        }
    }

    private suspend fun handleSse(socket: Socket, out: BufferedOutputStream) {
        try {
            socket.soTimeout = 0
            val header = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nAccess-Control-Allow-Origin: *\r\n\r\n"
            out.write(header.toByteArray()); out.flush()
            sseClients.add(out)
            try { while (!socket.isClosed) delay(1000) } catch (_: Exception) {}
            sseClients.remove(out)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun send(out: BufferedOutputStream, code: Int, type: String, body: String, extra: String = "") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val status = mapOf(200 to "OK", 204 to "No Content", 302 to "Found", 303 to "See Other", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 409 to "Conflict", 503 to "Service Unavailable")[code] ?: "Error"
        val resp = "HTTP/1.1 $code $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n$extra\r\n"
        out.write(resp.toByteArray(Charsets.US_ASCII))
        if (bytes.isNotEmpty()) out.write(bytes)
    }

    private fun redirect(out: BufferedOutputStream, to: String) = send(out, 303, "text/plain", "", "Location: $to\r\n")

    /**
     * POST /relay-input {target:'email'|'password'|'code', text, enter} — phone page → TV WebView.
     * 409 (with a human-readable reason) when no sign-in is open on the TV, so the phone page can
     * say "open Sign In on the TV first" instead of falsely claiming the text was sent.
     * The [text] value is NEVER written to any log (app log, :8081 stream, proxy mirror, bug report):
     * only target + length + enter are recorded.
     */
    // ── Guest Queue (S6) handlers ────────────────────────────────────────────
    // Permission level + rotating token are enforced HERE, server-side, on every /guest* route:
    // Off → 403 everything; stale/missing token → 403; each action additionally checks its level.
    // Guest input is sanitised (ids/titles length-capped, no HTML/JS reflection of raw strings —
    // JSON goes out via org.json quoting). The guest page never sees MUT or any app token.

    private fun guestAuthorized(query: Map<String, String>): Boolean {
        val expected = guestPrefs.token()
        if (expected.isBlank()) return false
        if (guestPrefs.level() == com.applemusicktv.data.GuestLevel.OFF) return false
        return query["t"] == expected
    }

    private fun guestForbiddenLevel(out: BufferedOutputStream, needed: com.applemusicktv.data.GuestLevel) {
        send(out, 403, "application/json", "{\"error\":\"forbidden\",\"level\":\"${guestPrefs.level().name}\",\"needed\":\"${needed.name}\"}")
    }

    private fun guestApiJson(): String {
        val level = guestPrefs.level()
        val snap = guestStateProvider?.invoke()
        val queue = org.json.JSONArray()
        snap?.queue?.forEach { s ->
            queue.put(org.json.JSONObject()
                .put("id", s.id).put("title", s.title).put("artist", s.artistName)
                .put("artworkUrl", s.artworkUrl(200) ?: "")
                .put("durationMs", s.durationMs))
        }
        val mainQueue = org.json.JSONArray()
        snap?.mainQueue?.forEach { s ->
            mainQueue.put(org.json.JSONObject()
                .put("id", s.id).put("title", s.title).put("artist", s.artistName)
                .put("artworkUrl", s.artworkUrl(200) ?: "")
                .put("durationMs", s.durationMs))
        }
        val now = snap?.nowTitle?.let {
            org.json.JSONObject().put("title", it).put("artist", snap.nowArtist ?: "")
                .put("artworkUrl", snap.nowArtworkUrl ?: "")
                .put("playing", snap.isPlaying)
        } ?: org.json.JSONObject.NULL
        return org.json.JSONObject()
            .put("level", level.name)
            .put("canAdd", level.canAdd).put("canReorder", level.canReorder)
            .put("canTransport", level.canTransport)
            .put("now", now).put("queue", queue).put("mainQueue", mainQueue)
            .toString()
    }

    private suspend fun guestSearchJson(q: String): String {
        val term = q.trim().take(120)
        if (term.isEmpty()) return "[]"
        val songs = repo.search(term, 15).getOrNull()?.songs.orEmpty()
        val arr = org.json.JSONArray()
        songs.forEach { s ->
            arr.put(org.json.JSONObject()
                .put("id", s.id).put("title", s.title).put("artistName", s.artistName)
                .put("albumName", s.albumName).put("artworkUrl", s.artworkUrl(200) ?: "")
                // Raw {w}x{h} template too: the phone shows the 200px thumb, but the TV stores
                // THIS on add so the big Now Playing cover can resize to 1000px (a baked 200px URL
                // blown up to ~260dp was the pixelated guest-song cover).
                .put("artworkTemplate", s.artworkUrl ?: "")
                .put("durationMs", s.durationMs))
        }
        return arr.toString()
    }

    private fun handleGuestAdd(out: BufferedOutputStream, query: Map<String, String>, body: String) {
        if (!guestAuthorized(query)) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.ADD); return }
        if (!guestPrefs.level().canAdd) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.ADD); return }
        val j = runCatching { org.json.JSONObject(body) }.getOrNull()
            ?: run { send(out, 400, "application/json", "{\"error\":\"bad json\"}"); return }
        fun capped(key: String, max: Int) = j.optString(key, "").trim().take(max)
        val id = capped("id", 64)
        if (id.isBlank()) { send(out, 400, "application/json", "{\"error\":\"missing id\"}"); return }
        val song = com.applemusicktv.data.model.Song(
            id = id,
            title = capped("title", 200).ifBlank { id },
            artistName = capped("artistName", 200),
            albumName = capped("albumName", 200),
            durationMs = j.optLong("durationMs", 0L).coerceIn(0L, 86_400_000L),
            artworkUrl = capped("artworkUrl", 2000).ifBlank { null },
            artworkBgColor = null,
            previewUrl = null,
        )
        val handler = if (j.optString("action") == "next") guestPlayNext else guestAddToQueue
        if (handler == null) { send(out, 503, "application/json", "{\"error\":\"player not ready\"}"); return }
        handler(song)
        addLog("GUEST", "add${if (j.optString("action") == "next") "-next" else ""} \"${song.title}\" — ${song.artistName}")
        send(out, 200, "application/json", "{\"ok\":true}")
    }

    private fun handleGuestMove(out: BufferedOutputStream, query: Map<String, String>, body: String) {
        if (!guestAuthorized(query)) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.REORDER); return }
        if (!guestPrefs.level().canReorder) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.REORDER); return }
        val j = runCatching { org.json.JSONObject(body) }.getOrNull()
            ?: run { send(out, 400, "application/json", "{\"error\":\"bad json\"}"); return }
        val move = guestMoveUserQueue
        if (move == null) { send(out, 503, "application/json", "{\"error\":\"player not ready\"}"); return }
        move(j.optInt("from", -1), j.optInt("to", -1))
        send(out, 200, "application/json", "{\"ok\":true}")
    }

    /** Tap-to-play a queued song (Transport level): source=user plays that guest-queue
     *  item now; source=main jumps the TV queue to that upcoming song, skipping ahead. */
    private fun handleGuestPlay(out: BufferedOutputStream, query: Map<String, String>, body: String) {
        if (!guestAuthorized(query)) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.TRANSPORT); return }
        if (!guestPrefs.level().canTransport) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.TRANSPORT); return }
        val j = runCatching { org.json.JSONObject(body) }.getOrNull()
            ?: run { send(out, 400, "application/json", "{\"error\":\"bad json\"}"); return }
        val idx = j.optInt("index", -1)
        if (idx < 0) { send(out, 400, "application/json", "{\"error\":\"bad index\"}"); return }
        val handler = if (j.optString("source") == "main") guestJumpMainQueue else guestPlayUserQueue
        if (handler == null) { send(out, 503, "application/json", "{\"error\":\"player not ready\"}"); return }
        handler(idx)
        addLog("GUEST", "play ${j.optString("source")} idx=$idx")
        send(out, 200, "application/json", "{\"ok\":true}")
    }

    private fun handleGuestTransport(out: BufferedOutputStream, query: Map<String, String>, body: String) {
        if (!guestAuthorized(query)) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.TRANSPORT); return }
        if (!guestPrefs.level().canTransport) { guestForbiddenLevel(out, com.applemusicktv.data.GuestLevel.TRANSPORT); return }
        val j = runCatching { org.json.JSONObject(body) }.getOrNull()
            ?: run { send(out, 400, "application/json", "{\"error\":\"bad json\"}"); return }
        if (j.optString("action") != "playpause") { send(out, 400, "application/json", "{\"error\":\"unknown action\"}"); return }
        val transport = guestTogglePlayPause
        if (transport == null) { send(out, 503, "application/json", "{\"error\":\"player not ready\"}"); return }
        transport()
        addLog("GUEST", "transport playpause")
        send(out, 200, "application/json", "{\"ok\":true}")
    }

    /** Phone guest page: search → Add / Play Next; live queue with ↑/↓ and (level permitting)
     *  play/pause. Polls /guest-api every 2s so TV-side changes show without a refresh. A 403
     *  (token rotated on the TV / level set to Off) surfaces an "expired" banner and stops the
     *  poll instead of silently blanking the queue — that silent-blank was the "stuck" freeze. */
    private fun guestHtml(token: String): String {
        val pt = com.applemusicktv.util.AppLocale.isPortuguese()
        val langAttr = if (pt) "pt-BR" else "en"
        val tTitle = if (pt) "Fila de Convidados" else "Guest Queue"
        val tTitleLeft = if (pt) "Fila de " else "Guest "
        val tTitleRight = if (pt) "Convidados" else "Queue"
        val tConnecting = if (pt) "Conectando…" else "Connecting…"
        val tSearchPh = if (pt) "Buscar músicas para adicionar…" else "Search songs to add…"
        val tGuestQ = if (pt) "Fila de Convidados" else "Guest Queue"
        val tUpNext = if (pt) "A seguir" else "Up Next"
        val tExpired = if (pt) "Este link expirou — a TV renovou o código ou desativou a fila de convidados. Escaneie o novo QR na TV." else "This link expired — the TV rotated the code or turned guest queue off. Scan the new QR on the TV."
        val tCantReach = if (pt) "Não foi possível alcançar a TV — mesmo Wi-Fi? Tentando novamente…" else "Can’t reach the TV — same Wi-Fi? Retrying…"
        val tNowPlaying = if (pt) "Reproduzindo" else "Now Playing"
        val tPaused = if (pt) "Pausado" else "Paused"
        val tNothing = if (pt) "Nada tocando agora" else "Nothing playing right now"
        val tTapPlay = if (pt) "Toque para tocar agora" else "Tap to play now"
        val tEmptyQ = if (pt) "A fila está vazia — busque acima para adicionar uma música." else "Queue is empty — search above to add a song."
        val tTapJump = if (pt) "Toque para pular para esta música" else "Tap to jump to this song"
        val tEmptyMq = if (pt) "Nada na fila da TV." else "Nothing queued on the TV."
        val tSearching = if (pt) "Buscando…" else "Searching…"
        val tSearchFail = if (pt) "Falha na busca — tente novamente." else "Search failed — try again."
        val tNextBtn = if (pt) "A seguir" else "Next"
        val tAddBtn = if (pt) "+ Fila" else "+ Queue"
        val tNoRes = if (pt) "Nenhum resultado." else "No results."
        return """<!DOCTYPE html><html lang=$langAttr><head><meta charset=UTF-8>
<meta name=viewport content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>$tTitle</title>
<style>
:root{--bg:#000;--card:#161618;--card2:#1f1f22;--line:#262628;--red:#0091ff;--txt:#f2f2f5;--dim:#8e8e93}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent;touch-action:manipulation}
html{-webkit-text-size-adjust:100%}
body{background:var(--bg);color:var(--txt);font-family:-apple-system,system-ui,sans-serif;margin:0 auto;max-width:640px;padding:0 max(16px,env(safe-area-inset-left)) calc(48px + env(safe-area-inset-bottom)) max(16px,env(safe-area-inset-right));overscroll-behavior-y:contain}
header{position:sticky;top:0;background:linear-gradient(#000 78%,transparent);padding:calc(16px + env(safe-area-inset-top)) 0 12px;z-index:5}
.title{font-size:24px;font-weight:800;letter-spacing:-.3px}
.title span{color:var(--red)}
#banner{display:none;margin:8px 0;padding:11px 13px;border-radius:12px;font-size:13px;font-weight:600;line-height:1.4}
#banner.warn{display:block;background:#3a1113;color:#ff6b73;border:1px solid #5a1a1f}
#banner.off{display:block;background:#1c1c1e;color:var(--dim)}
.now{display:flex;align-items:center;gap:12px;background:var(--card);border-radius:16px;padding:12px;margin-bottom:14px}
.now img{width:56px;height:56px;border-radius:9px;background:#2a2a2e;object-fit:cover;flex-shrink:0}
.now .cap{font-size:11px;font-weight:700;letter-spacing:.8px;text-transform:uppercase;color:var(--red)}
.now .nt{font-size:16px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.now .na{font-size:13px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.now button{margin-left:auto;flex-shrink:0;width:52px;height:52px;border-radius:50%;border:0;background:var(--red);color:#fff;font-size:22px;cursor:pointer}
.search{display:flex;gap:8px;margin-bottom:6px}
input[type=text]{flex:1;min-width:0;padding:14px;border-radius:13px;border:1px solid #333;background:var(--card2);color:#fff;font-size:16px;outline:none}
input[type=text]:focus{border-color:var(--red)}
h2{font-size:12px;font-weight:700;letter-spacing:.8px;text-transform:uppercase;color:var(--dim);margin:22px 2px 8px}
.row{display:flex;align-items:center;gap:12px;padding:12px 8px;border-radius:12px;min-height:60px}
.row:active{background:var(--card)}
.row img{width:50px;height:50px;border-radius:8px;background:#2a2a2e;object-fit:cover;flex-shrink:0}
.grow{flex:1;min-width:0}
.t{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.s{font-size:12px;color:var(--dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.acts{display:flex;gap:6px;flex-shrink:0}
button.pill{padding:11px 15px;border-radius:999px;border:0;background:var(--red);color:#fff;font-size:14px;font-weight:700;cursor:pointer;min-height:44px}
button.pill.ghost{background:var(--card2);color:#fff}
button.mv{width:44px;height:44px;border-radius:50%;border:0;background:var(--card2);color:#fff;font-size:18px;cursor:pointer}
button:disabled{opacity:.35}
.empty{color:var(--dim);font-size:14px;padding:14px 6px}
.qnum{width:22px;text-align:center;color:var(--dim);font-size:13px;font-weight:700;flex-shrink:0}
.spin{animation:p 1s infinite}@keyframes p{50%{opacity:.4}}
</style></head><body>
<header>
<div class=title>$tTitleLeft<span>$tTitleRight</span></div>
<div id=banner></div>
</header>
<div class=now id=now><div class=grow><div class=na id=nowTxt>$tConnecting</div></div></div>
<div class=search><input type=text id=q placeholder="$tSearchPh" autocomplete=off></div>
<div id=results></div>
<h2>$tGuestQ</h2>
<div id=queue></div>
<h2>$tUpNext</h2>
<div id=mainq></div>
<script>
const T = ${org.json.JSONObject.quote(token)};
let LV = {canAdd:false,canReorder:false,canTransport:false};
let dead = false;          // stop polling once the link is expired/off
let lastQ = '';            // skip DOM rebuild when the queue hasn't changed
let lastMQ = '';           // same, for the TV's own queue
const $ = id => document.getElementById(id);
function esc(s){ return String(s||'').replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c])); }
function banner(cls, msg){ const b=$('banner'); b.className=cls||''; b.textContent=msg||''; }
// Every call carries the token. Returns {ok, status, data}. A 403 kills the session
// (token rotated on the TV or guest queue turned Off) — surfaced, never silent.
async function call(path, opts){
  try {
    const sep = path.includes('?') ? '&' : '?';
    const r = await fetch(path + sep + 't=' + encodeURIComponent(T), opts);
    const data = await r.json().catch(()=>null);
    if (r.status === 403){ expire(); return {ok:false, status:403, data}; }
    return {ok:r.ok, status:r.status, data};
  } catch(e){ return {ok:false, status:0, data:null}; }
}
function expire(){
  if (dead) return; dead = true;
  banner('warn',${org.json.JSONObject.quote(tExpired)});
}
async function refresh(){
  if (dead) return;
  const {ok, status, data} = await call('/guest-api');
  if (!ok){
    if (status === 0) banner('off',${org.json.JSONObject.quote(tCantReach)});
    return;   // keep the last-known queue on screen; don't blank it
  }
  banner('', ''); LV = data;
  // Now playing
  const now = data.now;
  $('now').innerHTML = (now && now.title)
    ? (now.artworkUrl ? '<img src="'+esc(now.artworkUrl)+'">' : '<img>')
      + '<div class=grow><div class=cap>'+(now.playing?${org.json.JSONObject.quote(tNowPlaying)}:${org.json.JSONObject.quote(tPaused)})+'</div>'
      + '<div class=nt>'+esc(now.title)+'</div><div class=na>'+esc(now.artist)+'</div></div>'
      + (data.canTransport ? '<button id=tp>'+(now.playing?'⏸':'▶')+'</button>' : '')
    : '<div class=grow><div class=na>$tNothing</div></div>';
  const tp = $('tp'); if (tp) tp.onclick = async () => { tp.disabled=true; await call('/guest-transport',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action:'playpause'})}); refresh(); };
  // Queue — rebuild only when it changed (keeps taps from fighting the 2s poll)
  const q = data.queue || [];
  const sig = JSON.stringify(q.map(s=>s.id)) + data.canReorder + data.canTransport;
  if (sig !== lastQ){
    lastQ = sig;
    const box = $('queue'); box.innerHTML = '';
    q.forEach((s,i) => {
      const row = document.createElement('div'); row.className='row';
      row.innerHTML = '<div class=qnum><span style="color:#0091ff">\u25c6</span> '+(i+1)+'</div>'
        + (s.artworkUrl ? '<img src="'+esc(s.artworkUrl)+'">' : '<img>')
        + '<div class=grow><div class=t>'+esc(s.title)+'</div><div class=s>'+esc(s.artist)+'</div></div>'
        + (data.canReorder ? '<div class=acts><button class=mv data-m="-1" '+(i===0?'disabled':'')+'>↑</button><button class=mv data-m="1" '+(i===q.length-1?'disabled':'')+'>↓</button></div>' : '');
      if (data.canTransport){ row.style.cursor='pointer'; row.title=${org.json.JSONObject.quote(tTapPlay)};
        row.onclick = async () => { row.style.opacity=.5; await call('/guest-play',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({source:'user',index:i})}); refresh(); }; }
      row.querySelectorAll('button').forEach(b => b.onclick = async (e) => { e.stopPropagation();
        const to = i + parseInt(b.dataset.m); if (to<0 || to>=q.length) return;
        row.querySelectorAll('button').forEach(x=>x.disabled=true);
        await call('/guest-move',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({from:i,to:to})});
        refresh();
      });
      box.appendChild(row);
    });
    if (!q.length) box.innerHTML = '<div class=empty>$tEmptyQ</div>';
  }
  // The TV's own upcoming queue (read-only) — rebuild only when it changed.
  const mq = data.mainQueue || [];
  const msig = JSON.stringify(mq.map(s=>s.id)) + data.canTransport;
  if (msig !== lastMQ){
    lastMQ = msig;
    const mbox = $('mainq'); mbox.innerHTML = '';
    mq.forEach((s,i) => {
      const row = document.createElement('div'); row.className='row';
      row.innerHTML = '<div class=qnum>'+(i+1)+'</div>'
        + (s.artworkUrl ? '<img src="'+esc(s.artworkUrl)+'">' : '<img>')
        + '<div class=grow><div class=t>'+esc(s.title)+'</div><div class=s>'+esc(s.artist)+'</div></div>';
      if (data.canTransport){ row.style.cursor='pointer'; row.title=${org.json.JSONObject.quote(tTapJump)};
        row.onclick = async () => { row.style.opacity=.5; await call('/guest-play',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({source:'main',index:i})}); refresh(); }; }
      mbox.appendChild(row);
    });
    if (!mq.length) mbox.innerHTML = '<div class=empty>$tEmptyMq</div>';
  }
}
async function search(){
  const term = $('q').value.trim(); if (!term) return;
  $('results').innerHTML = '<div class="empty spin">$tSearching</div>';
  const {ok, data} = await call('/guest-search?q=' + encodeURIComponent(term));
  const box = $('results'); box.innerHTML = '';
  const songs = Array.isArray(data) ? data : [];
  if (!ok){ box.innerHTML = '<div class=empty>$tSearchFail</div>'; return; }
  songs.forEach(s => {
    const row = document.createElement('div'); row.className='row';
    row.innerHTML = (s.artworkUrl ? '<img src="'+esc(s.artworkUrl)+'">' : '<img>')
      + '<div class=grow><div class=t>'+esc(s.title)+'</div><div class=s>'+esc(s.artistName)+'</div></div>'
      + '<div class=acts><button class="pill ghost">$tNextBtn</button><button class=pill>$tAddBtn</button></div>';
    const [bNext, bAdd] = row.querySelectorAll('button');
    const send = async (action, btn) => {
      btn.disabled = true; const orig = btn.textContent; btn.textContent = '✓';
      const {ok} = await call('/guest-add',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:s.id,title:s.title,artistName:s.artistName,albumName:s.albumName,artworkUrl:(s.artworkTemplate||s.artworkUrl),durationMs:s.durationMs,action:action})});
      if (!ok){ btn.textContent = '✕'; }
      setTimeout(()=>{ btn.textContent = orig; btn.disabled = false; }, 1100);
      refresh();
    };
    bAdd.onclick = () => send('queue', bAdd);
    bNext.onclick = () => send('next', bNext);
    box.appendChild(row);
  });
  if (!box.children.length) box.innerHTML = '<div class=empty>$tNoRes</div>';
}
$('q').addEventListener('keydown', e => { if (e.key === 'Enter'){ e.target.blur(); search(); } });
refresh();
setInterval(refresh, 2000);
</script></body></html>"""
    }

    private fun handleRelay(out: BufferedOutputStream, body: String) {
        val (target, text, enter) = try {
            val j = org.json.JSONObject(body)
            Triple(
                j.optString("target", "email"),
                j.optString("text", ""),
                j.optBoolean("enter", false),
            )
        } catch (_: Exception) {
            Triple(parseField(body, "target"), parseField(body, "text"), parseField(body, "enter") == "true")
        }
        val kind = if (target in setOf("email", "password", "code")) target else "email"
        val handler = signInRelay
        val ok = handler != null && runCatching { handler(kind, text, enter) }.getOrDefault(false)
        if (!ok) {
            val errMsg = if (com.applemusicktv.util.AppLocale.isPortuguese()) "Nenhum login da Apple está aberto na TV. Abra Configurações → Desenvolvedor → Entrar na TV e tente novamente." else "No Apple sign-in is open on the TV. On the TV open Settings → Developer → Sign In, then try again."
            send(out, 409, "application/json", org.json.JSONObject().put("ok", false).put("error", errMsg).toString(), "Cache-Control: no-store\r\n")
            return
        }
        addLog("OK", "Phone relay → TV sign-in: $kind filled (${text.length} chars${if (enter) ", + Enter" else ""})")
        send(out, 200, "application/json", "{\"ok\":true}", "Cache-Control: no-store\r\n")
    }

    /** Phone page served at /signin: type here, it fills the field on the TV's Apple login. */
    private fun signInHtml(): String {
        val pt = com.applemusicktv.util.AppLocale.isPortuguese()
        val langAttr = if (pt) "pt-BR" else "en"
        val sTitle = if (pt) "Apple Music TV — teclado de login no celular" else "Apple Music TV — phone sign-in relay"
        val sH1 = if (pt) "Entrar — digite no celular" else "Sign in — type on your phone"
        val sCheck = if (pt) "Verificando se há um login aberto na TV…" else "Checking whether a sign-in is open on the TV…"
        val sAskTv = if (pt) "Abrir tela de login na TV" else "Ask the TV to open sign-in"
        val sIntro = if (pt) "Use o botão acima (ou abra <b>Entrar</b> na TV em Configurações → Desenvolvedor) para abrir o login da Apple na TV. Depois digite abaixo: o texto aparece no campo correspondente na TV. <b>Preencher + Enter</b> confirma apenas <i>aquela etapa</i>. Após enviar senha ou código, o campo é limpo aqui." else "Use the button above (or open <b>Sign In</b> on the TV — Settings → Developer → Sign In, or the setup screen) so Apple’s login is on the TV screen. Then type below: the text appears in the matching field on the TV screen. <b>Fill + Enter</b> presses Return in that field for <i>that step only</i>. After sending a password or code it is cleared from this page."
        val sLblEmail = if (pt) "E-mail / Conta Apple" else "Email / Apple ID"
        val sFillEmail = if (pt) "Preencher e-mail na TV" else "Fill email on TV"
        val sFillEmailGo = if (pt) "Preencher + Enter (continuar)" else "Fill + Enter (continue)"
        val sLblPass = if (pt) "Senha" else "Password"
        val sFillPass = if (pt) "Preencher senha na TV" else "Fill password on TV"
        val sFillPassGo = if (pt) "Preencher + Enter (entrar)" else "Fill + Enter (sign in)"
        val sLblCode = if (pt) "Código de verificação (2FA, se a TV pedir)" else "Verification code (2FA, if the TV asks)"
        val sFillCode = if (pt) "Preencher código na TV" else "Fill code on TV"
        val sFillCodeGo = if (pt) "Preencher + Enter" else "Fill + Enter"
        val sNote = if (pt) "Enviado apenas para sua TV nesta rede Wi-Fi, direto para o login aberto nela. Nunca é salvo em logs." else "Sent only to your TV on this Wi-Fi, into the sign-in already open there. It is never logged."
        val sOpenYes = if (pt) "● Login aberto na TV — digite aqui para preencher." else "● A sign-in is open on the TV — typing here will fill it."
        val sOpenNo = if (pt) "○ Nenhum login aberto na TV — abra o login na TV primeiro." else "○ No sign-in open on the TV yet — open Sign In on the TV first."
        val sErrReach = if (pt) "Não foi possível conectar ao servidor da TV." else "Could not reach the TV server."
        val sEmpty = if (pt) "O campo está vazio — digite algo primeiro." else "That field is empty — type something first."
        val sSending = if (pt) "Enviando…" else "Sending…"
        val sSentOk = if (pt) "Enviado!" else "Sent!"
        val sNetErr = if (pt) "Não foi possível alcançar a TV. Verifique o Wi-Fi." else "Could not reach the TV. Is its web server on and are you on the same Wi-Fi?"
        return """<!DOCTYPE html><html lang=$langAttr><head><meta charset=UTF-8>
<meta name=viewport content="width=device-width,initial-scale=1"><title>$sTitle</title>
<style>
*{box-sizing:border-box}body{font-family:-apple-system,sans-serif;background:#0a0a0a;color:#e5e5e7;padding:20px;max-width:560px;margin:auto}
h1{font-size:19px;margin-bottom:4px}p{font-size:12px;color:#888;line-height:1.5;margin-bottom:10px}
label{display:block;font-size:11px;font-weight:600;color:#777;text-transform:uppercase;letter-spacing:.6px;margin:16px 0 6px}
input{width:100%;background:#1c1c1e;border:1.5px solid #2c2c2e;border-radius:8px;color:#fff;font-size:17px;padding:14px;outline:none}
input:focus{border-color:#0091ff}
.row{display:flex;gap:8px;margin-top:8px}
button{flex:1;padding:13px;border-radius:8px;font-size:14px;font-weight:600;border:none;cursor:pointer;background:#2c2c2e;color:#fff}
button:active{opacity:.7}button.go{background:#0091ff}
#st{margin-top:16px;font-size:13px;line-height:1.5;min-height:20px;color:#34c759}
#st.err{color:#ff453a}#open{color:#ffd60a;font-size:12px;margin-bottom:4px}
.note{font-size:11px;color:#555;margin-top:14px}
</style></head><body>
<h1>$sH1</h1>
<div id=open>$sCheck</div>
<form method=POST action=/request-signin style="margin:8px 0 4px"><button type=submit style="width:100%;padding:13px;border-radius:8px;font-size:14px;font-weight:600;border:none;cursor:pointer;background:#0091ff;color:#fff">$sAskTv</button></form>
<p>$sIntro</p>
<label>$sLblEmail</label>
<input id=email type=email autocomplete=username autocapitalize=off autocorrect=off spellcheck=false>
<div class=row><button onclick="send('email',false)">$sFillEmail</button><button class=go onclick="send('email',true)">$sFillEmailGo</button></div>
<label>$sLblPass</label>
<input id=password type=password autocomplete=current-password>
<div class=row><button onclick="send('password',false)">$sFillPass</button><button class=go onclick="send('password',true)">$sFillPassGo</button></div>
<label>$sLblCode</label>
<input id=code type=text inputmode=numeric autocomplete=one-time-code autocapitalize=off autocorrect=off spellcheck=false>
<div class=row><button onclick="send('code',false)">$sFillCode</button><button class=go onclick="send('code',true)">$sFillCodeGo</button></div>
<div id=st></div>
<div class=note>$sNote</div>
<script>
function setStatus(msg, err){ var el=document.getElementById('st'); el.textContent=msg||''; el.className=err?'err':''; }
async function pollOpen(){
  try {
    var r = await fetch('/relay-status', {cache:'no-store'});
    var s = await r.json();
    document.getElementById('open').textContent = s.active
      ? ${org.json.JSONObject.quote(sOpenYes)}
      : ${org.json.JSONObject.quote(sOpenNo)};
  } catch(e) { document.getElementById('open').textContent = ${org.json.JSONObject.quote(sErrReach)}; }
}
setInterval(pollOpen, 3000); pollOpen();
async function send(target, enter){
  var el = document.getElementById(target);
  var text = el.value;
  if (!text) { setStatus(${org.json.JSONObject.quote(sEmpty)}, true); return; }
  setStatus(${org.json.JSONObject.quote(sSending)});
  try {
    var r = await fetch('/relay-input', {method:'POST', headers:{'Content-Type':'application/json'},
      body: JSON.stringify({target:target, text:text, enter:enter})});
    var s = await r.json().catch(function(){ return {}; });
    if (!r.ok || !s.ok) { setStatus(s.error || ('HTTP ' + r.status), true); return; }
    if (target !== 'email') el.value = '';
    setStatus(${org.json.JSONObject.quote(sSentOk)});
  } catch(e) { setStatus(${org.json.JSONObject.quote(sNetErr)}, true); }
}
</script>
</body></html>"""
    }

    private fun parseField(body: String, field: String) =
        body.split("&").find { it.startsWith("$field=") }?.removePrefix("$field=")
            ?.replace("+", " ")?.let { URLDecoder.decode(it, "UTF-8") } ?: ""

    /** A single self-contained text dump for bug reports: environment + crash + logs. */
    private fun bugReport(): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val crash = com.applemusicktv.util.CrashReporter.lastCrash(context)
        return buildString {
            appendLine("===== Apple Music TV — bug report =====")
            appendLine("Generated: $ts")
            appendLine("App: v${com.applemusicktv.BuildConfig.VERSION_NAME} (${com.applemusicktv.BuildConfig.VERSION_CODE})")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Standalone: ${standalonePrefs.isEnabled()} · Token set: ${prefs.hasMUT()}")
            appendLine()
            appendLine("===== LAST CRASH =====")
            appendLine(crash ?: "(none recorded)")
            appendLine()
            appendLine("===== NETWORK REQUESTS =====")
            NetworkLog.getAll().forEach { appendLine(it) }
            appendLine()
            appendLine("===== APP LOG =====")
            getLogs().forEach { appendLine(it) }
        }
    }

    private fun status(): String {
        val snap = runCatching { guestStateProvider?.invoke() }.getOrNull()
        val npTitle = org.json.JSONObject.quote(snap?.nowTitle ?: "")
        val npArtist = org.json.JSONObject.quote(snap?.nowArtist ?: "")
        return """{"hasMUT":${prefs.hasMUT()},"mutLen":${prefs.getMUT().length},"url":"${serverUrl()}","signInOpen":${signInRelay != null},"hasCrash":${com.applemusicktv.util.CrashReporter.lastCrash(context) != null},"npTitle":$npTitle,"npArtist":$npArtist,"npPlaying":${snap?.isPlaying == true}}"""
    }
    // Proper JSON escaping. The old naive concat only swapped " → ', so any log line with a
    // backslash, newline, tab or control char (a path, the "\u0000advancing" guard sentinel, etc.)
    // produced MALFORMED JSON → the :8080 page's JSON.parse threw and the whole app-log view went
    // blank/stale. org.json.JSONArray escapes everything correctly.
    private fun logsJson() = org.json.JSONArray(getLogs()).toString()
    private fun netLogsJson() = org.json.JSONArray(NetworkLog.getAll()).toString()

    private fun applyGuestLevel(v: String?) {
        val lvl = com.applemusicktv.data.GuestLevel.entries.firstOrNull { it.name.equals(v?.trim(), true) }
            ?: com.applemusicktv.data.GuestLevel.OFF
        guestPrefs.setLevel(lvl)
        if (lvl != com.applemusicktv.data.GuestLevel.OFF) { guestPrefs.setEnabled(true); guestPrefs.ensureToken() }
        addLog("OK", "Guest level → ${lvl.label}")
    }

    /** Render a QR matrix as an inline SVG (server-side) with a 4-module quiet zone. */
    private fun qrSvg(text: String, px: Int = 220): String {
        val m = com.applemusicktv.util.QrCode.encode(text) ?: return ""
        val n = m.size; val margin = 4; val dim = n + margin * 2
        val sb = StringBuilder()
        sb.append("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 $dim $dim' width='$px' height='$px' shape-rendering='crispEdges' style='border-radius:8px'>")
        sb.append("<rect width='$dim' height='$dim' fill='#fff'/>")
        for (y in 0 until n) for (x in 0 until n) if (m[y][x]) sb.append("<rect x='${x + margin}' y='${y + margin}' width='1' height='1' fill='#000'/>")
        sb.append("</svg>")
        return sb.toString()
    }

    private fun html(): String {
        val has = prefs.hasMUT()
        val preview = if (has) prefs.getMUT().take(32) + "…" else ""
        val currentOffset = lyricsOffsetPrefs.getOffset()
        val currentBeatLatency = beatAnalyzer.latencyMs
        val standaloneOn = standalonePrefs.isEnabled()
        val serverIp = serverPrefs.getPcServerIp()
        val pp = context.getSharedPreferences("player_state", Context.MODE_PRIVATE)
        val volLevelOn = pp.getBoolean("volume_leveling", false)
        val bgPlayOn = pp.getBoolean("background_play", true)
        val currentCrossfade = crossfadePrefs.getDuration()
        val crossfadeSec = "%.1f".format(currentCrossfade / 1000f)
        val gLevel = guestPrefs.level()
        val gToken = if (gLevel != com.applemusicktv.data.GuestLevel.OFF) guestPrefs.ensureToken() else guestPrefs.token()
        val guestUrl = "${serverUrl()}/guest?t=$gToken"
        val guestQr = if (gLevel != com.applemusicktv.data.GuestLevel.OFF && gToken.isNotBlank()) qrSvg(guestUrl) else ""
        val guestLevelButtons = com.applemusicktv.data.GuestLevel.entries.joinToString("") { lvl ->
            val sel = lvl == gLevel
            "<button name=level value=${lvl.name} class='btn ${if (sel) "btn-p" else "btn-s"}' type=submit style='text-align:left;margin-top:0'>${lvl.localizedLabel()}<div style='font-size:10px;font-weight:400;color:${if (sel) "#d6ecff" else "#555"}'>${lvl.localizedHint()}</div></button>"
        }
        val pt = com.applemusicktv.util.AppLocale.isPortuguese()
        val langAttr = if (pt) "pt-BR" else "en"
        val hNoLogs = if (pt) "Sem logs." else "No logs."
        val hNoReqs = if (pt) "Nenhuma requisição." else "No requests."
        val logRows = getLogs().reversed().take(80).joinToString("") { log ->
            val cls = when { log.contains("[OK]") -> "g"; log.contains("[ERROR]") -> "r"; log.contains("[WARN]") -> "y"; else -> "d" }
            "<div class=$cls>${log.replace("<","&lt;")}</div>"
        }.ifEmpty { "<div class=d>$hNoLogs</div>" }
        val netRows = NetworkLog.getAll().reversed().take(100).joinToString("") { log ->
            val cls = when { log.contains("✓") -> "g"; log.contains("✗") -> "r"; else -> "d" }
            "<div class=$cls>${log.replace("<","&lt;")}</div>"
        }.ifEmpty { "<div class=d>$hNoReqs</div>" }
        val hStatus = "Status"
        val hMutActive = if (pt) "Music-User-Token ativo" else "Music-User-Token active"
        val hNoToken = if (pt) "Sem token" else "No token"
        val hNotSet = if (pt) "Não definido — cole abaixo" else "Not set — paste below"
        val hConnect = if (pt) "Conectar Apple Music — escolha uma opção" else "Connect Apple Music — pick one"
        val hOpt1 = if (pt) "<b style=\"color:#fff\">Opção 1 — Cole seu Music-User-Token.</b> Obtenha pelo app AM MUT Extractor ou por <code>music.apple.com</code> no navegador do PC (veja abaixo) e cole aqui:" else "<b style=\"color:#fff\">Option 1 — Paste your Music-User-Token.</b> Get it from the AM MUT Extractor app, or from <code>music.apple.com</code> in a desktop browser (see below), then paste it here:"
        val hPastePh = if (pt) "eyJra… cole seu Music-User-Token aqui" else "eyJra… paste your Music-User-Token here"
        val hSaveTok = if (pt) "Salvar token" else "Save Token"
        val hClearTok = if (pt) "Limpar token" else "Clear Token"
        val hOpt2 = if (pt) "<b style=\"color:#fff\">Opção 2 — Digite sua Conta Apple neste celular.</b> Toque no botão abaixo e o login oficial da Apple abre <b>na TV</b>. Depois digite seu e-mail, senha e código na próxima página aqui — o texto preenche na TV automaticamente." else "<b style=\"color:#fff\">Option 2 — Type your Apple ID on this phone.</b> Press the button and Apple’s real sign-in opens <b>on the TV</b>. Then type your email / password / code on the next page here — it fills the TV screen, and the TV grabs the token itself."
        val hOpenSignIn = if (pt) "Abrir login na TV e digitar aqui" else "Open sign-in on the TV, then type here"
        val hNoPhone = if (pt) "Sem celular por perto? Na TV: Configurações → Desenvolvedor → Entrar." else "No phone handy? On the TV: Settings → Developer → Sign In."
        val hLyrOff = if (pt) "Ajuste de sincronia das letras" else "Lyrics Offset"
        val hCurOff = if (pt) "Ajuste atual" else "Current offset"
        val hSetOff = if (pt) "Salvar ajuste (ms)" else "Set Offset (ms)"
        val hOffTip = if (pt) "Positivo = letra aparece antes. Negativo = depois. Tente +200 se a letra parecer atrasada." else "Positive = lyrics show earlier. Negative = later. Try +200 if lyrics feel late."
        val hBeatLat = if (pt) "Latência da batida" else "Beat Latency"
        val hCurLat = if (pt) "Latência atual" else "Current latency"
        val hApplyReset = if (pt) "Aplicar e redefinir" else "Apply &amp; Reset"
        val hLatTip = if (pt) "0 = alto-falantes da TV. ~200 = Bluetooth comum." else "0 = TV speakers. ~200 = typical Bluetooth. Resets beat buffer on apply."
        val hPcSrv = if (pt) "Computador (servidor proxy)" else "Computer (proxy server)"
        val hCur = if (pt) "Atual" else "Current"
        val hNotSetShort = if (pt) "não definido" else "not set"
        val hSetIp = if (pt) "Definir IP do computador" else "Set Computer IP"
        val hIpTip = if (pt) "Porta 3000 é usada por padrão. Deixe em branco para usar o padrão interno." else "Port 3000 is assumed. Leave blank to use the built-in default."
        val hGuestTitle = if (pt) "Fila de Convidados" else "Guest Queue"
        val hGuestDesc = if (pt) "Permita que convidados adicionem músicas pelo celular. Escolha o nível de permissão:" else "Let guests add songs from their phone. Tap a level to set what they can do:"
        val hScanJoin = if (pt) "Escaneie para entrar" else "Scan to join"
        val hPickLevel = if (pt) "Escolha um nível acima para exibir o QR code." else "Pick a level above to show the join QR code."
        val hVolTitle = if (pt) "Nivelamento de volume" else "Volume Leveling"
        val hVolOn = if (pt) "ATIVADO — equilibrando o volume entre faixas" else "ON — evening out loudness"
        val hVolOff = if (pt) "DESATIVADO — cada faixa no seu volume original" else "OFF — each track at its own level"
        val hTurnOff = if (pt) "Desativar" else "Turn OFF"
        val hTurnOn = if (pt) "Ativar" else "Turn ON"
        val hVolTip = if (pt) "Ajuste automático suave para equilibrar faixas baixas e altas. Tem efeito imediato." else "Slow automatic gain so quiet masters come up and loud ones come down. Takes effect immediately."
        val hBgTitle = if (pt) "Reprodução em segundo plano" else "Background Play"
        val hBgOn = if (pt) "ATIVADO — continua tocando ao sair do app" else "ON — keeps playing in background"
        val hBgOff = if (pt) "DESATIVADO — pausa ao sair do app" else "OFF — pauses when you leave"
        val hNextLaunch = if (pt) "Aplica na próxima abertura do app." else "Applies on the next app launch."
        val hCfTitle = "Crossfade"
        val hCfLen = if (pt) "Duração atual" else "Current length"
        val hSetCf = if (pt) "Definir crossfade" else "Set Crossfade"
        val hCfTip = if (pt) "Aplica a partir da próxima música." else "Applies from the next song — a fade already running keeps its length."
        val hBugTitle = if (pt) "Relatório de erro" else "Bug Report"
        val hLastCrash = if (pt) "Último erro" else "Last crash"
        val hCrashYes = if (pt) "erro registrado" else "crash on file"
        val hCrashNo = if (pt) "nenhum" else "none"
        val hDlReport = if (pt) "Baixar relatório de erro" else "Download Bug Report"
        val hClearCrash = if (pt) "Limpar registro de erro" else "Clear crash log"
        val hBugTip = if (pt) "Gera um arquivo de texto com versão do app, dispositivo, último erro e logs recentes." else "Bundles app version, device, the last crash and recent app + network logs into one text file to share."
        val hHowToken = if (pt) "Como obter seu token" else "How to get your token"
        val hHowSteps = if (pt) "<li>Abra <strong style=color:#ccc>music.apple.com</strong> no Chrome e faça login</li><li>DevTools (F12) → aba Rede (Network)</li><li>Reproduza qualquer música</li><li>Encontre a requisição para <code>amp-api-edge.music.apple.com</code></li><li>Copie o valor do cabeçalho <code>Media-User-Token</code></li>" else "<li>Open <strong style=color:#ccc>music.apple.com</strong> in Chrome · sign in</li><li>DevTools (F12) → Network tab</li><li>Play any song</li><li>Find request to <code>amp-api-edge.music.apple.com</code></li><li>Copy the <code>Media-User-Token</code> request header value</li>"
        val hNetAct = if (pt) "Atividade de rede" else "Network Activity"
        val hAppLogs = if (pt) "Logs do app" else "App Logs"
        val hCopy = if (pt) "Copiar" else "Copy"
        val hCopied = if (pt) "Copiado!" else "Copied!"
        val hCopyFail = if (pt) "Erro ao copiar" else "Copy failed"
        return """<!DOCTYPE html><html lang=$langAttr><head><meta charset=UTF-8><meta name=viewport content="width=device-width,initial-scale=1">
<title>Apple Music TV</title><style>
*{box-sizing:border-box;margin:0;padding:0}body{font-family:-apple-system,sans-serif;background:#0a0a0a;color:#e5e5e7;padding:20px;max-width:620px;margin:auto}
h1{font-size:20px;font-weight:700;margin-bottom:2px}
.sub{font-size:11px;color:#444;margin-bottom:20px;font-family:monospace}
.card{background:#111;border-radius:12px;padding:16px;margin-bottom:12px}
h2{font-size:10px;font-weight:600;color:#555;text-transform:uppercase;letter-spacing:.8px;margin-bottom:12px}
.row{display:flex;align-items:center;gap:10px;margin-bottom:10px}
.dot{width:9px;height:9px;border-radius:50%;flex-shrink:0}
.dot-g{background:#34c759}.dot-r{background:#ff3b30}
.g{color:#34c759}.r{color:#ff3b30}.y{color:#ffd60a}.d{color:#555}
.label{font-size:13px;color:#ccc}
.sub2{font-size:10px;color:#555;font-family:monospace;word-break:break-all;margin-top:2px}
textarea{width:100%;background:#1c1c1e;border:1.5px solid #2c2c2e;border-radius:8px;color:#e5e5e7;font-family:monospace;font-size:11px;padding:10px;min-height:80px;outline:none;resize:vertical}
textarea:focus{border-color:#0091ff}
.btn{display:block;width:100%;padding:12px;border-radius:8px;font-size:14px;font-weight:600;border:none;cursor:pointer;margin-top:8px;text-align:center}
.btn-p{background:#0091ff;color:#fff}.btn-s{background:#1c1c1e;color:#888}
.btn:active{opacity:.7}
ol{font-size:12px;color:#666;line-height:2.4;padding-left:18px}code{color:#0091ff;font-family:monospace;font-size:11px}
.logs{background:#080808;border-radius:8px;padding:10px;max-height:240px;overflow-y:auto;font-family:monospace;font-size:10px;line-height:1.8}
.rbar{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px}
.rbtn{background:none;border:1px solid #222;color:#555;padding:4px 12px;border-radius:6px;font-size:11px;cursor:pointer}
.rbtn:active{color:#aaa}
</style>
<script>
function refresh(){
  fetch('/status').then(r=>r.json()).then(s=>{
    const el=document.getElementById('status');
    if(el)el.innerHTML=s.hasMUT?'<div class="row"><div class="dot dot-g"></div><div><div class=label>$hMutActive</div></div></div>':'<div class="row"><div class="dot dot-r"></div><div><div class=label>$hNoToken</div></div></div>';
    const np=document.getElementById('np');
    if(np){if(s.npTitle){np.style.display='flex';document.getElementById('npt').textContent=(s.npPlaying?'▶ ':'⏸ ')+s.npTitle;document.getElementById('npa').textContent=s.npArtist||'';}else{np.style.display='none';}}
  });
  fetch('/logs').then(r=>r.json()).then(logs=>{
    const el=document.getElementById('applogs');
    if(el)el.innerHTML=logs.reverse().slice(0,80).map(l=>{const c=l.includes('[OK]')?'g':l.includes('[ERROR]')?'r':l.includes('[WARN]')?'y':'d';return'<div class='+c+'>'+l.replace(/</g,'&lt;')+'</div>';}).join('')||'<div class=d>$hNoLogs</div>';
  });
  fetch('/netlogs').then(r=>r.json()).then(logs=>{
    const el=document.getElementById('netlogs');
    if(el)el.innerHTML=logs.reverse().slice(0,100).map(l=>{const c=l.includes('✓')?'g':l.includes('✗')?'r':'d';return'<div class='+c+'>'+l.replace(/</g,'&lt;')+'</div>';}).join('')||'<div class=d>$hNoReqs</div>';
  });
}
setInterval(refresh,3000);refresh();
function copyLogs(id){
  fetch(id==='applogs'?'/logs':'/netlogs').then(r=>r.json()).then(logs=>{
    const text=logs.reverse().join('\n');
    const b=document.getElementById('copy-'+id);
    const done=()=>{const orig=b.textContent;b.textContent='$hCopied';setTimeout(()=>b.textContent=orig,1500);};
    // navigator.clipboard only exists in a secure context (HTTPS/localhost). This
    // page is served over plain HTTP on a LAN IP, so it's usually undefined — fall
    // back to a hidden textarea + execCommand, which works in insecure contexts.
    if(navigator.clipboard&&window.isSecureContext){
      navigator.clipboard.writeText(text).then(done).catch(()=>legacyCopy(text,done,b));
    } else { legacyCopy(text,done,b); }
  });
}
function legacyCopy(text,done,b){
  try{
    const ta=document.createElement('textarea');
    ta.value=text;ta.style.position='fixed';ta.style.top='0';ta.style.left='0';ta.style.opacity='0';
    document.body.appendChild(ta);ta.focus();ta.select();
    const ok=document.execCommand('copy');
    document.body.removeChild(ta);
    if(ok)done();else{b.textContent='$hCopyFail';setTimeout(()=>b.textContent='$hCopy',1500);}
  }catch(e){b.textContent='$hCopyFail';setTimeout(()=>b.textContent='$hCopy',1500);}
}
</script>
</head><body>
<h1>Apple Music TV</h1>
<p class=sub>${serverUrl()}</p>

<div id=np class=card style="display:none;align-items:center;gap:12px">
<div class=dot style="background:#34c759"></div>
<div style="flex:1;min-width:0"><div id=npt class=label style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis"></div><div id=npa class=sub2 style="color:#888;font-family:-apple-system,sans-serif"></div></div>
</div>

<div class=card>
<h2>$hStatus</h2>
<div id=status>
<div class=row><div class="dot ${if(has)"dot-g" else "dot-r"}"></div><div><div class=label>Music-User-Token</div>${if(has)"<div class=sub2>$preview</div>" else "<div class=sub2 style=color:#555>$hNotSet</div>"}</div></div>
</div>
</div>

<div class=card>
<h2>$hConnect</h2>
<div style="font-size:13px;color:#aaa;line-height:1.55">$hOpt1</div>
<form method=POST action=/set-token>
<textarea name=mut placeholder="$hPastePh"></textarea>
<button class="btn btn-p" type=submit>$hSaveTok</button>
</form>
${if(has)"<form method=POST action=/clear-token><button class='btn btn-s' type=submit>$hClearTok</button></form>" else ""}
<div style="font-size:13px;color:#aaa;line-height:1.55;margin-top:16px">$hOpt2</div>
<form method=POST action=/request-signin>
<button class="btn btn-p" type=submit>$hOpenSignIn</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hNoPhone</div>
</div>

<div class=card>
<h2>$hLyrOff</h2>
<div class=row><div class=label>$hCurOff</div><div class=sub2 style=color:#aaa>${currentOffset}ms</div></div>
<form method=POST action=/set-lyrics-offset>
<input name=offset type=number value="$currentOffset" placeholder="0" style="width:100%;background:#1c1c1e;border:1.5px solid #2c2c2e;border-radius:8px;color:#e5e5e7;font-family:monospace;font-size:13px;padding:10px;outline:none;margin-top:4px">
<button class="btn btn-p" type=submit style=margin-top:8px>$hSetOff</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hOffTip</div>
</div>

<div class=card>
<h2>$hBeatLat</h2>
<div class=row><div class=label>$hCurLat</div><div class=sub2 style=color:#aaa>${currentBeatLatency}ms</div></div>
<form method=POST action=/set-beat-latency>
<input name=latency type=range min=0 max=500 step=10 value="$currentBeatLatency" oninput="document.getElementById('bv').textContent=this.value+'ms'" style="width:100%;accent-color:#0091ff;margin-top:8px">
<div style="font-size:12px;color:#aaa;text-align:center;margin-top:4px"><span id=bv>${currentBeatLatency}ms</span></div>
<button class="btn btn-p" type=submit style=margin-top:8px>$hApplyReset</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hLatTip</div>
</div>

<div class=card>
<h2>$hPcSrv</h2>
<div class=row><div class=label>$hCur</div><div class=sub2 style=color:#aaa>${if (serverIp.isEmpty()) hNotSetShort else serverIp}</div></div>
<form method=POST action=/set-server-ip>
<input name=serverip type=text inputmode=decimal placeholder="192.168.1.190" value="$serverIp" style="width:100%;box-sizing:border-box;padding:10px;margin-top:8px;border-radius:6px;border:1px solid #333;background:#0d0d0d;color:#fff;font-family:monospace;font-size:15px">
<button class="btn btn-p" type=submit style=margin-top:8px>$hSetIp</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hIpTip</div>
</div>

<div class=card>
<h2>$hGuestTitle</h2>
<div style="font-size:12px;color:#aaa;margin-bottom:10px">$hGuestDesc</div>
<form method=POST action=/set-guest-level><div style="display:flex;flex-direction:column;gap:6px">$guestLevelButtons</div></form>
${if (guestQr.isNotEmpty()) "<div style='text-align:center;margin-top:14px'><div style='display:inline-block'>$guestQr</div><div class=sub2 style='color:#aaa;margin-top:8px;word-break:break-all'>$hScanJoin — $guestUrl</div></div>" else "<div style='font-size:11px;color:#555;margin-top:10px'>$hPickLevel</div>"}
</div>

<div class=card>
<h2>$hVolTitle</h2>
<div class=row><div class=label>$hStatus</div><div class=sub2 style="color:${if (volLevelOn) "#6bcb77" else "#aaa"}">${if (volLevelOn) hVolOn else hVolOff}</div></div>
<form method=POST action=/set-volume-leveling>
<input type=hidden name=vol value="${if (volLevelOn) "0" else "1"}">
<button class="btn ${if (volLevelOn) "" else "btn-p"}" type=submit style=margin-top:8px>${if (volLevelOn) hTurnOff else hTurnOn}</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hVolTip</div>
</div>

<div class=card>
<h2>$hBgTitle</h2>
<div class=row><div class=label>$hStatus</div><div class=sub2 style="color:${if (bgPlayOn) "#6bcb77" else "#aaa"}">${if (bgPlayOn) hBgOn else hBgOff}</div></div>
<form method=POST action=/set-background-play>
<input type=hidden name=bg value="${if (bgPlayOn) "0" else "1"}">
<button class="btn ${if (bgPlayOn) "" else "btn-p"}" type=submit style=margin-top:8px>${if (bgPlayOn) hTurnOff else hTurnOn}</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hNextLaunch</div>
</div>

<div class=card>
<h2>$hCfTitle</h2>
<div class=row><div class=label>$hCfLen</div><div class=sub2 style=color:#aaa>${crossfadeSec}s</div></div>
<form method=POST action=/set-crossfade>
<input name=crossfade type=range min=${CrossfadePreferences.MIN_MS} max=${CrossfadePreferences.MAX_MS} step=500 value="$currentCrossfade" oninput="document.getElementById('cv').textContent=(this.value/1000).toFixed(1)+'s'" style="width:100%;accent-color:#0091ff;margin-top:8px">
<div style="font-size:12px;color:#aaa;text-align:center;margin-top:4px"><span id=cv>${crossfadeSec}s</span></div>
<button class="btn btn-p" type=submit style=margin-top:8px>$hSetCf</button>
</form>
<div style="font-size:10px;color:#555;margin-top:8px">$hCfTip</div>
</div>

<div class=card>
<h2>$hBugTitle</h2>
<div class=row><div class=label>$hLastCrash</div><div class=sub2 style="color:${if (com.applemusicktv.util.CrashReporter.lastCrash(context) != null) "#ff3b30" else "#6bcb77"}">${if (com.applemusicktv.util.CrashReporter.lastCrash(context) != null) hCrashYes else hCrashNo}</div></div>
<a class="btn btn-p" href=/report download style=text-decoration:none>$hDlReport</a>
<form method=POST action=/clear-crash><button class="btn btn-s" type=submit>$hClearCrash</button></form>
<div style="font-size:10px;color:#555;margin-top:8px">$hBugTip</div>
</div>

<div class=card>
<h2>$hHowToken</h2>
<ol>
$hHowSteps
</ol>
</div>

<div class=card>
<div class=rbar><h2 style=margin:0>$hNetAct</h2><div style=display:flex;gap:6px><button class=rbtn id=copy-netlogs onclick="copyLogs('netlogs')">$hCopy</button><button class=rbtn onclick=refresh()>↻</button></div></div>
<div class=logs id=netlogs>$netRows</div>
</div>

<div class=card>
<div class=rbar><h2 style=margin:0>$hAppLogs</h2><div style=display:flex;gap:6px><button class=rbtn id=copy-applogs onclick="copyLogs('applogs')">$hCopy</button><button class=rbtn onclick=refresh()>↻</button></div></div>
<div class=logs id=applogs>$logRows</div>
</div>
</body></html>"""
    }
}
