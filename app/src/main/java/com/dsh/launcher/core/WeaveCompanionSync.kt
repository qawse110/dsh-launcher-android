package com.dsh.launcher.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 维护 Weave 与本地保护插件的配对关系。所有变更串行化；只读写 profile 的 package.json。
 *
 * 调用方只提供官方 dsh plugin CLI 执行器，因此单测可注入假实现，真机沿用各入口已有的
 * Node/Termux 执行环境。本类不修改上游包、不改 profile/cordis.patch.yml。
 */
object WeaveCompanionSync {
    private const val MARKER_KEY = "weave-compaction-guard"
    private val lock = Any()

    data class Outcome(val ok: Boolean, val changed: Boolean, val detail: String)

    /** 仅复制/更新本地保护插件文件；返回目录是否可用。 */
    internal fun syncCompanionAssets(ctx: Context, dest: File, say: (String) -> Unit): Boolean {
        val apk = AssetSync.apkVersion(ctx)
        if (AssetSync.isSynced(ctx, MARKER_KEY, WeaveCompanionPolicy.COMPANION_ASSET_PATH, dest, apk)) return true
        val parent = dest.parentFile ?: return false
        parent.mkdirs()
        val tmp = File(parent, ".${dest.name}.guard-tmp")
        tmp.deleteRecursively()
        if (!AssetSync.copyAssetDir(ctx, WeaveCompanionPolicy.COMPANION_ASSET_PATH, tmp, clearFirst = true)) {
            say("WARN APK 内缺少保护插件源，保留现有副本")
            tmp.deleteRecursively()
            return File(dest, "package.json").isFile
        }
        if (!File(tmp, "package.json").isFile) {
            say("WARN 保护插件源不完整，保留现有副本")
            tmp.deleteRecursively()
            return File(dest, "package.json").isFile
        }
        val backup = File(parent, ".${dest.name}.guard-old")
        backup.deleteRecursively()
        if (dest.exists() && !dest.renameTo(backup)) {
            say("WARN 无法替换旧保护插件目录，继续使用旧副本")
            tmp.deleteRecursively()
            return File(dest, "package.json").isFile
        }
        if (!tmp.renameTo(dest)) {
            val copied = runCatching { tmp.copyRecursively(dest, overwrite = true); tmp.deleteRecursively(); true }.getOrDefault(false)
            if (!copied) {
                backup.renameTo(dest)
                say("WARN 保护插件副本写入失败，已恢复旧副本")
                return File(dest, "package.json").isFile
            }
        }
        backup.deleteRecursively()
        AssetSync.markSynced(ctx, MARKER_KEY, WeaveCompanionPolicy.COMPANION_ASSET_PATH, apk)
        return File(dest, "package.json").isFile
    }

    private fun readProfile(file: File): JSONObject? = runCatching {
        if (file.isFile) JSONObject(file.readText()) else null
    }.getOrNull()

    private fun snapshot(obj: JSONObject): WeaveCompanionPolicy.Snapshot {
        val deps = obj.optJSONObject("dependencies")?.keys()?.asSequence()?.toList() ?: emptyList()
        val arr = obj.optJSONObject("dsh")?.optJSONObject("profile")?.optJSONArray("bundles")
        val bundles = ArrayList<String>()
        if (arr != null) for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotBlank()) bundles.add(s)
        }
        return WeaveCompanionPolicy.Snapshot(deps, bundles)
    }

    /** 原子改写 profile 包清单的 bundles（必要时摘除 companion 依赖）；失败不改动原文件。 */
    private fun writeBundles(
        file: File,
        obj: JSONObject,
        bundles: List<String>,
        removeCompanionDependency: Boolean,
        say: (String) -> Unit,
    ): Boolean = runCatching {
        val profile = obj.getJSONObject("dsh").getJSONObject("profile")
        val arr = JSONArray()
        for (b in bundles) arr.put(b)
        profile.put("bundles", arr)
        if (removeCompanionDependency) obj.optJSONObject("dependencies")?.remove(WeaveCompanionPolicy.COMPANION_PACKAGE)
        val text = obj.toString(2) + "\n"
        val tmp = File(file.parentFile, file.name + ".weave-guard.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            // 极少数文件系统不支持 rename 覆盖：退回写回原文件。
            file.writeText(text)
            tmp.delete()
        }
        true
    }.onFailure { AppLog.i("WeaveCompanionSync", "写 profile 失败: ${it.message}") }.getOrDefault(false)

    private fun runCli(runPlugin: (List<String>, String) -> Int, args: List<String>, label: String, say: (String) -> Unit): Int {
        return runCatching { runPlugin(args, label) }.onFailure { say("WARN $label 异常: ${it.message}") }.getOrDefault(-1)
    }

    /**
     * 对账 profile 与 Weave：Weave 在则装配 companion 并排到最后；Weave 不在则清理残留。
     * @param runPlugin 接收 dsh plugin 的参数列表（不含 plugin --profile web 前缀）与标签，返回退出码。
     */
    fun reconcile(
        ctx: Context,
        profileFile: File = File(ctx.filesDir, ".dsh/profiles/web/package.json"),
        companionDir: File = File(ctx.filesDir, "plugins/${WeaveCompanionPolicy.COMPANION_DIR}"),
        runPlugin: (List<String>, String) -> Int,
        log: (String) -> Unit = { AppLog.i("WeaveCompanionSync", it) },
    ): Outcome = synchronized(lock) {
        val pkg = WeaveCompanionPolicy.COMPANION_PACKAGE
        fun say(msg: String) { log("[weave-guard] $msg"); AppLog.i("WeaveCompanionSync", msg) }
        var changed = false
        val obj0 = readProfile(profileFile)
        if (obj0 == null) {
            say("WARN profile/package.json 不存在或无法解析，跳过配套插件对账")
            return@synchronized Outcome(false, false, "no-profile")
        }
        val first = snapshot(obj0)
        val d = WeaveCompanionPolicy.decide(first)

        if (!d.weavePresent) {
            if (!d.removeCompanion) return@synchronized Outcome(true, false, "inactive")
            say("Weave 未安装，清理残留配套保护插件…")
            val code = runCli(runPlugin, listOf("remove", pkg), "移除 Weave 配套保护插件", ::say)
            changed = true
            var obj = readProfile(profileFile)
            var snap = obj?.let(::snapshot) ?: first
            if (snap.bundles.contains(pkg) || snap.dependencies.contains(pkg)) {
                // CLI 失败或半移除时，至少从 DSH 读取的 bundles/dependencies 摘掉，避免 flash 行等待缺失服务。
                say("官方 CLI 未能完全移除(exits=$code)，从 profile 清单摘除保护插件…")
                if (obj != null) {
                    val next = WeaveCompanionPolicy.bundlesWithoutCompanion(snap.bundles)
                    if (writeBundles(profileFile, obj, next, removeCompanionDependency = true, say = ::say)) {
                        changed = true
                        snap = WeaveCompanionPolicy.Snapshot(snap.dependencies.filterNot { it == pkg }, next)
                    }
                }
            }
            obj = readProfile(profileFile)
            val finalSnap = obj?.let(::snapshot) ?: snap
            val healthy = !finalSnap.bundles.contains(pkg) && !finalSnap.dependencies.contains(pkg)
            if (healthy && code == 0) {
                // 官方移除成功：一并删除 app 自有的本地副本，避免留下无用插件目录。
                val removedDir = runCatching { companionDir.deleteRecursively() }.getOrDefault(false)
                say(if (removedDir) "本地保护插件副本已移除" else "WARN 本地保护插件副本未能删除")
            }
            say(if (healthy) "Weave 不在 profile，配套保护插件已清理" else "WARN 配套保护插件仍残留，稍后重试")
            return@synchronized Outcome(healthy, changed, if (healthy) "removed" else "remove-incomplete")
        }

        if (!syncCompanionAssets(ctx, companionDir, ::say)) {
            say("WARN 保护插件副本不可用，暂不装配（不影响 Weave 本体）")
            return@synchronized Outcome(false, changed, "asset-missing")
        }
        if (d.installCompanion) {
            say("检测到 dsh-compaction-weave，装配 Weave 压缩偏好保护插件…")
            val code = runCli(runPlugin, listOf("add", companionDir.absolutePath), "装配 Weave 压缩偏好保护插件", ::say)
            changed = true
            if (code != 0) say("WARN 配套插件装配 exit=$code，保留现状并稍后重试")
        }

        var obj = readProfile(profileFile)
        var snap = obj?.let(::snapshot) ?: first
        var plan = WeaveCompanionPolicy.decide(snap)
        if (plan.weavePresent && plan.companionInBundles && plan.reorderCompanion && obj != null) {
            val desired = WeaveCompanionPolicy.canonicalBundles(snap.bundles)
            if (writeBundles(profileFile, obj, desired, removeCompanionDependency = false, say = ::say)) {
                changed = true
                snap = snap.copy(bundles = desired)
                plan = WeaveCompanionPolicy.decide(snap)
            } else {
                say("WARN 无法重排 bundles，保留原顺序稍后重试")
            }
        }
        if (plan.healthy) {
            val flashNote = if (plan.flashPresent) "flash 预设的压缩偏好改写由保护插件屏蔽" else "flash 预设尚未安装，保护插件保持待命"
            say("配套保护插件就绪（bundles 最后；$flashNote）")
            Outcome(true, changed, "ready")
        } else {
            say("WARN 配套保护插件未就绪（依赖=${plan.companionInDependencies}, bundles=${plan.companionInBundles}, 需重排=${plan.reorderCompanion}），稍后重试")
            Outcome(false, changed, "incomplete")
        }
    }
}
