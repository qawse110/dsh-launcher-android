package com.dsh.launcher.core

import android.content.Context
import android.os.Build
import java.io.File
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * APK 内置资产同步统一工具。
 *
 * 背景：prebuilt.tgz（约 30MB）等资产在「一键安装 / 重新装配」路径上被反复从
 * assets 拷贝到 files，设备端 flash IO 较慢，冗余拷贝拖慢安装。
 *
 * 规则：assets 只随 APK 版本变化。把「当前 APK 版本已同步过」写入 marker 文件，
 * 后续触发安装/装配时先看 marker 与目标文件是否都存在，避免重复拷贝。
 */
object AssetSync {

    fun apkVersion(context: Context): Long = try {
        if (Build.VERSION.SDK_INT >= 28) {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionCode.toLong()
        }
    } catch (t: Throwable) {
        AppLog.e("AssetSync", "getPackageInfo failed: " + (t.message ?: t.toString()))
        0L
    }

    /**
     * marker 值为 "apk:<version>#<APK 源资产指纹>"。
     *
     * 必须校验「当前 APK 的资产」而不是只校验旧目标：本地 debug 重建、同 versionCode
     * 换包时目标未变，旧实现会把旧文件误判为已同步，重新装配继续使用旧插件归档。
     * 同时比对目标内容，发现目标被截断/篡改时也会重拷。旧格式 marker（无指纹或旧
     * 目标指纹）自然失配，升级为源指纹格式。
     */
    fun isSynced(ctx: Context, key: String, assetName: String, target: File, apkVersion: Long): Boolean {
        if (apkVersion <= 0L || !target.exists()) return false
        val marker = MarkerStore.get(ctx, key) ?: return false
        val fp = assetFingerprint(ctx, assetName) ?: return false
        if (marker != "apk:$apkVersion#$fp") return false
        return fingerprintOf(target) == fp
    }

    /** 拷贝成功后记录当前 APK 源资产的内容指纹。 */
    fun markSynced(ctx: Context, key: String, assetName: String, apkVersion: Long): Boolean {
        val fp = assetFingerprint(ctx, assetName) ?: return false
        MarkerStore.put(ctx, key, "apk:$apkVersion#$fp")
        return true
    }

    /**
     * 轻量内容指纹：文件 = 长度 + 头 64KB CRC32；目录 = 递归各文件（相对路径+长度+头 CRC）
     * 的聚合 CRC。APK 源与磁盘目标使用同一算法，因而可双向确认；只读头 64KB 参与 CRC，
     * 流仍需读到末尾以获得精确长度，仅在安装/重新装配路径调用（非每帧）。
     */
    private fun fingerprintOf(target: File): String = try {
        val crc = java.util.zip.CRC32()
        if (target.isDirectory) {
            target.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(target).path }
                .forEach { f ->
                    val rel = f.relativeTo(target).path.replace(File.separatorChar, '/')
                    crc.update(rel.toByteArray())
                    updateCrcWithHead(crc, f)
                }
        } else {
            updateCrcWithHead(crc, target)
        }
        java.lang.Long.toHexString(crc.value)
    } catch (t: Throwable) {
        "err"
    }

    private fun updateCrcWithHead(crc: java.util.zip.CRC32, f: File) {
        crc.update(f.length().toString().toByteArray())
        if (f.length() <= 0L) return
        java.io.FileInputStream(f).use { input ->
            val buf = ByteArray(64 * 1024)
            val n = input.read(buf)
            if (n > 0) crc.update(buf, 0, n)
        }
    }

    private fun assetFingerprint(ctx: Context, assetName: String): String? = try {
        val crc = java.util.zip.CRC32()
        updateAssetCrc(ctx, crc, assetName, "")
        java.lang.Long.toHexString(crc.value)
    } catch (t: Throwable) {
        AppLog.e("AssetSync", "fingerprint asset $assetName failed: ${t.message}")
        null
    }

    /** AssetManager.list 对文件返回空数组；递归顺序排序，与目标目录指纹规范化一致。 */
    private fun updateAssetCrc(ctx: Context, crc: java.util.zip.CRC32, assetPath: String, relPath: String) {
        val children = ctx.assets.list(assetPath)?.sorted().orEmpty()
        if (children.isNotEmpty()) {
            for (name in children) {
                val childPath = "$assetPath/$name"
                val childRel = if (relPath.isEmpty()) name else "$relPath/$name"
                updateAssetCrc(ctx, crc, childPath, childRel)
            }
            return
        }
        if (relPath.isNotEmpty()) crc.update(relPath.toByteArray())
        ctx.assets.open(assetPath).use { input -> updateCrcWithAssetStream(crc, input) }
    }

    private fun updateCrcWithAssetStream(crc: java.util.zip.CRC32, input: java.io.InputStream) {
        val buf = ByteArray(64 * 1024)
        val head = ByteArray(64 * 1024)
        var headLen = 0
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (total < head.size.toLong()) {
                val take = minOf(n, head.size - headLen)
                if (take > 0) {
                    System.arraycopy(buf, 0, head, headLen, take)
                    headLen += take
                }
            }
            total += n.toLong()
        }
        crc.update(total.toString().toByteArray())
        if (headLen > 0) crc.update(head, 0, headLen)
    }

    fun copyAsset(context: Context, assetName: String, dest: File): Boolean = try {
        context.assets.open(assetName).use { input ->
            dest.parentFile?.mkdirs()
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        true
    } catch (t: Throwable) {
        AppLog.e("AssetSync", "copyAsset $assetName -> ${dest.absolutePath} failed: ${t.message}")
        false
    }

    /** 递归复制 assets 目录到 files；返回 false 表示 assetPath 不存在。 */
    fun copyAssetDir(context: Context, assetPath: String, dest: File, clearFirst: Boolean): Boolean {
        if (context.assets.list(assetPath) == null) return false
        if (clearFirst) {
            runCatching { dest.deleteRecursively() }
        }
        copyDirRecursive(context, assetPath, dest)
        return true
    }

    /**
     * 目录判定：AssetManager.list() 对「文件」返回的是空数组（非 null）！
     * 曾经用 `!= null` 判断导致所有文件被当成目录、只建空壳不拷内容，
     * dsh-status-bridge 插件因此变成空壳、悬浮窗链路整体失效。
     */
    private fun isAssetDir(context: Context, assetPath: String): Boolean =
        try {
            context.assets.list(assetPath)?.isNotEmpty() == true
        } catch (_: Throwable) {
            false
        }

    /** 返回成功拷贝的文件数（目录本身不计）。 */
    private fun copyDirRecursive(context: Context, assetPath: String, dest: File): Int {
        val children = context.assets.list(assetPath) ?: return 0
        dest.mkdirs()
        var copied = 0
        for (name in children) {
            val childAsset = "$assetPath/$name"
            val childDest = File(dest, name)
            copied += if (isAssetDir(context, childAsset)) {
                copyDirRecursive(context, childAsset, childDest)
            } else {
                try {
                    childDest.parentFile?.mkdirs()
                    context.assets.open(childAsset).use { input ->
                        childDest.outputStream().use { output -> input.copyTo(output) }
                    }
                    1
                } catch (t: Throwable) {
                    // assets 里的空目录会走到这里（open 失败）：静默跳过
                    AppLog.i("AssetSync", "copy $childAsset failed: ${t.message}")
                    0
                }
            }
        }
        return copied
    }
}
