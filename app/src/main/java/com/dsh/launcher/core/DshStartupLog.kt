package com.dsh.launcher.core

import java.io.File
import java.io.RandomAccessFile

/**
 * dsh web 启动输出诊断。
 *
 * 只认本次启动新写入的日志段：上一次失败留下的 EADDRINUSE/Node.js 退出信息
 * 不能让之后本可成功的启动立即误判失败。旧日志在新进程拉起前轮转为 .old，
 * 同时保留偏移读取作为额外保险（兼容从小体积日志继续追加的情况）。
 */
internal object DshStartupLog {
    private const val MAX_FRESH_BYTES = 16_384L
    private val FATAL_MARKERS = listOf("EADDRINUSE", "Node.js v", "dsh: startup failed")

    /** 新进程拉起前轮转旧 web.log；失败不影响启动（重定向仍会截断）。 */
    fun rotateForFreshStart(log: File) {
        runCatching {
            if (!log.isFile) return
            val old = File(log.parentFile, log.name + ".old")
            old.delete()
            if (!log.renameTo(old)) {
                old.writeBytes(log.readBytes())
                log.delete()
            }
        }
    }

    /** 读取 sinceOffset 之后（或截断后的全部）尾部字节，避免把旧错误当本次输出。 */
    fun freshText(log: File, sinceOffset: Long): String = runCatching {
        if (!log.isFile) return ""
        val len = log.length()
        if (len <= 0L) return ""
        val floor = if (sinceOffset in 1..len) sinceOffset else 0L
        val from = maxOf(floor, len - MAX_FRESH_BYTES)
        val size = (len - from).coerceAtLeast(0L).toInt()
        if (size == 0) return ""
        RandomAccessFile(log, "r").use { raf ->
            raf.seek(from)
            val buf = ByteArray(size)
            raf.readFully(buf)
            String(buf, Charsets.UTF_8)
        }
    }.getOrDefault("")

    fun isFatal(text: String): Boolean = FATAL_MARKERS.any(text::contains)

    fun isFatalSince(log: File, sinceOffset: Long): Boolean = isFatal(freshText(log, sinceOffset))
}
