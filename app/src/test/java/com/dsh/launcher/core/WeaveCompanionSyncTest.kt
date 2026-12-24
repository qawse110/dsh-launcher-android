package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** 配套插件对账：fake CLI 驱动 profile 读写，真实 APK assets 同步到临时目录。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WeaveCompanionSyncTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val pkg = WeaveCompanionPolicy.COMPANION_PACKAGE
    private lateinit var root: File
    private lateinit var profile: File
    private lateinit var companionDir: File

    @Before fun setUp() {
        MarkerStore.resetForTest()
        root = Files.createTempDirectory("weave-guard-test").toFile()
        profile = File(root, "profile/package.json").apply { parentFile.mkdirs() }
        companionDir = File(root, "plugins/dsh-weave-compaction-guard")
    }

    @After fun tearDown() {
        root.deleteRecursively()
        MarkerStore.resetForTest()
    }

    private fun writeProfile(
        dependencies: List<String>,
        bundles: List<String>,
    ) {
        val obj = JSONObject()
        obj.put("name", "dsh-profile-web")
        obj.put("private", true)
        val deps = JSONObject()
        for (d in dependencies) deps.put(d, "link:/data/user/0/com.dsh.launcher/files/plugins/${d.substringAfter("/")}")
        obj.put("dependencies", deps)
        val profileObj = JSONObject()
        val arr = JSONArray()
        for (b in bundles) arr.put(b)
        profileObj.put("bundles", arr)
        obj.put("dsh", JSONObject().put("profile", profileObj))
        profile.writeText(obj.toString(2) + "\n")
    }

    private fun readProfile(): JSONObject = JSONObject(profile.readText())
    private fun bundlesOf(): List<String> {
        val arr = readProfile().getJSONObject("dsh").getJSONObject("profile").getJSONArray("bundles")
        return (0 until arr.length()).map { arr.getString(it) }
    }
    private fun depsOf(): List<String> = readProfile().getJSONObject("dependencies").keys().asSequence().toList()

    private class FakeCli(val ctx: Context, val profile: File, val pkg: String) {
        val calls = ArrayList<List<String>>()
        var addExit = 0
        var removeExit = 0
        fun run(args: List<String>, label: String): Int {
            calls.add(args.toList())
            val obj = JSONObject(profile.readText())
            val deps = obj.getJSONObject("dependencies")
            val bundles = obj.getJSONObject("dsh").getJSONObject("profile").getJSONArray("bundles")
            val list = (0 until bundles.length()).map { bundles.getString(it) }.toMutableList()
            if (args.first() == "add") {
                if (addExit != 0) return addExit
                if (!deps.has(pkg)) deps.put(pkg, "link:" + args[1])
                if (pkg !in list) list.add(pkg)
            } else if (args.first() == "remove") {
                if (removeExit != 0) return removeExit
                deps.remove(pkg)
                list.removeAll { it == pkg }
            }
            val arr = JSONArray()
            for (b in list) arr.put(b)
            obj.getJSONObject("dsh").getJSONObject("profile").put("bundles", arr)
            profile.writeText(obj.toString(2) + "\n")
            return 0
        }
    }

    @Test fun `检测到 Weave 时安装 companion 同步真实资产并排在最后`() {
        writeProfile(listOf("dsh-compaction-weave", "dsh-flash-presets"), listOf("dsh-compaction-weave", "dsh-flash-presets"))
        val cli = FakeCli(ctx, profile, pkg)
        val logs = ArrayList<String>()
        val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, { logs.add(it) })
        assertTrue(out.ok)
        assertTrue(out.changed)
        assertEquals(listOf("add"), cli.calls.map { it.first() })
        assertEquals(pkg, bundlesOf().last())
        assertTrue(depsOf().contains(pkg))
        assertTrue(File(companionDir, "package.json").isFile)
        assertTrue(File(companionDir, "cordis.patch.yml").isFile)
        assertTrue(File(companionDir, "lib/index.js").isFile)
        assertTrue(logs.any { it.contains("compactionWeaveGate") || it.contains("就绪") })
    }

    @Test fun `已装配但不在最后时只重排并保持依赖与其它配置不变`() {
        writeProfile(listOf("dsh-compaction-weave", "dsh-flash-presets", pkg), listOf(pkg, "dsh-compaction-weave", "dsh-web-mobile", "dsh-flash-presets"))
        val beforeObj = readProfile()
        val cli = FakeCli(ctx, profile, pkg)
        val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, {})
        assertTrue(out.ok)
        assertTrue(cli.calls.isEmpty())
        assertEquals(listOf("dsh-compaction-weave", "dsh-web-mobile", "dsh-flash-presets", pkg), bundlesOf())
        assertEquals(beforeObj.getJSONObject("dependencies").toString(), readProfile().getJSONObject("dependencies").toString())
        assertEquals("dsh-profile-web", readProfile().getString("name"))
    }

    @Test fun `Weave 被移除时清理 companion 并保留 flash 预设`() {
        writeProfile(listOf("dsh-flash-presets", pkg), listOf("dsh-flash-presets", pkg))
        File(companionDir, "lib").mkdirs()
        File(companionDir, "package.json").writeText("{}")
        val cli = FakeCli(ctx, profile, pkg)
        val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, {})
        assertTrue(out.ok)
        assertEquals(listOf("remove"), cli.calls.map { it.first() })
        assertFalse(bundlesOf().contains(pkg))
        assertFalse(depsOf().contains(pkg))
        assertEquals(listOf("dsh-flash-presets"), bundlesOf())
        assertFalse("清理成功后 app 自有副本应删除", companionDir.exists())
    }

    @Test fun `官方 CLI 移除失败时从 profile 清单强制摘除避免 flash 行悬空`() {
        writeProfile(listOf("dsh-flash-presets", pkg), listOf("dsh-flash-presets", pkg))
        val cli = FakeCli(ctx, profile, pkg).apply { removeExit = 1 }
        val logs = ArrayList<String>()
        val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, { logs.add(it) })
        assertTrue(out.ok)
        assertFalse(bundlesOf().contains(pkg))
        assertFalse(depsOf().contains(pkg))
        assertEquals(listOf("dsh-flash-presets"), bundlesOf())
        assertNotNull(readProfile().getJSONObject("dsh"))
        assertTrue(logs.any { it.contains("未能完全移除") })
    }

    @Test fun `装配命令失败时不篡改 profile 并明确未就绪`() {
        writeProfile(listOf("dsh-compaction-weave"), listOf("dsh-compaction-weave"))
        val before = profile.readText()
        val cli = FakeCli(ctx, profile, pkg).apply { addExit = 1 }
        val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, {})
        assertFalse(out.ok)
        assertFalse(bundlesOf().contains(pkg))
        assertTrue(before.contains("\"dsh-compaction-weave\""))
        assertNotNull(readProfile())
    }

    @Test fun `profile 不存在或损坏时不影响启动`() {
        val logs = ArrayList<String>()
        val missing = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { _, _ -> error("不应调用") }, { logs.add(it) })
        assertFalse(missing.ok)
        assertTrue(logs.any { it.contains("不存在或无法解析") })
        profile.writeText("{broken")
        val broken = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { _, _ -> error("不应调用") }, {})
        assertFalse(broken.ok)
        assertEquals("{broken", profile.readText())
    }

    @Test fun `已配对且排在最后时重复对账不再写文件或调用 CLI`() {
        writeProfile(listOf("dsh-compaction-weave", "dsh-flash-presets", pkg), listOf("dsh-compaction-weave", "dsh-flash-presets", pkg))
        val beforeText = profile.readText()
        val cli = FakeCli(ctx, profile, pkg)
        repeat(2) {
            val out = WeaveCompanionSync.reconcile(ctx, profile, companionDir, { a, b -> cli.run(a, b) }, {})
            assertTrue(out.ok)
            assertFalse(out.changed)
        }
        assertTrue(cli.calls.isEmpty())
        assertEquals(beforeText, profile.readText())
    }
}
