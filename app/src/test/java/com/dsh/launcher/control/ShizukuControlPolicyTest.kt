package com.dsh.launcher.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuControlPolicyTest {
    private fun eval(binder: Boolean = true, pre: Boolean = false, granted: Boolean = false, allowed: Boolean = false, revoked: Boolean = false, awaiting: Boolean = false, probing: Boolean = false, verified: Boolean? = null, error: String? = null) =
        ShizukuControlPolicy.evaluate(binder, pre, granted, allowed, revoked, awaiting, probing, verified, error)

    @Test fun missingServiceAndOldVersionNeverOfferPermissionOrReady() {
        val missing = eval(binder = false, granted = true, allowed = true, verified = true)
        assertEquals(ShizukuPhase.SERVICE_MISSING, missing.phase); assertEquals(ShizukuAction.RECHECK, missing.action)
        val old = eval(pre = true, granted = true, allowed = true, verified = true)
        assertEquals(ShizukuPhase.UNSUPPORTED_VERSION, old.phase); assertEquals(ShizukuAction.RECHECK, old.action)
    }

    @Test fun onlineUngrantedRequestsPermissionAndPendingDoesNotReopenDialog() {
        val required = eval(granted = false)
        assertEquals(ShizukuPhase.PERMISSION_REQUIRED, required.phase); assertEquals(ShizukuAction.REQUEST_PERMISSION, required.action)
        val pending = eval(granted = false, awaiting = true)
        assertEquals(ShizukuPhase.PERMISSION_PENDING, pending.phase); assertEquals(ShizukuAction.NONE, pending.action)
    }

    @Test fun externallyGrantedPermissionShowsEnableActionNotReady() {
        val model = eval(granted = true, allowed = false)
        assertEquals(ShizukuPhase.GRANTED_NOT_ENABLED, model.phase); assertEquals(ShizukuAction.ENABLE_GRANTED, model.action)
        assertTrue(model.status.contains("尚未启用"))
        val callbackPending = eval(granted = true, awaiting = true)
        assertEquals(ShizukuPhase.PERMISSION_PENDING, callbackPending.phase); assertEquals(ShizukuAction.NONE, callbackPending.action)
    }

    @Test fun explicitAppRevocationIsVisibleAndNotAutoEnabled() {
        val stillSystemGranted = eval(granted = true, allowed = false, revoked = true)
        assertEquals(ShizukuPhase.DISABLED_BY_USER, stillSystemGranted.phase); assertEquals(ShizukuAction.ENABLE_GRANTED, stillSystemGranted.action)
        assertFalse(stillSystemGranted.status.contains("已授权并验证"))
        val systemDenied = eval(granted = false, allowed = false, revoked = true)
        assertEquals(ShizukuPhase.DISABLED_BY_USER, systemDenied.phase); assertEquals(ShizukuAction.REQUEST_PERMISSION, systemDenied.action)
    }

    @Test fun onlyActualVerifiedProbeWithPermissionShowsReady() {
        val verifying = eval(granted = true, allowed = true, verified = null)
        assertEquals(ShizukuPhase.VERIFYING, verifying.phase); assertEquals(ShizukuAction.NONE, verifying.action)
        val probing = eval(granted = true, allowed = true, probing = true, verified = true)
        assertEquals(ShizukuPhase.VERIFYING, probing.phase); assertEquals(ShizukuAction.NONE, probing.action)
        val ready = eval(granted = true, allowed = true, verified = true)
        assertEquals(ShizukuPhase.READY, ready.phase); assertEquals(ShizukuAction.REVOKE_BACKEND, ready.action)
        val cachedOnly = eval(granted = true, allowed = true, verified = null)
        assertFalse(cachedOnly.phase == ShizukuPhase.READY)
    }

    @Test fun cachedGrantedWithFailedProbeOrMissingGrantNeverReady() {
        val failed = eval(granted = true, allowed = true, verified = false, error = "permission denied")
        assertEquals(ShizukuPhase.VERIFY_FAILED, failed.phase); assertEquals(ShizukuAction.REQUEST_PERMISSION, failed.action)
        assertTrue(failed.status.contains("permission denied")); assertFalse(failed.status.contains("已授权并验证"))
        val revokedExternally = eval(granted = false, allowed = true, verified = true)
        assertEquals(ShizukuPhase.PERMISSION_REQUIRED, revokedExternally.phase); assertEquals(ShizukuAction.REQUEST_PERMISSION, revokedExternally.action)
    }

    @Test fun tickerNeverRepeatsPrivilegedProbeAfterSuccess() {
        // 成功且 binder 未变：任何时刻都不应再次探测。
        assertFalse(ShizukuGateway.shouldProbe(true, true, false, true, true, false, 1_000L, 1_000_000L, 10_000L))
        // 成功但 binder 重绑：立即重新验证，不沿用旧结果。
        assertTrue(ShizukuGateway.shouldProbe(true, true, false, true, true, true, 1_000L, 2_000L, 10_000L))
        // 首次未验证：允许一次；未启用/无权限/旧版绝不对服务执行命令。
        assertTrue(ShizukuGateway.shouldProbe(true, true, false, true, null, false, 0L, 2_000L, 10_000L))
        assertFalse(ShizukuGateway.shouldProbe(false, true, false, true, null, false, 0L, 2_000L, 10_000L))
        assertFalse(ShizukuGateway.shouldProbe(true, false, false, true, null, false, 0L, 2_000L, 10_000L))
        assertFalse(ShizukuGateway.shouldProbe(true, true, true, true, null, false, 0L, 2_000L, 10_000L))
        assertFalse(ShizukuGateway.shouldProbe(true, true, false, false, null, false, 0L, 2_000L, 10_000L))
        // 仅失败结果按较长间隔重试，页面暂停后 ticker 停止。
        assertFalse(ShizukuGateway.shouldProbe(true, true, false, true, false, false, 5_000L, 9_000L, 10_000L))
        assertTrue(ShizukuGateway.shouldProbe(true, true, false, true, false, false, 5_000L, 15_000L, 10_000L))
    }
}
