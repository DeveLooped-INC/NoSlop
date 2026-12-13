package com.noslop.app.net

import com.noslop.app.debug.Logger
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object HttpClientProvider {

    private const val TAG = "DNS"
    private const val BROWSER_USER_AGENT = NoSlopUserAgent.BROWSER // NOSLOP_ONE_BROWSER_UA_V1

    /**
     * DNS for the direct (Tor off) clients: the Android system resolver. NOSLOP_NO_DOH_V1: the opt-in
     * Cloudflare / Google DNS-over-HTTPS fallback was never switched on (nothing set enableDohFallback) and is
     * removed with its dependency. NXDOMAIN, e.g. a Pi-hole block, stays final; an empty answer fails.
     */
    internal val systemDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val result = Dns.SYSTEM.lookup(hostname)
            if (result.isEmpty()) throw java.net.UnknownHostException("DNS resolution failed for $hostname")
            return result
        }
    }

    /**
     * The main HTTP client used for all clearnet requests (feeds, YouTube,
     * archive.org, Vimeo config, etc.).
     *
     * - The system DNS resolver ([systemDns])
     * - Browser User-Agent injected via interceptor so every request looks like
     *   a desktop browser (some RSS hosts and APIs reject non-browser UAs)
     * - 30 s connect / read timeouts — generous enough for slow servers, tight
     *   enough to surface failures instead of hanging indefinitely
     */
    
    @Volatile
    var useTorForClearnet: Boolean = true

    @Volatile
    var isAutoUpdateEnabled: Boolean = true

    val activeClearnetClient: OkHttpClient
        get() = if (useTorForClearnet) torClient else rawClearnetClient

    // --- NOSLOP_TOR_CIRCUIT_V1 ---
    // There is deliberately NO media-specific client and no direct fallback.
    // If Tor cannot carry it, NoSlop does not fetch it — the alternative is
    // handing the user's IP to the very services the project exists to keep at
    // arm's length.
    //
    // Media and its resolution both use activeClearnetClient, so that the ip= lock
    // on a googlevideo URL is issued to, and used by, the same exit.

    private val isolatedMediaClientCache = ConcurrentHashMap<String, OkHttpClient>()

    /**
     * SOCKS5 Stream Isolation Client.
     * Each distinct streamId is assigned its own isolated Tor circuit via Tor's IsolateSOCKSAuth.
     * Media resolution and media byte playback share the identical streamId, guaranteeing that
     * googlevideo.com's ip= lock matches the resolving exit node IP, while preventing circuit
     * rotations or collisions between different videos.
     */
    fun getOrCreateIsolatedMediaClient(streamId: String): OkHttpClient {
        if (!useTorForClearnet) return rawClearnetClient

        val cleanId = streamId.take(64)
        return isolatedMediaClientCache.computeIfAbsent(cleanId) { id ->
            val socketFactory = TorSocksSocketFactory(
                proxyHost = "127.0.0.1",
                proxyPort = com.noslop.app.BuildConfig.TOR_SOCKS_PORT,
                username = id
            )
            OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .socketFactory(socketFactory)
                .dns(TorDns)
                .connectionPool(okhttp3.ConnectionPool(4, 60, TimeUnit.SECONDS))
                .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
                .connectTimeout(35, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(torGuardInterceptor)
                .addInterceptor(userAgentInterceptor)
                .addInterceptor(com.noslop.app.feeds.SourceHealth.interceptor) // NOSLOP_SOURCE_STATUS_V1
                .build()
        }.also {
            if (isolatedMediaClientCache.size > 60) {
                val it = isolatedMediaClientCache.keys.iterator()
                var removed = 0
                while (it.hasNext() && removed < 20) {
                    it.next()
                    it.remove()
                    removed++
                }
            }
        }
    }

    /**
     * True when it is safe to dispatch network work: either Tor is off by
     * configuration, or Tor is fully READY.
     */
    val isNetworkReady: Boolean
        get() = !useTorForClearnet ||
            com.noslop.app.tor.TorService.torState.value == com.noslop.app.tor.TorState.READY

    /**
     * Suspend until network work can safely be dispatched. Returns false if Tor
     * never came up, in which case the caller should surface that rather than
     * proceed.
     */
    suspend fun awaitNetworkReady(timeoutMs: Long = 90_000L): Boolean {
        if (!useTorForClearnet) return true
        return com.noslop.app.tor.TorService.awaitReady(timeoutMs)
    }

    private val userAgentInterceptor = okhttp3.Interceptor { chain ->
        val request = chain.request()
        if (request.header("User-Agent") != null) {
            chain.proceed(request)
        } else {
            chain.proceed(
                request.newBuilder()
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .build()
            )
        }
    }

    val rawClearnetClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY) // Force direct connection for LAN/clearnet, ignoring Tor system properties
            .dns(systemDns)
            .addInterceptor(userAgentInterceptor)
            .addInterceptor(com.noslop.app.feeds.SourceHealth.interceptor) // NOSLOP_SOURCE_STATUS_V1
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val loopbackClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val torGuardInterceptor = okhttp3.Interceptor { chain ->
        if (!useTorForClearnet) return@Interceptor chain.proceed(chain.request())

        val state = com.noslop.app.tor.TorService.torState.value
        
        // Fail fast only if Tor is completely dead or failed.
        // If it is PROXY_READY or STARTING, allow requests to reach Tor SOCKS proxy.
        if (state == com.noslop.app.tor.TorState.FAILED || state == com.noslop.app.tor.TorState.IDLE) {
            Logger.warn(TAG, "Tor is unavailable ($state) — failing fast for ${chain.request().url}")
            throw java.io.IOException("Tor is unavailable ($state) — failing fast to prevent hangs")
        }

        chain.proceed(chain.request())
    }

    /**
     * Tor SOCKS5 proxy client.  Used by MeshTransport and any route that should
     * go through Tor.  No custom DNS needed — the SOCKS proxy resolves hostnames
     * on the exit node.
     */
    val torClient: OkHttpClient by lazy {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .addInterceptor(torGuardInterceptor)
            .addInterceptor(userAgentInterceptor)
            .addInterceptor(com.noslop.app.feeds.SourceHealth.interceptor) // NOSLOP_SOURCE_STATUS_V1
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", com.noslop.app.BuildConfig.TOR_SOCKS_PORT)))
            // --- NOSLOP_FAST_FAIL_V1 ---
            // The 60s connect timeout was justified as "better mesh
            // reliability", but MeshTransport does not use this client at all —
            // it opens raw SOCKS sockets with its own 10-15s timeouts. So the
            // 60s only ever applied to HTTP, where its effect was to turn a
            // dead network into a four-minute splash screen: in the 13:56
            // capture every one of ~30 requests burned exactly 60s before
            // reporting "Connect timed out".
            //
            // Establishing a SOCKS connection through an already-bootstrapped
            // Tor takes seconds; 20s is generous. Read and write stay at 60s —
            // media streaming over a slow circuit genuinely needs that, and
            // read time was never the thing hanging.
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

internal object TorDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        // Return dummy InetAddress with the hostname so OkHttp passes the hostname into
        // InetSocketAddress without performing a local DNS lookup. Tor SOCKS5 resolves domain names
        // remotely at the exit node via ATYP 0x03.
        return listOf(InetAddress.getByAddress(hostname, byteArrayOf(0, 0, 0, 0)))
    }
}

internal class TorSocksSocket(
    private val proxyHost: String,
    private val proxyPort: Int,
    private val username: String
) : Socket() {

    private var targetEndpoint: InetSocketAddress? = null

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val target = endpoint as? InetSocketAddress
            ?: throw IOException("Unsupported endpoint type: ${endpoint?.javaClass?.name}")
        targetEndpoint = target

        val handshakeTimeout = if (timeout > 0) timeout else 35000

        // 1. Connect TCP socket to Tor SOCKS5 proxy on 127.0.0.1:proxyPort
        super.connect(InetSocketAddress(proxyHost, proxyPort), handshakeTimeout)

        val inStream = super.getInputStream()
        val outStream = super.getOutputStream()

        val prevSoTimeout = super.getSoTimeout()
        super.setSoTimeout(handshakeTimeout)

        try {
            // 2. SOCKS5 greeting: Method 0x02 (Username/Password auth)
            outStream.write(byteArrayOf(0x05, 0x01, 0x02))
            outStream.flush()

            val ver = inStream.read()
            val method = inStream.read()
            if (ver != 0x05 || method != 0x02) {
                throw IOException("SOCKS5 proxy rejected username auth: ver=$ver, method=$method")
            }

            // 3. Username/Password subnegotiation (RFC 1929)
            // [0x01, ulen, username..., plen, password...]
            val userBytes = username.toByteArray(Charsets.UTF_8)
            val safeUserBytes = if (userBytes.size > 255) userBytes.copyOf(255) else userBytes
            val passBytes = ByteArray(0)
            val authReq = ByteArray(3 + safeUserBytes.size + passBytes.size)
            authReq[0] = 0x01
            authReq[1] = safeUserBytes.size.toByte()
            System.arraycopy(safeUserBytes, 0, authReq, 2, safeUserBytes.size)
            authReq[2 + safeUserBytes.size] = passBytes.size.toByte()
            outStream.write(authReq)
            outStream.flush()

            val authVer = inStream.read()
            val authStatus = inStream.read()
            if (authStatus != 0x00) {
                throw IOException("SOCKS5 auth failed: ver=$authVer, status=0x${authStatus.toString(16)}")
            }

            // 4. SOCKS5 CONNECT command (RFC 1928) with DOMAINNAME (0x03)
            val hostStr = target.hostName
            val hostBytes = hostStr.toByteArray(Charsets.UTF_8)
            val port = target.port

            val cmd = ByteArray(4 + 1 + hostBytes.size + 2)
            cmd[0] = 0x05
            cmd[1] = 0x01 // CONNECT
            cmd[2] = 0x00 // RSV
            cmd[3] = 0x03 // DOMAINNAME
            cmd[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, cmd, 5, hostBytes.size)
            cmd[5 + hostBytes.size] = (port shr 8).toByte()
            cmd[6 + hostBytes.size] = (port and 0xFF).toByte()

            outStream.write(cmd)
            outStream.flush()

            // 5. Read SOCKS5 reply
            val repVer = inStream.read()
            val repCode = inStream.read()
            inStream.read() // RSV (reserved), ignored
            val repAtyp = inStream.read()
            if (repVer < 0 || repCode < 0) {
                throw IOException("Unexpected EOF from SOCKS5 proxy")
            }
            if (repCode != 0x00) {
                throw IOException("SOCKS5 connect to $hostStr:$port failed: rep=0x${repCode.toString(16)}")
            }

            // Consume bound address and port
            when (repAtyp) {
                0x01 -> readExact(inStream, 4 + 2) // IPv4 + Port
                0x03 -> {
                    val len = inStream.read()
                    if (len < 0) throw IOException("Unexpected EOF reading SOCKS5 domain length")
                    readExact(inStream, len + 2) // Domain + Port
                }
                0x04 -> readExact(inStream, 16 + 2) // IPv6 + Port
                else -> throw IOException("Unknown SOCKS5 address type: $repAtyp")
            }
        } finally {
            super.setSoTimeout(prevSoTimeout)
        }
    }

    private fun readExact(inStream: InputStream, count: Int) {
        var read = 0
        val buf = ByteArray(count)
        while (read < count) {
            val r = inStream.read(buf, read, count - read)
            if (r < 0) throw IOException("Unexpected EOF reading SOCKS5 response")
            read += r
        }
    }

    override fun getRemoteSocketAddress(): SocketAddress? = targetEndpoint ?: super.getRemoteSocketAddress()
    override fun getInetAddress(): InetAddress? = targetEndpoint?.address ?: super.getInetAddress()
    override fun getPort(): Int = targetEndpoint?.port ?: super.getPort()
}

internal class TorSocksSocketFactory(
    private val proxyHost: String,
    private val proxyPort: Int,
    private val username: String
) : javax.net.SocketFactory() {
    override fun createSocket(): Socket = TorSocksSocket(proxyHost, proxyPort, username)
    override fun createSocket(host: String, port: Int): Socket = createSocket().apply { connect(InetSocketAddress.createUnresolved(host, port)) }
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket = createSocket(address, port)
}