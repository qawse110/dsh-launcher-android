package com.dsh.launcher.pet.dshgo

import java.io.File

/** 用户可读的导入/校验失败。code 对应协议里的稳定错误代码，hint 给出可操作的修复方向。 */
class DshGoPetException(
    val code: String,
    override val message: String,
    val hint: String = "",
    cause: Throwable? = null,
) : Exception(message, cause)

data class DshGoRect(val x: Double, val y: Double, val w: Double, val h: Double) {
    val rx: Int get() = DshGoJson.roundHalfAway(x).toInt()
    val ry: Int get() = DshGoJson.roundHalfAway(y).toInt()
    val rw: Int get() = DshGoJson.roundHalfAway(w).toInt()
    val rh: Int get() = DshGoJson.roundHalfAway(h).toInt()
    val valid: Boolean get() = w.isFinite() && h.isFinite() && w > 0.0 && h > 0.0 && x.isFinite() && y.isFinite()
}

data class DshGoFrame(val i: Int, val ms: Int)

data class DshGoAnimation(
    val name: String,
    val sheet: String,
    val frameW: Int,
    val frameH: Int,
    val cols: Int,
    val box: DshGoRect,
    val frames: List<DshGoFrame>,
    val loop: Boolean,
) {
    val naturalDurationMs: Long get() = frames.sumOf { it.ms.toLong() }
}

data class DshGoTier(val min: Int, val anim: String)
data class DshGoIdleAnim(val anim: String, val ms: Long, val weight: Double)

data class DshGoIdlePool(
    val anims: List<DshGoIdleAnim>,
    val meanMs: Long,
    val minMs: Long,
    val maxMs: Long,
    val explicit: Boolean,
)

data class DshGoRoam(val anim: String?, val facing: String = "front")

data class DshGoBonus(val anims: List<String>, val chance: Double)

data class DshGoHitBoxes(
    val default: DshGoRect? = null,
    val wide: DshGoRect? = null,
    val sleeping: DshGoRect? = null,
    val byAnim: Map<String, DshGoRect> = emptyMap(),
    val wideAnims: Set<String> = emptySet(),
    val sleepingAnims: Set<String> = emptySet(),
) {
    /** 协议查找顺序：byAnim -> sleepingAnims -> wideAnims -> default -> contentBox。 */
    fun resolve(anim: String, contentBox: DshGoRect): DshGoRect {
        byAnim[anim]?.let { return it }
        if (anim in sleepingAnims) sleeping?.let { return it }
        if (anim in wideAnims) wide?.let { return it }
        return default ?: contentBox
    }
}

data class DshGoTimings(
    val minDisplay: Map<String, Long>,
    val autoReturn: Map<String, Long>,
    val playMs: Map<String, Long>,
    val wakeMs: Long?,
) {
    fun minDisplayFor(state: String): Long = minDisplay[state] ?: DEFAULT_MIN_DISPLAY[state] ?: 0L
    fun autoReturnFor(state: String): Long? = autoReturn[state] ?: DEFAULT_AUTO_RETURN[state]
    fun playMsFor(anim: DshGoAnimation): Long = playMs[anim.name] ?: anim.naturalDurationMs

    companion object {
        val DEFAULT_MIN_DISPLAY: Map<String, Long> = mapOf(
            DshGoPetState.ATTENTION to 5200L,
            DshGoPetState.ERROR to 4800L,
            DshGoPetState.SWEEPING to 5600L,
            DshGoPetState.NOTIFICATION to 3200L,
            DshGoPetState.CARRYING to 3200L,
            DshGoPetState.WORKING to 1000L,
            DshGoPetState.THINKING to 1000L,
        )

        val DEFAULT_AUTO_RETURN: Map<String, Long> = mapOf(
            DshGoPetState.ATTENTION to 5200L,
            DshGoPetState.ERROR to 4800L,
            DshGoPetState.SWEEPING to 300_000L,
            DshGoPetState.CARRYING to 3200L,
        )

        fun defaults() = DshGoTimings(DEFAULT_MIN_DISPLAY, DEFAULT_AUTO_RETURN, emptyMap(), null)
    }
}

data class DshGoPetManifest(
    val schema: Int,
    val id: String,
    val name: String,
    val author: String,
    val license: String,
    val source: String,
    val pixelArt: Boolean,
    val scale: Int,
    val canvasW: Int,
    val canvasH: Int,
    val anchorX: Double,
    val anchorBaseline: Double,
    val contentBox: DshGoRect,
    val animations: Map<String, DshGoAnimation>,
    val states: Map<String, List<String>>,
    val tiers: Map<String, List<DshGoTier>>,
    val timings: DshGoTimings,
    val reactions: Map<String, List<String>>,
    val roam: DshGoRoam?,
    val sleepAfterMs: Long,
    val hitBoxes: DshGoHitBoxes,
    val idlePool: DshGoIdlePool,
    val bonus: Map<String, DshGoBonus>,
) {
    fun sheetNames(): List<String> = animations.values.map { it.sheet }.distinct()

    /** 状态主/变体动画；缺失或无效时回落到 idle。 */
    fun stateAnimations(state: String): List<String> {
        val own = states[state]
        if (!own.isNullOrEmpty()) return own
        return states[DshGoPetState.IDLE].orEmpty()
    }

    /** 指定 tier 时选 min ≤ tier 的最大项，否则取状态第一段动画，再退回 idle。 */
    fun animationForState(state: String, tier: Int = 1): String {
        if (state == DshGoPetState.WORKING || state == DshGoPetState.JUGGLING) {
            val candidates = tiers[state].orEmpty().filter { it.min <= tier }
            candidates.maxByOrNull { it.min }?.let { return it.anim }
        }
        val list = stateAnimations(state)
        for (name in list) if (animations.containsKey(name)) return name
        return states[DshGoPetState.IDLE]?.firstOrNull()?.takeIf { animations.containsKey(it) }
            ?: animations.keys.first()
    }

    /** 反应可用多个变体（tickle/tickle2…）；没有反应时返回 null。 */
    fun reactionAnimation(kind: String, variant: Int = 0): String? {
        val list = reactions[kind].orEmpty()
        if (list.isEmpty()) return null
        return list[Math.floorMod(variant, list.size)]
    }

    /** 无显式 idlePool 时，用 states.idle 除主动画外的其它动画作为待机小动作。 */
    fun effectiveIdlePool(): DshGoIdlePool {
        if (idlePool.explicit) return idlePool
        val extras = stateAnimations(DshGoPetState.IDLE).drop(1).filter { animations.containsKey(it) }
        return idlePool.copy(anims = extras.map { DshGoIdleAnim(it, 0L, 1.0) })
    }

    fun wakeDurationMs(): Long {
        timings.wakeMs?.let { return it }
        val anim = states[DshGoPetState.WAKING]?.firstOrNull()?.let { animations[it] }
        val natural = anim?.naturalDurationMs ?: 0L
        return if (natural > 0L) natural else 1500L
    }
}

data class DshGoInstallMeta(
    val installedFrom: String,
    val manifestId: String,
    val workshopItemId: String? = null,
    val version: String? = null,
    val sha256: String? = null,
    val releaseUrl: String? = null,
    val installedAt: Long = 0L,
) {
    val isWorkshop: Boolean get() = installedFrom == "workshop"
}

data class DshGoInstalledPet(
    val overlayId: String,
    val dir: File,
    val manifest: DshGoPetManifest,
    val meta: DshGoInstallMeta?,
) {
    val displayName: String get() = manifest.name
}

data class DshGoSheetInfo(val name: String, val width: Int, val height: Int, val bytes: Int)

data class DshGoValidation(
    val manifest: DshGoPetManifest,
    val sheets: Map<String, DshGoSheetInfo>,
    val archiveEntries: Int,
    val archiveBytes: Long,
    val expandedBytes: Long,
)
