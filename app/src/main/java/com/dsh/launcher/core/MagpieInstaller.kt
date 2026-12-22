package com.dsh.launcher.core

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/** 已安装 Magpie 的磁盘事实：大小与 SHA-256；不依赖启动器记忆的版本号。 */
data class InstalledMagpie(val binary: File, val sizeBytes: Long, val sha256: String)
data class MagpieInstallResult(val status: PreinstallStatus, val message: String, val installed: InstalledMagpie?)

/**
 * 从 Magpie 官方更新源在线安装/更新：先流式写入同目录临时文件，完整长度和 SHA-256 都匹配官方元数据
 * 并设置可执行后才替换目标。更新保留旧文件；任何失败清理半成品并恢复旧版，不覆盖用户已有版本。
 */
object MagpieInstaller {
    private const val EXECUTABLE_NAME = "magpie"
    private const val PART_NAME = ".magpie.download"
    private const val BACKUP_NAME = ".magpie.previous"
    private const val PROGRESS_STEP = 512L * 1024L
    private val BUFFER = ByteArray(64 * 1024)

    fun binDir(ctx: Context): File = File(TermuxRuntime.prefix(ctx), "bin")
    fun target(ctx: Context): File = File(binDir(ctx), EXECUTABLE_NAME)
    fun installedBinary(ctx: Context): File? = target(ctx).takeIf { it.isFile && it.canExecute() && it.length() > 0L }
    fun inspectInstalled(ctx: Context): InstalledMagpie? = inspectBinary(target(ctx))
    fun isLatest(installed: InstalledMagpie?, release: MagpieRelease): Boolean =
        installed != null && installed.binary.canExecute() && installed.sizeBytes == release.sizeBytes && installed.sha256.equals(release.sha256, ignoreCase = true)

    internal fun inspectBinary(file: File): InstalledMagpie? {
        if (!file.isFile || !file.canExecute() || file.length() <= 0L) return null
        return runCatching { InstalledMagpie(file, file.length(), sha256Hex(file)) }.getOrNull()
    }

    /** 设置页启动后台检查/安装/更新；不自动调用，只由用户主动操作触发。 */
    fun install(ctx: Context, release: MagpieRelease, onLog: (String) -> Unit = {}, onProgress: (Long, Long) -> Unit = { _, _ -> }): MagpieInstallResult {
        try {
            if (!OptionalEnvironment.supportsAbi(Build.SUPPORTED_ABIS.toList())) {
                val msg = "当前设备不是 Android arm64，不支持官方 Magpie CLI"
                onLog(msg)
                return MagpieInstallResult(PreinstallStatus.FAILED, msg, inspectInstalled(ctx))
            }
            if (!MagpieUrlPolicy.isAllowedDownloadUrl(release.assetUrl)) {
                val msg = "下载地址不是受信任的官方 HTTPS 地址，已中止"
                onLog(msg)
                return MagpieInstallResult(PreinstallStatus.FAILED, msg, inspectInstalled(ctx))
            }
            val current = inspectInstalled(ctx)
            if (isLatest(current, release)) {
                val msg = "已是最新 ${release.tag}，未重复下载或改写本地文件"
                onLog(msg)
                return MagpieInstallResult(PreinstallStatus.ALREADY_PRESENT, msg, current)
            }
            return MagpieOnlineClient.withDownload(release) { input ->
                installFromStream(binDir(ctx), release, input, onLog, onProgress)
            }
        } catch (t: Throwable) {
            val msg = MagpieOnlineClient.describeError(t)
            onLog(msg)
            return MagpieInstallResult(PreinstallStatus.FAILED, "在线操作未完成：$msg", inspectInstalled(ctx))
        }
    }

    /**
     * 纯文件安装核心（接收已打开的下载流便于本地测试）。先清理陈旧临时文件；若目标可执行且字节/
     * SHA-256 已等于最新版则直接返回 ALREADY_PRESENT，不读输入流（已是最新不重复下载/改写）。
     */
    internal fun installFromStream(
        binDir: File,
        release: MagpieRelease,
        input: InputStream,
        onLog: (String) -> Unit = {},
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): MagpieInstallResult {
        val dest = File(binDir, EXECUTABLE_NAME)
        val part = File(binDir, PART_NAME)
        val backup = File(binDir, BACKUP_NAME)
        val existedBefore = dest.isFile && dest.canExecute()
        try {
            if (!binDir.isDirectory && !binDir.mkdirs()) throw IOException("磁盘目录不可写，无法安装")
            recoverStale(dest, part, backup, onLog)
            val current = inspectBinary(dest)
            if (isLatest(current, release)) {
                val msg = "已是最新 ${release.tag}，未重复下载或改写本地文件"
                onLog(msg)
                return MagpieInstallResult(PreinstallStatus.ALREADY_PRESENT, msg, current)
            }
        } catch (t: Throwable) {
            val msg = MagpieOnlineClient.describeError(t)
            onLog(msg)
            return MagpieInstallResult(PreinstallStatus.FAILED, msg, inspectBinary(dest))
        }
        var movedOld = false
        var placedNew = false
        try {
            FileOutputStream(part).use { out ->
                var total = 0L
                var lastProgress = 0L
                while (true) {
                    val n = input.read(BUFFER)
                    if (n < 0) break
                    if (n == 0) continue
                    if (total + n > release.sizeBytes) throw IOException("下载内容超过 Release 声明大小，已中止")
                    out.write(BUFFER, 0, n)
                    total += n
                    if (total - lastProgress >= PROGRESS_STEP || total == release.sizeBytes) {
                        lastProgress = total
                        onProgress(total, release.sizeBytes)
                    }
                }
                out.flush()
                out.fd.sync()
            }
            if (part.length() != release.sizeBytes) throw IOException("下载长度与 Release 元数据不一致，已中止")
            val actual = sha256Hex(part)
            if (!actual.equals(release.sha256, ignoreCase = true)) throw IOException("SHA-256 校验不一致，已拒绝替换")
            if (!part.setExecutable(true, false) || !part.canExecute()) throw IOException("无法设置可执行权限，已拒绝替换")
            if (dest.exists()) {
                if (backup.exists() && !backup.delete()) throw IOException("旧版备份残留无法清理，已中止更新")
                if (!dest.renameTo(backup)) throw IOException("无法保留旧版，已中止更新")
                movedOld = true
            }
            if (!part.renameTo(dest)) throw IOException("无法写入新版 Magpie，正在恢复旧版")
            placedNew = true
            if (!dest.canExecute() && !dest.setExecutable(true, false)) throw IOException("新版可执行权限设置失败，正在恢复旧版")
            if (backup.exists() && !backup.delete()) onLog("提示：旧版备份暂未清理，请稍后重试或检查磁盘")
            val installed = inspectBinary(dest)
            val msg = when {
                existedBefore -> "已在线更新至 ${release.tag}，已通过大小与 SHA-256 校验；正在运行的旧进程退出或下一次启动配置服务后使用新版"
                else -> "已在线安装 ${release.tag}，已通过大小与 SHA-256 校验"
            }
            onLog(if (existedBefore) "更新成功：${release.tag}" else "安装成功：${release.tag}")
            return MagpieInstallResult(PreinstallStatus.INSTALLED, msg, installed)
        } catch (t: Throwable) {
            val reason = MagpieOnlineClient.describeError(t)
            runCatching { if (part.exists()) part.delete() }
            if (placedNew) runCatching { if (dest.exists()) dest.delete() }
            if (movedOld && backup.exists()) {
                if (!backup.renameTo(dest)) onLog("旧版恢复失败，请保留应用数据并重试")
            }
            val tail = if (existedBefore) "已保留原版本" else "未写入可执行文件"
            val msg = "$tail：$reason"
            onLog(msg)
            return MagpieInstallResult(PreinstallStatus.FAILED, msg, inspectBinary(dest))
        }
    }

    /** 清理上次中断的半成品；若目标丢失但有旧版备份则先恢复，避免升级失败把旧版也丢掉。 */
    private fun recoverStale(dest: File, part: File, backup: File, onLog: (String) -> Unit) {
        if (part.exists() && !part.delete()) throw IOException("临时下载文件无法清理，请检查磁盘")
        if (backup.exists()) {
            if (!dest.exists()) {
                if (!backup.renameTo(dest)) throw IOException("旧版备份无法恢复，请检查磁盘")
                onLog("已恢复上次未完成更新的原版本")
            } else if (!backup.delete()) {
                throw IOException("旧版备份残留无法清理，请检查磁盘")
            }
        }
    }

    internal fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
    }
}
