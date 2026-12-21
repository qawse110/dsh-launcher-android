package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 主流程 busy 或端口已有监听时，watchdog 不得抢跑、消耗冷却或增加失败计数。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SupervisorReviveGuardTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun prefs() = ctx.getSharedPreferences(AppState.Prefs.KEEPALIVE, Context.MODE_PRIVATE)

    @Before fun setup() {
        prefs().edit().clear().commit()
        prefs().edit().putBoolean("running", true).putLong("watchdog_last_revive", 0L)
            .putInt("watchdog_fail_streak", 2).commit()
    }

    @After fun cleanup() { prefs().edit().clear().commit() }

    private fun assertUntouched() {
        assertEquals(0L, prefs().getLong("watchdog_last_revive", -1L))
        assertEquals(2, prefs().getInt("watchdog_fail_streak", -1))
        assertEquals(true, prefs().getBoolean("running", false))
    }

    @Test fun `启动流程 busy 时 watchdog 让位且不改冷却和 streak`() {
        assertFalse(Supervisor.reviveWebIfDue(ctx, flowBusy = true, portListening = false))
        assertUntouched()
    }

    @Test fun `端口已有监听时 watchdog 不重复拉起且不消费冷却`() {
        assertFalse(Supervisor.reviveWebIfDue(ctx, flowBusy = false, portListening = true))
        assertUntouched()
    }

    @Test fun `用户显式停止时任何守卫组合都不拉起`() {
        prefs().edit().putBoolean("running", false).commit()
        assertFalse(Supervisor.reviveWebIfDue(ctx, flowBusy = false, portListening = false))
        assertEquals(0L, prefs().getLong("watchdog_last_revive", -1L))
        assertEquals(2, prefs().getInt("watchdog_fail_streak", -1))
    }
}
