package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 局域网开关默认关闭、固定主机名持久且拒绝被篡改非法值；不写任何配对凭据。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanAccessPrefsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    @Before fun setUp() { LanAccessPrefs.resetForTest(ctx); LanAccessPrefs.secureRandomFactory = { java.security.SecureRandom() } }
    @After fun tearDown() { LanAccessPrefs.resetForTest(ctx) }

    @Test fun `默认关闭首次生成固定hostname并持久化`() {
        assertFalse(LanAccessPrefs.enabled(ctx))
        val h1 = LanAccessPrefs.hostname(ctx)
        val h2 = LanAccessPrefs.hostname(ctx)
        assertTrue(LanAccessPolicy.isValidHostname(h1))
        assertEquals(h1, h2)
        assertEquals("lan_access", ctx.getSharedPreferences("lan_access", Context.MODE_PRIVATE).all.keys.firstOrNull()?.substringBefore("_")?.let { "lan_access" })
        val keys = ctx.getSharedPreferences("lan_access", Context.MODE_PRIVATE).all.keys
        assertEquals(setOf("enabled", "hostname") - setOf("enabled"), keys) // 仅 hostname；开关默认未写入
    }

    @Test fun `开启与关闭可持久且重启读取同一 hostname`() {
        val h = LanAccessPrefs.hostname(ctx)
        LanAccessPrefs.setEnabled(ctx, true)
        assertTrue(LanAccessPrefs.enabled(ctx))
        assertEquals(h, LanAccessPrefs.hostname(ctx))
        LanAccessPrefs.setEnabled(ctx, false)
        assertFalse(LanAccessPrefs.enabled(ctx))
        assertEquals(h, LanAccessPrefs.hostname(ctx))
    }

    @Test fun `非法存值会被替换成合法固定域名而不接受注入`() {
        ctx.getSharedPreferences("lan_access", Context.MODE_PRIVATE).edit().putString("hostname", "evil.example/path").commit()
        val h = LanAccessPrefs.hostname(ctx)
        assertTrue(h, LanAccessPolicy.isValidHostname(h))
        assertNotEquals("evil.example/path", h)
        ctx.getSharedPreferences("lan_access", Context.MODE_PRIVATE).edit().putString("hostname", "dsh-68d8deba.local").commit()
        assertEquals("dsh-68d8deba.local", LanAccessPrefs.hostname(ctx))
    }

    @Test fun `webLaunchArgs 开关关闭为空开启只追加官方可信权威与公网地址`() {
        val h = LanAccessPrefs.hostname(ctx)
        assertTrue(LanAccessRuntime.webLaunchArgs(ctx).isEmpty())
        LanAccessPrefs.setEnabled(ctx, true)
        assertEquals(
            listOf("--trusted-host", "$h:3090", "--public-url", "http://$h:3090/"),
            LanAccessRuntime.webLaunchArgs(ctx),
        )
    }
}
