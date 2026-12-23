package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android 回环接入契约：环境只补 Magpie 所需路径，网关身份和官方识别结果都必须严格验证。 */
class MagpieDshIntegrationContractTest {
    private val home = "/data/user/0/com.dsh.launcher/files"
    private val dshHome = "$home/.dsh"
    private val dshBin = "$home/dsh-prefix/node_modules/.bin"

    @Test fun `magpie env adds real DSH home and CLI path without changing Magpie home`() {
        val base = mapOf("HOME" to "$home/termux/home", "PATH" to "/usr/bin:$home/node/bin", "LANG" to "C.UTF-8")
        val env = MagpieDshContract.magpieDshEnv(base, dshHome, dshBin)
        assertEquals("$home/termux/home", env["HOME"])
        assertEquals(dshHome, env["DSH_HOME"])
        assertEquals("$dshBin:/usr/bin:$home/node/bin", env["PATH"])
        assertEquals("C.UTF-8", env["LANG"])
        assertFalse(env.containsKey("MAGPIE_WEB_KEY"))
        assertFalse(base.containsKey("DSH_HOME"))
        assertEquals(env, MagpieDshContract.magpieDshEnv(env, dshHome, dshBin))
    }

    @Test fun `gateway port defaults only when absent and rejects invalid settings`() {
        assertEquals(3425, MagpieDshContract.gatewayPort(null))
        assertEquals(3425, MagpieDshContract.gatewayPort(""))
        assertEquals(3425, MagpieDshContract.gatewayPort("{\"theme\":\"dark\"}"))
        assertEquals(40123, MagpieDshContract.gatewayPort("{\"port\":40123}"))
        assertEquals(40124, MagpieDshContract.gatewayPort("{\"port\":\"40124\"}"))
        assertNull(MagpieDshContract.gatewayPort("{\"port\":0}"))
        assertNull(MagpieDshContract.gatewayPort("{\"port\":70000}"))
        assertNull(MagpieDshContract.gatewayPort("{\"port\":\"abc\"}"))
        assertNull(MagpieDshContract.gatewayPort("not json"))
    }

    @Test fun `only a healthy Magpie identity is accepted as gateway`() {
        assertTrue(MagpieDshContract.isMagpieHello(200, "{\"name\":\"magpie\",\"version\":\"x\"}"))
        assertFalse(MagpieDshContract.isMagpieHello(401, "{\"name\":\"magpie\"}"))
        assertFalse(MagpieDshContract.isMagpieHello(200, "{\"name\":\"other\"}"))
        assertFalse(MagpieDshContract.isMagpieHello(200, ""))
        assertFalse(MagpieDshContract.isMagpieHello(200, "not json"))
        assertFalse(MagpieDshContract.isMagpieHello(500, "{\"name\":\"magpie\"}"))
    }

    @Test fun `detected profile accepted but CLI missing false positive rejected`() {
        val output = "  DeepSeek Harness  —  ·  thinking —  $dshHome/profiles/web/cordis.patch.yml\n"
        assertTrue(MagpieDshContract.recognizesDsh(0, output, dshHome, dshBin))
        assertTrue(MagpieDshContract.recognizesDsh(0, "\u001B[32m$dshHome/profiles/web/cordis.patch.yml\u001B[0m", dshHome, dshBin))
        assertFalse(MagpieDshContract.recognizesDsh(0, "  DeepSeek Harness  CLI not found  $dshHome/profiles/web/cordis.patch.yml", dshHome, dshBin))
        assertFalse(MagpieDshContract.recognizesDsh(0, "$dshHome/profiles/web/cordis.patch.yml", dshHome, ""))
        assertFalse(MagpieDshContract.recognizesDsh(1, output, dshHome, dshBin))
        assertFalse(MagpieDshContract.recognizesDsh(0, "/some/other/home/profiles/web/cordis.patch.yml", dshHome, dshBin))
        assertFalse(MagpieDshContract.recognizesDsh(0, "$dshHome/profiles/web/settings.yaml", dshHome, dshBin))
    }

    @Test fun `official DSH help recognition requires disconnect and success`() {
        val help = "DeepSeek Harness\n\n  magpie dsh                 show its current settings\n  magpie dsh disconnect      take magpie out and restore the previous settings"
        assertTrue(MagpieDshContract.recognizesDshHelp(0, help))
        assertFalse(MagpieDshContract.recognizesDshHelp(1, help))
        assertFalse(MagpieDshContract.recognizesDshHelp(0, "DeepSeek Harness\n magpie dsh <model> set model"))
    }
}
