package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Android PTC worker 环境补丁的源码契约：跨版本语义识别，不绑定具体版本号。 */
class StubPtcWorkerEnvTest {
    private fun stub(): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val f = File(dir, "app/src/main/assets/stub-dsh.mjs")
            if (f.isFile) return f.readText()
            val f2 = File(dir, "src/main/assets/stub-dsh.mjs")
            if (f2.isFile) return f2.readText()
            dir = dir.parentFile
        }
        error("找不到 stub-dsh.mjs")
    }

    // 与 stub-dsh.mjs 中 PTC_WORKER_ENV_RE 语义一致（仅把 \s 转成 Kotlin 正则兼容写法）。
    private val anchorRegex = Regex(
        "^\\s*const\\s+(env|workerEnv)\\s*=\\s*Object\\.fromEntries\\(Object\\.keys\\(process\\.env\\)\\.filter\\(\\(key\\)\\s*=>\\s*![A-Z_]+\\.has\\(key\\.toUpperCase\\(\\)\\)\\s*&&\\s*key\\.toUpperCase\\(\\)\\s*!==\\s*\"ELECTRON_RUN_AS_NODE\"\\)\\.map\\(\\(key\\)\\s*=>\\s*\\[key,\\s*void 0\\]\\)\\);\\s*$"
    )

    @Test fun `不绑定具体版本号且按包名与扫描去重处理`() {
        val s = stub()
        assertTrue(s.contains("@deepseek-ai/dsh-ptc-runtime-node"))
        assertTrue(s.contains("function findPtcPackageDirs()"))
        assertTrue("应扫描 .pnpm 下全部同名包目录", s.contains("d.startsWith(prefix)"))
        assertTrue("目录必须二次校验 package.json name", s.contains("meta.name === '@deepseek-ai/dsh-ptc-runtime-node'"))
        // 不得再对 version 做精确相等拒绝
        assertFalse(s.contains("meta.version !=="))
        assertFalse(s.contains(".version !== '"))
        assertFalse("不应为版本拒绝打印 expected 0.3.0 字样", s.contains("expected 0.3.0-rc.4"))
        // 版本只用于日志：打印在 patched/already/包列表诊断里
        assertTrue(s.contains("+ ' (' + item.version + ')'"))
    }

    @Test fun `语义锚点跨版本与变量名兼容且拒绝零匹配或多匹配`() {
        val v1 = "		const env = Object.fromEntries(Object.keys(process.env).filter((key) => !STARTUP_ENVIRONMENT_NAMES.has(key.toUpperCase()) && key.toUpperCase() !== \"ELECTRON_RUN_AS_NODE\").map((key) => [key, void 0]));"
        val v2 = "    const workerEnv = Object.fromEntries(Object.keys(process.env).filter((key) => !PRESERVE_STARTUP_ENV.has(key.toUpperCase()) && key.toUpperCase() !== \"ELECTRON_RUN_AS_NODE\").map((key) => [key, void 0]));"
        val unrelated = "		const env = { ...process.env };"
        assertNotNull(anchorRegex.matchEntire(v1))
        assertNotNull(anchorRegex.matchEntire(v2))
        assertEquals("env", anchorRegex.matchEntire(v1)!!.groupValues[1])
        assertEquals("workerEnv", anchorRegex.matchEntire(v2)!!.groupValues[1])
        assertNull(anchorRegex.matchEntire(unrelated))

        val s = stub()
        assertTrue("不匹配 marker 时应统计匹配行数并要求恰好 1 处", s.contains("if (matched.length !== 1)"))
        assertTrue(s.contains("expected 1 worker env anchor"))
        assertTrue(s.contains("not patched"))
    }

    @Test fun `白名单只包含 Android Termux 运行时变量且仅在 android 平台恢复`() {
        val s = stub()
        val match = Regex("const PTC_ANDROID_ENV_KEYS = \\[([^\\]]+)\\];").find(s)
        assertNotNull("缺少 PTC_ANDROID_ENV_KEYS", match)
        val keys = Regex("'([A-Z_]+)'").findAll(match!!.groupValues[1]).map { it.groupValues[1] }.toList()
        assertEquals(
            listOf("LD_LIBRARY_PATH", "LD_PRELOAD", "HOME", "TMPDIR", "PREFIX", "SSL_CERT_FILE", "SSL_CERT_DIR", "OPENSSL_CONF", "TERM", "LANG", "LC_ALL"),
            keys,
        )
        val section = s.substring(s.indexOf("const PTC_ENV_MARKER"), s.indexOf("if (ptcEnvPatchFailed) {"))
        assertTrue(section.contains("if (process.platform === \"android\") {"))
        assertTrue(section.contains("if (typeof process.env[key] === \"string\" && process.env[key].length > 0) ' + varName + '[key] = process.env[key];"))
        assertFalse(section.contains("DEEPSEEK_API_KEY"))
        assertFalse(section.contains("SECRET"))
        assertFalse(section.contains("TOKEN"))
        assertFalse(section.contains("DSH_"))
        assertFalse(section.contains("Object.assign(env, process.env)"))
        assertFalse(section.contains("...process.env"))
        assertFalse(section.contains("NODE_OPTIONS"))
    }

    @Test fun `补丁幂等且失败不写文件并返回非零退出码`() {
        val s = stub()
        assertTrue(s.contains("const PTC_ENV_MARKER = '// dsh-launcher android ptc worker env v1';"))
        assertTrue(s.contains("if (src.includes(PTC_ENV_MARKER)) return"))
        assertTrue(s.contains("already patched"))
        assertTrue(s.contains("const tmp = file + '.dsh-android-tmp';"))
        assertTrue(s.contains("renameSync(tmp, file);"))
        assertTrue(s.contains("unlinkSync(tmp);"))
        assertTrue(s.contains("ptcEnvPatchFailed = true;"))
        assertTrue(s.contains("process.exitCode = 1;"))
        assertTrue(s.contains("} else log('=== android fixup done ===');"))
        assertTrue(s.indexOf("flock android native addon patched") < s.indexOf("const PTC_ENV_MARKER"))
    }
}
