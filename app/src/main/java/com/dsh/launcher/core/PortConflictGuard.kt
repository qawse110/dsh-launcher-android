package com.dsh.launcher.core

import java.io.File

/**
 * 判断固定回环端口是否被其他应用占用。
 * Android 不允许普通应用终止其他 uid 的进程；如果只探测「端口能响应」就宣告启动成功，
 * WebView 最终会拿着本应用的入口令牌访问别人的服务，表现为认证失败的白屏。
 */
object PortConflictGuard {
    data class Listener(val port: Int, val uid: Long)

    private val procFiles = listOf("/proc/net/tcp", "/proc/net/tcp6")

    /** 解析 /proc/net/tcp{,6} 的 LISTEN(state=0A) 行：本地地址最后一列为十六进制端口，第 8 列为 uid。 */
    fun parseListeners(text: String): List<Listener> {
        val result = mutableListOf<Listener>()
        for (line in text.lineSequence().drop(1)) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 10 || !parts[3].equals("0A", ignoreCase = true)) continue
            val port = parts[1].substringAfterLast(':').toIntOrNull(16) ?: continue
            val uid = parts[7].toLongOrNull() ?: continue
            result.add(Listener(port, uid))
        }
        return result
    }

    fun foreignListeners(procNetTexts: List<String>, myUid: Long, port: Int): List<Listener> =
        procNetTexts.flatMap(::parseListeners).filter { it.port == port && it.uid != myUid }.distinct()

    /**
     * 读取系统表失败时返回空列表（未知 ≠ 确认被占用），保持旧行为不误伤；
     * 只有明确读到非同 uid 的监听者才阻止复用，不尝试唤醒、停止或干扰其他应用。
     */
    fun foreignListenersOnDevice(port: Int, myUid: Long): List<Listener> {
        val texts = procFiles.mapNotNull { path -> runCatching { File(path).readText() }.getOrNull() }
        return foreignListeners(texts, myUid, port)
    }
}
