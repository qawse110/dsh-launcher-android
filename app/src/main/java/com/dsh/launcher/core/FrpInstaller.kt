package com.dsh.launcher.core

import android.content.Context
import android.os.Build
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 用户主动触发的官方 frpc 在线安装；校验官方归档哈希后才提取单个静态 arm64 可执行文件。 */
object FrpInstaller {
    data class InstalledFrp(val binary: File, val version: String, val sizeBytes: Long, val sha256: String)
    enum class Status { INSTALLED, ALREADY_PRESENT, FAILED }
    data class Result(val status: Status, val message: String, val installed: InstalledFrp?)
    private const val PREFIX = "frp_0.72.1_linux_arm64/"
    private const val MAX_EXTRACT = 64L * 1024L * 1024L
    private const val MAX_LICENSE = 1024L * 1024L
    private val BUFFER = ByteArray(64 * 1024)
    @Volatile private var activeCall: Call? = null

    fun supportsAbi(abis: List<String> = Build.SUPPORTED_ABIS.toList()): Boolean = abis.any { it == "arm64-v8a" }

    fun metaFile(ctx: Context): File = File(FrpPrefs.rootDir(ctx), "installed.properties")
    fun licenseFile(ctx: Context): File = File(FrpPrefs.rootDir(ctx), "LICENSE-frp.txt")
    fun target(ctx: Context): File = File(FrpPrefs.binDir(ctx), "frpc")

    fun inspectInstalled(ctx: Context): InstalledFrp? {
        val binary = target(ctx)
        if (!binary.isFile || !binary.canExecute() || binary.length() <= 0L) return null
        val props = java.util.Properties()
        val meta = metaFile(ctx)
        if (!meta.isFile) return null
        try { FileInputStream(meta).use { props.load(it) } } catch (_: Throwable) { return null }
        val version = props.getProperty("version") ?: return null
        val size = props.getProperty("size")?.toLongOrNull() ?: return null
        val sha = props.getProperty("sha256") ?: return null
        if (size != binary.length() || sha.length != 64) return null
        return InstalledFrp(binary, version, size, sha)
    }

    fun isLatest(installed: InstalledFrp?): Boolean = installed != null && installed.version == FrpConfig.VERSION

    fun cancelDownload() { runCatching { activeCall?.cancel() } }

    private fun allowedHost(host: String): Boolean = host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com")
    private class RedirectGuard : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val url = req.url
            if (url.scheme != "https" || !allowedHost(url.host)) throw IOException("下载被重定向到不受信任的地址，已中止")
            return chain.proceed(req)
        }
    }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor(RedirectGuard())
        .build()

    fun install(ctx: Context, onProgress: (Long, Long) -> Unit = { _, _ -> }, onLog: (String) -> Unit = {}): Result {
        val current = inspectInstalled(ctx)
        if (!supportsAbi()) {
            val m = "当前设备不是 arm64-v8a，不支持官方 Linux arm64 frpc"
            onLog(m); return Result(Status.FAILED, m, current)
        }
        if (isLatest(current)) {
            val m = "已安装官方 frpc v" + FrpConfig.VERSION + "，未重复下载"
            onLog(m); return Result(Status.ALREADY_PRESENT, m, current)
        }
        val req = Request.Builder().url(FrpConfig.RELEASE_URL)
            .header("Accept", "application/octet-stream")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "DSH-Launcher-Android")
            .get().build()
        val call = client.newCall(req)
        activeCall = call
        try {
            call.execute().use { response: Response ->
                if (response.code !in 200..299) throw IOException("官方 frpc 下载失败（HTTP " + response.code + "），请稍后重试")
                val body = response.body ?: throw IOException("官方 frpc 下载响应为空")
                val declared = body.contentLength()
                if (declared >= 0L && declared != FrpConfig.ARCHIVE_SIZE) throw IOException("官方 frpc 下载长度与 Release 不一致，已中止")
                body.byteStream().use { input -> return installFromArchive(ctx, input, onProgress, onLog) }
            }
        } catch (t: Throwable) {
            runCatching { File(FrpPrefs.rootDir(ctx), ".frp.archive.part").delete() }
            val msg = describe(t)
            onLog(msg)
            return Result(Status.FAILED, msg, inspectInstalled(ctx))
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private fun describe(t: Throwable): String {
        if (t is java.net.SocketTimeoutException) return "连接官方 GitHub Release 超时，请检查网络后重试"
        if (t is java.net.UnknownHostException) return "无法连接官方 GitHub Release，请检查网络后重试"
        if (t is java.io.IOException && t.message?.contains("Canceled") == true) return "下载已取消"
        val m = t.message.orEmpty()
        val safe = listOf("下载", "官方", "校验", "归档", "SHA-256", "unsupported", "磁盘", "临时", "新版", "旧版", "frpc")
        if (m.length in 1..180 && safe.any { m.startsWith(it) } && !m.contains("://")) return m
        if (t is IOException) return "网络连接中断或官方响应异常，请稍后重试"
        return "在线操作失败：" + (m.take(120).ifBlank { t.javaClass.simpleName })
    }

    /** 接收已验证 HTTPS 主机返回的归档流；边写临时文件边计长/哈希，再解包到 staging，失败保留旧版。 */
    internal fun installFromArchive(ctx: Context, input: InputStream, onProgress: (Long, Long) -> Unit = { _, _ -> }, onLog: (String) -> Unit = {}): Result =
        installArchive(ctx, input, FrpConfig.ARCHIVE_SHA256, FrpConfig.ARCHIVE_SIZE, FrpConfig.VERSION, onProgress, onLog)

    internal fun installArchiveForTest(ctx: Context, input: InputStream, expectedSha256: String, expectedSize: Long, version: String = FrpConfig.VERSION, onProgress: (Long, Long) -> Unit = { _, _ -> }, onLog: (String) -> Unit = {}): Result =
        installArchive(ctx, input, expectedSha256, expectedSize, version, onProgress, onLog)

    private fun installArchive(ctx: Context, input: InputStream, expectedSha256: String, expectedSize: Long, version: String, onProgress: (Long, Long) -> Unit, onLog: (String) -> Unit): Result {
        val root = FrpPrefs.rootDir(ctx)
        if (!root.isDirectory && !root.mkdirs()) return Result(Status.FAILED, "磁盘目录不可写，无法安装 frpc", inspectInstalled(ctx))
        val archive = File(root, ".frp.archive.part")
        val stage = File(root, ".frp.stage")
        runCatching { stage.deleteRecursively() }
        val existed = inspectInstalled(ctx)
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var lastProgress = 0L
            FileOutputStream(archive).use { out ->
                while (true) {
                    val n = input.read(BUFFER)
                    if (n < 0) break
                    if (n == 0) continue
                    total += n
                    if (total > expectedSize) throw IOException("官方 frpc 归档超过声明大小，已中止")
                    out.write(BUFFER, 0, n); md.update(BUFFER, 0, n)
                    if (total - lastProgress >= 256L * 1024L || total == expectedSize) { lastProgress = total; onProgress(total, expectedSize) }
                }
                out.flush(); out.fd.sync()
            }
            if (total != expectedSize) throw IOException("官方 frpc 归档长度不一致，已中止")
            val actual = md.digest().joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
            if (!actual.equals(expectedSha256, ignoreCase = true)) throw IOException("官方 frpc 归档 SHA-256 校验不一致，已拒绝安装")
            if (!stage.mkdirs()) throw IOException("无法创建临时解包目录")
            var gotExe = false; var gotLicense = false; var exeBytes = 0L; var licBytes = 0L
            GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive))).use { gz ->
                TarArchiveInputStream(gz).use { tar ->
                    var e: TarArchiveEntry? = tar.nextEntry
                    while (e != null) {
                        val name = e.name.removePrefix("./")
                        if (name.startsWith("/") || name.contains("..")) throw IOException("归档包含不安全路径，已中止")
                        val isExe = name == PREFIX + "frpc"
                        val isLicense = name == PREFIX + "LICENSE"
                        if (isExe || isLicense) {
                            if (!e.isFile || e.isSymbolicLink || e.isLink) throw IOException("归档条目类型异常，已中止")
                            val limit = if (isExe) MAX_EXTRACT else MAX_LICENSE
                            if (e.size > limit) throw IOException("归档条目过大，已中止")
                            val outFile = File(stage, if (isExe) "frpc" else "LICENSE")
                            var count = 0L
                            FileOutputStream(outFile).use { out ->
                                while (true) {
                                    val n = tar.read(BUFFER)
                                    if (n < 0) break
                                    count += n
                                    if (count > limit) throw IOException("归档条目实际内容过大，已中止")
                                    out.write(BUFFER, 0, n)
                                }
                                out.flush(); out.fd.sync()
                            }
                            if (isExe) { gotExe = true; exeBytes = count } else { gotLicense = true; licBytes = count }
                        }
                        e = tar.nextEntry
                    }
                }
            }
            if (!gotExe || !gotLicense || exeBytes <= 0L || licBytes <= 0L) throw IOException("官方归档缺少 frpc 或 LICENSE，已中止")
            val stagedExe = File(stage, "frpc")
            checkElfArm64(stagedExe)
            val exeSha = MagpieInstaller.sha256Hex(stagedExe)
            val binDir = FrpPrefs.binDir(ctx)
            if (!binDir.isDirectory && !binDir.mkdirs()) throw IOException("无法创建 frpc 安装目录")
            val dest = target(ctx); val backup = File(binDir, ".frpc.previous")
            if (backup.exists()) backup.delete()
            var movedOld = false
            if (dest.exists()) { if (!dest.renameTo(backup)) throw IOException("无法保留旧版 frpc"); movedOld = true }
            stagedExe.setReadable(false, false); stagedExe.setReadable(true, false)
            stagedExe.setWritable(false, false); stagedExe.setExecutable(false, false); stagedExe.setExecutable(true, false)
            if (!stagedExe.canExecute()) throw IOException("无法设置 frpc 可执行权限")
            if (!stagedExe.renameTo(dest)) {
                if (movedOld && backup.exists()) backup.renameTo(dest)
                throw IOException("无法写入新版 frpc，已保留旧版")
            }
            dest.setReadable(true, false); dest.setWritable(false, false); dest.setExecutable(true, false)
            File(stage, "LICENSE").copyTo(licenseFile(ctx), overwrite = true)
            licenseFile(ctx).setWritable(false, false)
            val installed = InstalledFrp(dest, version, exeBytes, exeSha)
            val props = java.util.Properties()
            props.setProperty("version", version); props.setProperty("size", exeBytes.toString()); props.setProperty("sha256", exeSha)
            FileOutputStream(metaFile(ctx)).use { out -> props.store(out, "frpc official archive verified") }
            backup.delete()
            archive.delete(); stage.deleteRecursively()
            val msg = "已在线安装官方 frpc v" + version + "（归档 SHA-256 已校验；" + exeBytes + " 字节）"
            onLog(msg)
            return Result(Status.INSTALLED, msg, inspectInstalled(ctx) ?: installed)
        } catch (t: Throwable) {
            runCatching { archive.delete() }
            runCatching { stage.deleteRecursively() }
            val msg = describe(t)
            onLog(msg)
            return Result(Status.FAILED, msg, existed ?: inspectInstalled(ctx))
        }
    }

    private fun checkElfArm64(f: File) {
        val h = ByteArray(20)
        FileInputStream(f).use { input ->
            var off = 0
            while (off < h.size) { val n = input.read(h, off, h.size - off); if (n < 0) break; off += n }
        }
        val ok = h[0].toInt() == 0x7f && h[1].toInt() == 0x45 && h[2].toInt() == 0x4c && h[3].toInt() == 0x46 && h[4].toInt() == 2 && h[5].toInt() == 1 && (h[18].toInt() and 0xff) == 0xb7 && (h[19].toInt() and 0xff) == 0x00
        if (!ok) throw IOException("frpc 不是 ELF64 little-endian aarch64 可执行文件，已拒绝安装")
    }
}
