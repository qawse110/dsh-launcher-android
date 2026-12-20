package com.dsh.launcher.ui

/**
 * 控制台命令历史的纯规则：去掉首尾空白、忽略空命令、与上一条相同不重复记录。
 * 历史只保存在本机；调用方负责传入不可变副本和持久化。
 */
object ConsoleHistoryModel {
    const val DEFAULT_LIMIT = 50

    fun append(history: List<String>, rawCommand: String, limit: Int = DEFAULT_LIMIT): List<String> {
        val command = rawCommand.trim()
        if (command.isEmpty()) return history
        val effectiveLimit = limit.coerceAtLeast(1)
        if (history.lastOrNull() == command) return history.takeLast(effectiveLimit)
        return (history + command).takeLast(effectiveLimit)
    }

    /** 旧版本或损坏的存储可能包含空白/超量项：加载时同样归一化并截断。 */
    fun sanitize(raw: List<String>, limit: Int = DEFAULT_LIMIT): List<String> =
        raw.fold(emptyList()) { acc, item -> append(acc, item, limit) }
}
