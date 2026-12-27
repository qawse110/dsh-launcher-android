package com.dsh.launcher.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.MembershipKey
import java.nio.channels.SelectionKey
import java.nio.channels.Selector

/** 仅局域网访问开启且中继已监听时发布固定 hostname 的 Android mDNS 响应器。 */
class MdnsResponder(private val context: Context) {
    private val sendLock = Any()
    @Volatile private var running = false
    private var channel: DatagramChannel? = null
    private var selector: Selector? = null
    private var membership: MembershipKey? = null
    private var thread: Thread? = null
    private var lock: WifiManager.MulticastLock? = null
    @Volatile private var config: MdnsPackets.Config? = null
    @Volatile private var closedByError = false
    @Volatile var lastError: String? = null
        private set

    val isRunning: Boolean get() = running && channel?.isOpen == true && selector?.isOpen == true

    /**
     * 必须使用真正的 IPv4 通配 socket：Android 的 MulticastSocket(5353) 及 wildcard
     * MulticastSocket 可能落到 IPv6-only socket；改绑具体单播 IPv4 虽可收发单播，
     * 却收不到目的地址为 224.0.0.251 的标准 mDNS 组播查询。
     * 只有 StandardProtocolFamily.INET 才能在 Android 上稳定得到 AF_INET 的 0.0.0.0:5353。
     */
    @Synchronized
    fun start(iface: NetworkInterface, config: MdnsPackets.Config) {
        stop()
        lastError = null
        closedByError = false
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val acquired = wifi?.createMulticastLock("dsh-lan-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            lock = acquired
            val ch = DatagramChannel.open(StandardProtocolFamily.INET)
            val sel = Selector.open()
            try {
                ch.setOption(StandardSocketOptions.SO_REUSEADDR, true)
                ch.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), MdnsPackets.PORT))
                ch.configureBlocking(false)
                // 组播出接口与 TTL；个别 ROM 不支持某个可选选项时保留原始错误供 UI 诊断，
                // 但绝不退回绑定单播地址。
                setOptionalOption(ch, StandardSocketOptions.IP_MULTICAST_IF, iface)
                setOptionalOption(ch, StandardSocketOptions.IP_MULTICAST_TTL, 255)
                setOptionalOption(ch, StandardSocketOptions.IP_MULTICAST_LOOP, false)
                val group = InetAddress.getByName(MdnsPackets.GROUP)
                ch.join(group, iface)?.let { membership = it }
                ch.register(sel, SelectionKey.OP_READ)
            } catch (t: Throwable) {
                runCatching { sel.close() }
                runCatching { ch.close() }
                throw t
            }
            channel = ch
            selector = sel
            this.config = config
            running = true
            thread = Thread({ loop(ch, sel) }, "lan-mdns").apply { isDaemon = true; start() }
            sendAnnouncement(config, goodbye = false)
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            stop()
            throw t
        }
    }

    private fun <T> setOptionalOption(ch: DatagramChannel, option: java.net.SocketOption<T>, value: T) {
        try {
            ch.setOption(option, value)
        } catch (t: Throwable) {
            lastError = "${option.name()}: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun loop(ch: DatagramChannel, sel: Selector) {
        val buf = ByteBuffer.allocate(9000)
        var lastAnnounce = SystemClock.elapsedRealtime()
        try {
            while (running && !Thread.currentThread().isInterrupted) {
                val cfg = config ?: break
                val ready = try {
                    sel.select(500L)
                } catch (_: java.nio.channels.ClosedSelectorException) {
                    break
                }
                if (!running) break
                if (ready > 0) {
                    val keys = sel.selectedKeys()
                    val it = keys.iterator()
                    while (it.hasNext()) {
                        val key = it.next()
                        it.remove()
                        if (!key.isValid || !key.isReadable) continue
                        buf.clear()
                        val peer = try {
                            ch.receive(buf)
                        } catch (_: java.nio.channels.NotYetConnectedException) {
                            null
                        } catch (_: java.nio.channels.AsynchronousCloseException) {
                            null
                        }
                        if (peer is InetSocketAddress) {
                            buf.flip()
                            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                            val reply = MdnsPackets.answerQuery(bytes, peer.port, cfg)
                            if (reply != null) {
                                val to: InetAddress = if (reply.multicast) InetAddress.getByName(MdnsPackets.GROUP) else peer.address
                                val port = if (reply.multicast) MdnsPackets.PORT else peer.port
                                sendRaw(reply.bytes, to, port)
                            }
                        }
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastAnnounce >= 60_000L) {
                    sendAnnouncement(cfg, goodbye = false)
                    lastAnnounce = now
                }
            }
        } catch (t: Throwable) {
            if (running) {
                closedByError = true
                lastError = t.message ?: t.javaClass.simpleName
            }
        } finally {
            // 读取循环异常退出后不可继续宣称已发布；正常 stop 已在 running=false 后自行清理。
            if (running && closedByError) running = false
        }
    }

    private fun sendRaw(bytes: ByteArray, address: InetAddress, port: Int) {
        synchronized(sendLock) {
            try {
                val ch = channel ?: return
                if (!ch.isOpen) return
                val sent = ch.send(ByteBuffer.wrap(bytes), InetSocketAddress(address, port))
                if (sent != bytes.size) lastError = "send short write $sent/${bytes.size}"
            } catch (t: Throwable) {
                lastError = "send: ${t.message ?: t.javaClass.simpleName}"
            }
        }
    }

    private fun sendAnnouncement(cfg: MdnsPackets.Config, goodbye: Boolean) {
        val bytes = MdnsPackets.announcement(cfg, goodbye)
        try {
            sendRaw(bytes, InetAddress.getByName(MdnsPackets.GROUP), MdnsPackets.PORT)
        } catch (_: Throwable) {}
    }

    @Synchronized
    fun stop() {
        val wasRunning = running || channel != null
        val cfg = config
        running = false
        if (wasRunning && cfg != null) sendAnnouncement(cfg, goodbye = true)
        synchronized(sendLock) {
            runCatching { membership?.drop() }
            membership = null
            runCatching { channel?.close() }
            channel = null
            runCatching { selector?.close() }
            selector = null
        }
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            try { t.join(1000) } catch (_: InterruptedException) {}
        }
        try { lock?.release() } catch (_: Throwable) {}
        lock = null
        config = null
        closedByError = false
    }
}
