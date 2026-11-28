package com.nebo.phoneproxy

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger

/** 出站通道：Android 上由 [CellularBinder] 实现（每条 socket 都 Network.bindSocket 到蜂窝）。 */
interface Egress {
    fun resolve(host: String): Array<InetAddress>
    fun newTcpSocket(): Socket
    fun newUdpSocket(): DatagramSocket
}

/** 出站网络（蜂窝）当前不可用。 */
class NoEgressNetworkException : IOException("当前没有可用的蜂窝网络")

/**
 * 纯 Kotlin 的 SOCKS5 服务端（RFC 1928 + RFC 1929）。
 *
 * 功能对应 5G Proxy Pro 原生 C 引擎的基础子集：CONNECT、UDP ASSOCIATE、
 * IPv4/IPv6/域名地址、可选用户名密码认证。模型是“每连接两个线程”，
 * 并发上限 [maxConns]，足够个人代理使用；不实现上游的 UDP-in-TCP 扩展命令 0x04。
 *
 * 只监听 [bindHost]（默认 127.0.0.1）：对外暴露交给 frpc，手机本身不在任何网卡上开放代理端口。
 * 本类不依赖 Android API，可在桌面 JVM 上做冒烟测试。
 */
class Socks5Server(
    private val bindHost: String,
    private val port: Int,
    private val egress: Egress,
    /** 返回 (用户名, 密码)；返回 null 表示无认证。每次握手时读取，修改后对新连接立即生效。 */
    private val credentials: () -> Pair<String, String>?,
    private val logger: (String) -> Unit,
    private val maxConns: Int = 512,
) {
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val slots = Semaphore(maxConns)
    private val active = AtomicInteger()
    private val clients = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<java.io.Closeable, Boolean>())

    @Volatile private var running = false

    val activeConnections: Int get() = active.get()
    val isRunning: Boolean get() = running && server?.isClosed == false

    @Throws(IOException::class)
    fun start() {
        if (running) return
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName(bindHost), port), 128)
        server = ss
        pool = Executors.newCachedThreadPool { r -> Thread(r, "socks5-worker").apply { isDaemon = true } }
        running = true
        Thread({ acceptLoop(ss) }, "socks5-accept").apply { isDaemon = true }.start()
        logger("SOCKS5 监听 $bindHost:$port（认证：${if (credentials() != null) "用户名/密码" else "无"}）")
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        clients.toList().forEach { runCatching { it.close() } }
        clients.clear()
        pool?.shutdownNow()
        pool = null
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val client = try {
                ss.accept()
            } catch (e: IOException) {
                if (running) logger("accept 失败：$e")
                break
            }
            if (!slots.tryAcquire()) {
                logger("连接数已达上限 $maxConns，拒绝新连接")
                runCatching { client.close() }
                continue
            }
            active.incrementAndGet()
            clients += client
            val p = pool
            if (p == null) { release(client); break }
            p.execute {
                try {
                    handle(client)
                } catch (_: Throwable) {
                } finally {
                    release(client)
                }
            }
        }
    }

    private fun release(c: Socket) {
        clients -= c
        runCatching { c.close() }
        active.decrementAndGet()
        slots.release()
    }

    private fun handle(client: Socket) {
        client.tcpNoDelay = true
        client.soTimeout = HANDSHAKE_TIMEOUT_MS
        val input = DataInputStream(client.getInputStream())
        val out = client.getOutputStream()

        // 1. 方法协商
        if (input.readUnsignedByte() != 5) return
        val nMethods = input.readUnsignedByte()
        val methods = ByteArray(nMethods).also { input.readFully(it) }
        val creds = credentials()
        val wanted = if (creds != null) METHOD_USERPASS else METHOD_NONE
        if (methods.none { (it.toInt() and 0xff) == wanted }) {
            out.write(byteArrayOf(5, 0xff.toByte())); out.flush()
            return
        }
        out.write(byteArrayOf(5, wanted.toByte())); out.flush()

        // 2. RFC 1929 用户名/密码子协商
        if (creds != null) {
            if (input.readUnsignedByte() != 1) return
            val user = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val pass = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val ok = MessageDigest.isEqual(user, creds.first.toByteArray()) and
                MessageDigest.isEqual(pass, creds.second.toByteArray())
            out.write(byteArrayOf(1, if (ok) 0 else 1)); out.flush()
            if (!ok) {
                logger("认证失败，来自 ${client.inetAddress.hostAddress}")
                return
            }
        }

        // 3. 请求
        if (input.readUnsignedByte() != 5) return
        val cmd = input.readUnsignedByte()
        input.readUnsignedByte() // RSV
        val dst = try {
            readAddress(input)
        } catch (e: UnsupportedAddressType) {
            reply(out, REP_ATYP_NOT_SUPPORTED, null); return
        }
        when (cmd) {
            CMD_CONNECT -> handleConnect(client, input, out, dst)
            CMD_UDP_ASSOCIATE -> handleUdpAssociate(client, input, out)
            else -> reply(out, REP_CMD_NOT_SUPPORTED, null)
        }
    }

    private fun handleConnect(client: Socket, input: InputStream, out: OutputStream, dst: Address) {
        val remote: Socket
        try {
            remote = connectOut(dst)
        } catch (e: NoEgressNetworkException) {
            reply(out, REP_NETWORK_UNREACHABLE, null); return
        } catch (e: UnknownHostException) {
            reply(out, REP_HOST_UNREACHABLE, null); return
        } catch (e: SocketTimeoutException) {
            reply(out, REP_TTL_EXPIRED, null); return
        } catch (e: IOException) {
            val msg = e.message ?: ""
            val rep = when {
                msg.contains("ECONNREFUSED") || msg.contains("refused", true) -> REP_CONN_REFUSED
                msg.contains("ENETUNREACH") -> REP_NETWORK_UNREACHABLE
                else -> REP_HOST_UNREACHABLE
            }
            reply(out, rep, null); return
        }
        clients += remote
        try {
            reply(out, REP_SUCCEEDED, InetSocketAddress(remote.localAddress, remote.localPort))
            client.soTimeout = 0
            pool?.submit { pumpUpstream(input, remote) } ?: return
            pumpDownstream(remote.getInputStream(), out)
        } finally {
            clients -= remote
            runCatching { remote.close() }
        }
    }

    private fun connectOut(dst: Address): Socket {
        val addrs = if (dst.ip != null) arrayOf(dst.ip) else egress.resolve(dst.host)
        var last: IOException = UnknownHostException(dst.host)
        // 先 IPv4 后 IPv6：部分运营商 IPv6 出口不稳定
        for (a in addrs.sortedBy { if (it is Inet4Address) 0 else 1 }) {
            val s = egress.newTcpSocket()
            try {
                s.tcpNoDelay = true
                s.keepAlive = true
                s.connect(InetSocketAddress(a, dst.port), CONNECT_TIMEOUT_MS)
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                last = e
            }
        }
        throw last
    }

    /** 客户端 → 目标。客户端 EOF 后对目标半关闭，并给下行一个空闲超时兜底，避免目标不关连接时线程悬挂。 */
    private fun pumpUpstream(src: InputStream, remote: Socket) {
        val dst = remote.getOutputStream()
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                dst.write(buf, 0, n)
            }
        } catch (_: IOException) {
        } finally {
            runCatching { remote.shutdownOutput() }
            runCatching { remote.soTimeout = HALF_CLOSE_IDLE_MS }
        }
    }

    /** 目标 → 客户端。结束时由调用方关闭两端，客户端侧的上行读取也随之退出。 */
    private fun pumpDownstream(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = src.read(buf)
                if (n < 0) break
                dst.write(buf, 0, n)
            }
        } catch (_: IOException) {
        }
    }

    /**
     * UDP ASSOCIATE 基础版：在客户端连进来的那个本地地址上开一个 UDP 中继口，
     * 出站 UDP socket 同样绑定蜂窝网络。中继生命周期跟随 TCP 控制连接。
     * 注意：经 frp 的 tcp 类型代理远程访问时 UDP 不会被转发，此功能只对本机/直连客户端有效。
     */
    private fun handleUdpAssociate(client: Socket, input: InputStream, out: OutputStream) {
        val relay = DatagramSocket(InetSocketAddress(client.localAddress, 0))
        val egressSock = try {
            egress.newUdpSocket()
        } catch (e: IOException) {
            relay.close()
            reply(out, if (e is NoEgressNetworkException) REP_NETWORK_UNREACHABLE else REP_GENERAL_FAILURE, null)
            return
        }
        clients += relay
        clients += egressSock
        try {
            reply(out, REP_SUCCEEDED, InetSocketAddress(relay.localAddress, relay.localPort))
            client.soTimeout = 0
            val peer = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>(null)
            val clientIp = client.inetAddress

            val fromClient = pool?.submit {
                val buf = ByteArray(65535)
                try {
                    while (true) {
                        val pkt = DatagramPacket(buf, buf.size)
                        relay.receive(pkt)
                        if (pkt.address != clientIp) continue // 只接受控制连接同一来源
                        peer.set(InetSocketAddress(pkt.address, pkt.port))
                        val parsed = parseUdpHeader(buf, pkt.length) ?: continue
                        val target = parsed.first.ip ?: runCatching { egress.resolve(parsed.first.host).first() }.getOrNull() ?: continue
                        egressSock.send(DatagramPacket(buf, parsed.second, pkt.length - parsed.second, target, parsed.first.port))
                    }
                } catch (_: IOException) {
                }
            } ?: return
            val fromRemote = pool?.submit {
                val buf = ByteArray(65535)
                try {
                    while (true) {
                        val pkt = DatagramPacket(buf, buf.size)
                        egressSock.receive(pkt)
                        val to = peer.get() ?: continue
                        val header = encodeAddress(InetSocketAddress(pkt.address, pkt.port))
                        val data = ByteArray(3 + header.size + pkt.length)
                        System.arraycopy(header, 0, data, 3, header.size)
                        System.arraycopy(buf, 0, data, 3 + header.size, pkt.length)
                        relay.send(DatagramPacket(data, data.size, to))
                    }
                } catch (_: IOException) {
                }
            } ?: return
            // 控制连接读到 EOF 即结束关联
            try { while (input.read() >= 0) { } } catch (_: IOException) { }
            fromClient.cancel(true)
            fromRemote.cancel(true)
        } finally {
            clients -= relay
            clients -= egressSock
            relay.close()
            egressSock.close()
        }
    }

    // ---- 协议编解码 ----

    class Address(val host: String, val ip: InetAddress?, val port: Int)
    private class UnsupportedAddressType : IOException()

    private fun readAddress(input: DataInputStream): Address {
        return when (input.readUnsignedByte()) {
            ATYP_IPV4 -> {
                val b = ByteArray(4).also { input.readFully(it) }
                val ip = InetAddress.getByAddress(b)
                Address(ip.hostAddress ?: "", ip, input.readUnsignedShort())
            }
            ATYP_IPV6 -> {
                val b = ByteArray(16).also { input.readFully(it) }
                val ip = InetAddress.getByAddress(b)
                Address(ip.hostAddress ?: "", ip, input.readUnsignedShort())
            }
            ATYP_DOMAIN -> {
                val b = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
                Address(String(b, Charsets.US_ASCII), null, input.readUnsignedShort())
            }
            else -> throw UnsupportedAddressType()
        }
    }

    /** 解析 UDP 请求头，返回 (目标地址, 数据起始偏移)；分片(FRAG≠0)直接丢弃。 */
    private fun parseUdpHeader(b: ByteArray, len: Int): Pair<Address, Int>? {
        if (len < 4 || b[2].toInt() != 0) return null
        var i = 4
        val addr = when (b[3].toInt()) {
            ATYP_IPV4 -> {
                if (len < i + 6) return null
                val ip = InetAddress.getByAddress(b.copyOfRange(i, i + 4)); i += 4
                Address(ip.hostAddress ?: "", ip, 0)
            }
            ATYP_IPV6 -> {
                if (len < i + 18) return null
                val ip = InetAddress.getByAddress(b.copyOfRange(i, i + 16)); i += 16
                Address(ip.hostAddress ?: "", ip, 0)
            }
            ATYP_DOMAIN -> {
                val l = b[i].toInt() and 0xff
                if (len < i + 1 + l + 2) return null
                val h = String(b, i + 1, l, Charsets.US_ASCII); i += 1 + l
                Address(h, null, 0)
            }
            else -> return null
        }
        val port = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)
        i += 2
        return Address(addr.host, addr.ip, port) to i
    }

    private fun encodeAddress(a: InetSocketAddress?): ByteArray {
        val ip = a?.address
        val port = a?.port ?: 0
        val body = when (ip) {
            is Inet6Address -> byteArrayOf(ATYP_IPV6.toByte()) + ip.address
            is Inet4Address -> byteArrayOf(ATYP_IPV4.toByte()) + ip.address
            else -> byteArrayOf(ATYP_IPV4.toByte(), 0, 0, 0, 0)
        }
        return body + byteArrayOf((port shr 8).toByte(), port.toByte())
    }

    private fun reply(out: OutputStream, rep: Int, bound: InetSocketAddress?) {
        try {
            out.write(byteArrayOf(5, rep.toByte(), 0) + encodeAddress(bound))
            out.flush()
        } catch (_: SocketException) {
        }
    }

    companion object {
        private const val HANDSHAKE_TIMEOUT_MS = 15_000
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val HALF_CLOSE_IDLE_MS = 60_000

        private const val METHOD_NONE = 0x00
        private const val METHOD_USERPASS = 0x02

        private const val CMD_CONNECT = 0x01
        private const val CMD_UDP_ASSOCIATE = 0x03

        private const val ATYP_IPV4 = 0x01
        private const val ATYP_DOMAIN = 0x03
        private const val ATYP_IPV6 = 0x04

        private const val REP_SUCCEEDED = 0x00
        private const val REP_GENERAL_FAILURE = 0x01
        private const val REP_NETWORK_UNREACHABLE = 0x03
        private const val REP_HOST_UNREACHABLE = 0x04
        private const val REP_CONN_REFUSED = 0x05
        private const val REP_TTL_EXPIRED = 0x06
        private const val REP_CMD_NOT_SUPPORTED = 0x07
        private const val REP_ATYP_NOT_SUPPORTED = 0x08
    }
}
