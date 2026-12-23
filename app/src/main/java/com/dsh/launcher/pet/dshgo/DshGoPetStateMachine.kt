package com.dsh.launcher.pet.dshgo

/**
 * 纯 JVM 的状态机：优先级、一次性最短展示、忙碌分档迟滞、睡眠/唤醒与定时回退。
 * 所有时间由调用方传入，便于测试，不依赖 SystemClock。
 */
class DshGoPetStateMachine(private val manifest: DshGoPetManifest, startNow: Long = 0L) {
    private data class OneShot(val state: String, val startedAt: Long, val until: Long)
    private var persistent: String = DshGoPetState.IDLE
    private var persistentUntil: Long? = null
    private var oneShot: OneShot? = null
    private var lastActivityAt: Long = startNow
    private var tier: Int = 1
    private var pendingTier: Int? = null
    private var pendingTierSince: Long = 0L

    fun reset(now: Long) {
        persistent = DshGoPetState.IDLE
        persistentUntil = null
        oneShot = null
        lastActivityAt = now
        tier = 1
        pendingTier = null
        pendingTierSince = 0L
    }

    /** 当前显示的 busy 档位（降档 5 秒迟滞完成前仍是旧档）。 */
    fun tierAt(now: Long): Int {
        tick(now)
        return tier
    }

    /** 来自持续活动信号；重复轮询 idle 不会重置 60 秒睡眠计时。 */
    fun updatePersistentNext(state: String, now: Long, requestedTier: Int = 1) {
        tick(now)
        val oldVisible = stateAt(now)
        val normalized = if (state == "stopped" || state.isEmpty()) DshGoPetState.IDLE else state
        if (normalized !in DshGoPetState.PERSISTENT) return
        if (normalized == DshGoPetState.WORKING || normalized == DshGoPetState.JUGGLING) {
            applyTier(requestedTier.coerceAtLeast(1), now)
        } else if (normalized != DshGoPetState.WORKING && normalized != DshGoPetState.JUGGLING) {
            pendingTier = null
        }
        val changed = normalized != persistent
        persistent = normalized
        persistentUntil = when (normalized) {
            DshGoPetState.SWEEPING -> now + (manifest.timings.autoReturnFor(DshGoPetState.SWEEPING) ?: 300_000L)
            DshGoPetState.CARRYING -> now + (manifest.timings.autoReturnFor(DshGoPetState.CARRYING) ?: 3200L)
            else -> null
        }
        val active = changed || normalized != DshGoPetState.IDLE
        if (active) lastActivityAt = now
        if (normalized != DshGoPetState.IDLE || changed) {
            if (oldVisible == DshGoPetState.SLEEPING || (normalized != DshGoPetState.IDLE && stateAt(now) == DshGoPetState.SLEEPING)) {
                startWaking(now)
            }
        }
    }

    private fun applyTier(requested: Int, now: Long) {
        when {
            requested > tier -> { tier = requested; pendingTier = null }
            requested < tier -> {
                if (pendingTier != requested) { pendingTier = requested; pendingTierSince = now }
            }
            else -> pendingTier = null
        }
    }

    /** 触发一次性 attention / error。此时调用方应先把持续活动置为 idle。 */
    fun triggerOneShotNext(state: String, now: Long): Boolean {
        tick(now)
        if (state != DshGoPetState.ATTENTION && state != DshGoPetState.ERROR) return false
        val prio = DshGoPetState.priority(state)
        val current = oneShot?.takeIf { now < it.until }
        if (current != null && DshGoPetState.priority(current.state) > prio) return false
        val min = manifest.timings.minDisplayFor(state)
        val auto = manifest.timings.autoReturnFor(state) ?: min
        val duration = maxOf(min, auto)
        oneShot = OneShot(state, now, now + duration.coerceAtLeast(1L))
        lastActivityAt = now
        return true
    }

    private fun startWaking(now: Long) {
        val active = oneShot?.takeIf { now < it.until }
        if (active != null && active.state != DshGoPetState.WAKING &&
            DshGoPetState.priority(active.state) > DshGoPetState.priority(DshGoPetState.WAKING)) return
        oneShot = OneShot(DshGoPetState.WAKING, now, now + manifest.wakeDurationMs().coerceAtLeast(1L))
    }

    /** 用户触摸；返回触摸前是否睡着，供调用方排队互动反应。 */
    fun touch(now: Long): Boolean {
        tick(now)
        val wasSleeping = stateAt(now) == DshGoPetState.SLEEPING
        lastActivityAt = now
        if (wasSleeping) startWaking(now)
        return wasSleeping
    }

    fun stateAt(now: Long): String {
        tick(now)
        val active = oneShot?.takeIf { now < it.until }
        if (active != null && DshGoPetState.priority(active.state) >= DshGoPetState.priority(persistent)) {
            return active.state
        }
        if (persistent != DshGoPetState.IDLE) return persistent
        if (active != null) return active.state
        if (now - lastActivityAt >= manifest.sleepAfterMs.coerceAtLeast(0L)) return DshGoPetState.SLEEPING
        return DshGoPetState.IDLE
    }

    fun tick(now: Long) {
        pendingTier?.let { pending ->
            if (now - pendingTierSince >= 5_000L) {
                tier = pending.coerceAtMost(tier)
                pendingTier = null
            }
        }
        persistentUntil?.let {
            if (now >= it) {
                persistentUntil = null
                persistent = DshGoPetState.IDLE
                pendingTier = null
                lastActivityAt = now
            }
        }
        oneShot?.let {
            if (now >= it.until) oneShot = null
        }
    }

    /** 当前应播放的动画名；调用方另处理临时反应动画。 */
    fun animationAt(now: Long): String {
        val state = stateAt(now)
        val busy = if (state == DshGoPetState.WORKING || state == DshGoPetState.JUGGLING) tier else 1
        return manifest.animationForState(state, busy)
    }

    fun currentTier(): Int = tier
    fun persistentStateForTest(now: Long): String { tick(now); return persistent }
}
