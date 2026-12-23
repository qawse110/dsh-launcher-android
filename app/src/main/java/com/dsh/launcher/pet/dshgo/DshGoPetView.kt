package com.dsh.launcher.pet.dshgo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.io.File
import kotlin.random.Random

/** 私有已校验图集的 LRU 解码缓存；只从安装目录按清单里的扁平文件名读取。 */
object DshGoSheetCache {
    private const val MAX_BYTES = 24 * 1024 * 1024
    private val map = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            var total = 0L
            for (b in values) total += b.allocationByteCount.toLong()
            return total > MAX_BYTES
        }
    }

    fun get(dir: File, sheet: String): Bitmap? {
        val key = dir.absolutePath + "|" + sheet
        synchronized(this) {
            map[key]?.let { return it }
            val file = File(dir, sheet)
            if (!file.isFile) return null
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            val bmp = try { BitmapFactory.decodeFile(file.absolutePath, opts) } catch (_: Exception) { null } ?: return null
            map[key] = bmp
            return bmp
        }
    }

    fun clear() {
        synchronized(this) { map.clear() }
    }
}

/**
 * DSH-Go 原生宠物视图：按 pack.json 的帧时长/循环/格子绘制，支持 contentBox 尺寸、
 * 整数像素最近邻、hitBoxes、tapLeft/tapRight/tickle/drag、睡眠唤醒和 idlePool。
 */
class DshGoPetView(
    private val host: Context,
    val installed: DshGoInstalledPet,
    val bodyDp: Int,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    private val random: Random = Random.Default,
) : View(host) {
    private val manifest: DshGoPetManifest = installed.manifest
    val metrics: DshGoMetrics = DshGoMetrics.forManifest(host.resources.displayMetrics.density, bodyDp, manifest)
    private val machine = DshGoPetStateMachine(manifest, clock())
    private val handler = Handler(Looper.getMainLooper())
    private val paint = Paint().apply { isDither = false }
    private val src = Rect()
    private val dst = Rect()
    private var running = false
    private var lastTerminal: String? = null

    private var overrideAnim: String? = null
    private var overrideStart = 0L
    private var overrideUntil: Long? = null
    private var overrideLoop = false
    private var overrideMirror = false
    private var reactionSerial = 0
    private var wakingUntil = 0L
    private var pendingReaction: String? = null
    private var pendingReactionAt = 0L
    private var transportDirection = 0
    private var transportAnim: String? = null
    private var stateAnimName: String? = null
    private var stateAnimStart = 0L
    private var lastIdleState = DshGoPetState.IDLE
    private var nextIdleAt = clock() + idleDelay()
    private val tapTimes = ArrayList<Long>(4)

    init {
        contentDescription = "DSH-Go 桌宠 " + manifest.name
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = clock()
            processScheduled(now)
            invalidate()
            val nextFrame = nextFrameDelay(now)
            handler.postDelayed(this, nextFrame.coerceIn(16L, 1000L))
        }
    }

    private fun processScheduled(now: Long) {
        pendingReaction?.let { kind ->
            if (now >= pendingReactionAt) {
                pendingReaction = null
                beginReaction(kind, now)
            }
        }
        val until = overrideUntil
        if (overrideAnim != null && until != null && now >= until) clearOverride()
        machine.tick(now)
        val state = machine.stateAt(now)
        if (state != lastIdleState) {
            lastIdleState = state
            // 状态切换时重新排 idlePool，并给非 idle 状态一个 bonus 彩蛋机会。
            if (state == DshGoPetState.IDLE) nextIdleAt = now + idleDelay()
            val bonus = manifest.bonus[state]
            if (bonus != null && overrideAnim == null && random.nextDouble() < bonus.chance) {
                val pick = bonus.anims[random.nextInt(bonus.anims.size)]
                startOverride(pick, now, now + manifest.timings.playMsFor(manifest.animations.getValue(pick)), false, false)
            }
        }
        if (state == DshGoPetState.IDLE && overrideAnim == null && pendingReaction == null && now >= nextIdleAt) {
            val pool = manifest.effectiveIdlePool().anims.filter { it.weight > 0.0 && manifest.animations.containsKey(it.anim) }
            if (pool.isNotEmpty()) {
                var roll = random.nextDouble() * pool.sumOf { it.weight }
                var chosen = pool.last()
                for (item in pool) {
                    roll -= item.weight
                    if (roll <= 0.0) { chosen = item; break }
                }
                val anim = manifest.animations.getValue(chosen.anim)
                val dur = if (chosen.ms > 0L) chosen.ms else manifest.timings.playMsFor(anim)
                startOverride(chosen.anim, now, now + dur.coerceAtLeast(1L), false, false)
            }
            nextIdleAt = now + idleDelay()
        }
    }

    private fun idleDelay(): Long {
        val pool = manifest.idlePool
        val min = pool.minMs.coerceAtLeast(1L)
        val max = maxOf(pool.maxMs, min)
        val mean = maxOf(pool.meanMs, min)
        if (mean <= min) return min
        val wait = min + (-Math.log(maxOf(1e-9, 1.0 - random.nextDouble())) * (mean - min)).toLong()
        return wait.coerceIn(min, max)
    }

    private fun nextFrameDelay(now: Long): Long {
        var delay = 1000L
        pendingReaction?.let { if (pendingReactionAt > now) delay = minOf(delay, pendingReactionAt - now) }
        overrideUntil?.let { if (it > now) delay = minOf(delay, it - now) else delay = 0L }
        val frame = resolveDisplay(now) ?: return delay
        delay = minOf(delay, maxOf(1L, frame.durationMs - frame.elapsedInFrame))
        return delay
    }

    private data class Display(
        val anim: DshGoAnimation,
        val frameIndex: Int,
        val durationMs: Long,
        val elapsedInFrame: Long,
        val mirror: Boolean,
    )

    private fun resolveDisplay(now: Long): Display? {
        var name: String? = overrideAnim
        var loop = overrideLoop
        var mirror = overrideMirror
        var start = overrideStart
        var forceEnd: Long? = overrideUntil
        if (name == null || !manifest.animations.containsKey(name)) {
            val state = machine.stateAt(now)
            val tier = if (state == DshGoPetState.WORKING || state == DshGoPetState.JUGGLING) machine.tierAt(now) else 1
            name = manifest.animationForState(state, tier)
            loop = manifest.animations[name]?.loop ?: true
            mirror = false
            if (stateAnimName != name) {
                stateAnimName = name
                stateAnimStart = now
            }
            start = stateAnimStart
            forceEnd = null
        }
        val anim = manifest.animations[name] ?: return null
        var elapsed = (now - start).coerceAtLeast(0L)
        val natural = anim.naturalDurationMs.coerceAtLeast(1L)
        if (loop && forceEnd == null) elapsed %= natural
        else if (elapsed >= natural) elapsed = natural - 1L
        var acc = 0L
        for ((idx, f) in anim.frames.withIndex()) {
            if (elapsed < acc + f.ms) {
                return Display(anim, idx, f.ms.toLong(), elapsed - acc, mirror)
            }
            acc += f.ms
        }
        val last = anim.frames.lastIndex
        return Display(anim, last, anim.frames[last].ms.toLong(), 0L, mirror)
    }

    /** 由桥接状态轮询调用；与现有启动器状态词汇对应，不伪造不存在的信号。 */
    fun onAgentSignal(status: String, event: String?, now: Long = clock()) {
        when {
            status == "failed" || event == "error" || (event != null && event.contains("fail", true)) -> {
                machine.updatePersistentNext(DshGoPetState.IDLE, now)
                if (lastTerminal != "error") {
                    machine.triggerOneShotNext(DshGoPetState.ERROR, now)
                    lastTerminal = "error"
                }
            }
            status == "finished" -> {
                machine.updatePersistentNext(DshGoPetState.IDLE, now)
                if (lastTerminal != "attention") {
                    machine.triggerOneShotNext(DshGoPetState.ATTENTION, now)
                    lastTerminal = "attention"
                }
            }
            status == "running" -> {
                lastTerminal = null
                when (event) {
                    "tool/call", "assistant/message" -> machine.updatePersistentNext(DshGoPetState.WORKING, now, 1)
                    else -> machine.updatePersistentNext(DshGoPetState.THINKING, now)
                }
            }
            status == "idle" || status == "stopped" || status.isEmpty() -> {
                lastTerminal = null
                machine.updatePersistentNext(DshGoPetState.IDLE, now)
            }
            else -> machine.updatePersistentNext(status, now)
        }
        schedule()
    }

    fun onUserTouchDown(x: Float, y: Float, now: Long = clock()): Boolean {
        if (!hitTest(x, y, now)) return false
        val wasSleeping = machine.touch(now)
        if (wasSleeping) wakingUntil = now + manifest.wakeDurationMs()
        schedule()
        return true
    }

    /** 身体左右点击 / 1.1 秒内三击；命中只按当前动画的 hitBox。 */
    fun handleTap(x: Float, y: Float, now: Long = clock()): Boolean {
        if (!hitTest(x, y, now)) return false
        machine.touch(now)
        tapTimes.removeAll { now - it > 1100L }
        tapTimes.add(now)
        val kind = if (tapTimes.size >= 3) {
            tapTimes.clear()
            DshGoPetState.TICKLE
        } else {
            val displayX = x * metrics.widthPx / width.coerceAtLeast(1).toFloat()
            if (displayX < manifest.anchorX * metrics.pxPerArt) DshGoPetState.TAP_LEFT else DshGoPetState.TAP_RIGHT
        }
        requestReaction(kind, now)
        schedule()
        return true
    }

    private fun requestReaction(kind: String, now: Long) {
        if (now < wakingUntil) {
            pendingReaction = kind
            pendingReactionAt = wakingUntil
        } else beginReaction(kind, now)
    }

    private fun beginReaction(kind: String, now: Long) {
        val list = manifest.reactions[kind].orEmpty().filter { manifest.animations.containsKey(it) }
        if (list.isEmpty()) return
        val animName = list[(reactionSerial++).coerceAtLeast(0) % list.size]
        val anim = manifest.animations.getValue(animName)
        val dur = manifest.timings.playMsFor(anim).coerceAtLeast(1L)
        pendingReaction = null
        startOverride(animName, now, now + dur, false, false)
    }

    fun onDragStart(now: Long = clock()) {
        val wasSleeping = machine.touch(now)
        if (wasSleeping) wakingUntil = now + manifest.wakeDurationMs()
        val list = manifest.reactions[DshGoPetState.DRAG].orEmpty().filter { manifest.animations.containsKey(it) }
        if (list.isNotEmpty()) startOverride(list[(reactionSerial++) % list.size], now, null, false, false)
        schedule()
    }

    fun onDragEnd() {
        if (overrideAnim != null && overrideUntil == null) clearOverride()
        invalidate()
    }

    fun onForceIdle(now: Long = clock()) {
        clearOverride()
        pendingReaction = null
        tapTimes.clear()
        machine.updatePersistentNext(DshGoPetState.IDLE, now)
        schedule()
    }

    /** 只清除互动/移动覆盖动画回到当前 agent 状态，不改写 agent 持续状态。 */
    fun onClearReaction() {
        clearOverride()
        pendingReaction = null
        tapTimes.clear()
        invalidate()
        schedule()
    }

    /** 走回停靠点时借用 roam 动画；悬浮窗的正常待机不会自动游走。 */
    fun onTransport(dx: Float, now: Long = clock()) {
        if (Math.abs(dx) < 0.5f) { onTransportEnd(); return }
        val dir = if (dx > 0f) 1 else -1
        val name = manifest.roam?.anim?.takeIf { manifest.animations.containsKey(it) }
            ?: manifest.animationForState(DshGoPetState.IDLE)
        val facing = manifest.roam?.facing ?: "front"
        val mirror = (facing == "left" && dir > 0) || (facing == "right" && dir < 0)
        if (overrideAnim == name && overrideUntil == null && transportDirection != 0) {
            overrideMirror = mirror
            transportDirection = dir
            return
        }
        transportDirection = dir
        transportAnim = name
        startOverride(name, now, null, true, mirror)
    }

    fun onTransportEnd() {
        if (transportDirection != 0) {
            transportDirection = 0
            transportAnim = null
            if (overrideUntil == null) clearOverride()
            invalidate()
        }
    }

    fun onRandomReaction(kind: String, now: Long = clock()) {
        requestReaction(kind, now)
        schedule()
    }

    private fun startOverride(name: String, start: Long, until: Long?, loop: Boolean, mirror: Boolean) {
        overrideAnim = name
        overrideStart = start
        overrideUntil = until
        overrideLoop = loop
        overrideMirror = mirror
    }

    private fun clearOverride() {
        overrideAnim = null
        overrideUntil = null
        overrideLoop = false
        overrideMirror = false
        transportDirection = 0
        transportAnim = null
    }

    /** 命中只认当前动画的身体矩形；透明空白与思考云/Zzz 等道具不算。 */
    fun hitTest(x: Float, y: Float, now: Long = clock()): Boolean {
        if (width <= 0 || height <= 0) return false
        val frame = resolveDisplay(now) ?: return false
        val rect = manifest.hitBoxes.resolve(frame.anim.name, manifest.contentBox)
        val px = x * metrics.widthPx / width.toFloat()
        val py = y * metrics.heightPx / height.toFloat()
        val left = rect.rx.toFloat() * metrics.pxPerArt
        val top = rect.ry.toFloat() * metrics.pxPerArt
        val right = (rect.rx + rect.rw).toFloat() * metrics.pxPerArt
        val bottom = (rect.ry + rect.rh).toFloat() * metrics.pxPerArt
        return px >= left && px <= right && py >= top && py <= bottom
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || metrics.widthPx <= 0 || metrics.heightPx <= 0) return
        val now = clock()
        val frame = resolveDisplay(now) ?: return
        val bmp = DshGoSheetCache.get(installed.dir, frame.anim.sheet) ?: return
        val sx = width.toFloat() / metrics.widthPx.toFloat()
        val sy = height.toFloat() / metrics.heightPx.toFloat()
        canvas.save()
        canvas.scale(sx, sy)
        val crisp = manifest.pixelArt && manifest.scale == 1
        paint.isFilterBitmap = !crisp
        paint.isAntiAlias = !crisp
        if (frame.mirror) {
            val axis = (manifest.anchorX * metrics.pxPerArt).toFloat()
            canvas.translate(axis * 2f, 0f)
            canvas.scale(-1f, 1f)
        }
        val cell = frame.anim.frames[frame.frameIndex]
        val col = cell.i % frame.anim.cols
        val row = cell.i / frame.anim.cols
        src.set(col * frame.anim.frameW, row * frame.anim.frameH, (col + 1) * frame.anim.frameW, (row + 1) * frame.anim.frameH)
        val ppp = metrics.pxPerArt / manifest.scale.toFloat()
        dst.set(
            (frame.anim.box.x * metrics.pxPerArt).toInt(),
            (frame.anim.box.y * metrics.pxPerArt).toInt(),
            (frame.anim.box.x * metrics.pxPerArt + frame.anim.frameW * ppp).toInt(),
            (frame.anim.box.y * metrics.pxPerArt + frame.anim.frameH * ppp).toInt(),
        )
        canvas.drawBitmap(bmp, src, dst, paint)
        canvas.restore()
    }

    private fun schedule() {
        if (!running) return
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!running) {
            running = true
            handler.post(ticker)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(ticker)
        pendingReaction = null
    }
}

data class DshGoMetrics(
    val widthPx: Int,
    val heightPx: Int,
    val pxPerArt: Float,
    val integerFactor: Int,
) {
    companion object {
        fun forManifest(density: Float, bodyDp: Int, manifest: DshGoPetManifest): DshGoMetrics {
            val target = bodyDp * density
            val factor: Int
            val ppp: Float
            if (manifest.pixelArt && manifest.scale == 1) {
                factor = Math.round(target / manifest.contentBox.h.toFloat()).coerceAtLeast(1)
                ppp = factor.toFloat()
            } else {
                factor = 0
                ppp = (target / manifest.contentBox.h.toFloat()).coerceAtLeast(0.01f)
            }
            val w = Math.ceil(manifest.canvasW * ppp.toDouble()).toInt().coerceAtLeast(1)
            val h = Math.ceil(manifest.canvasH * ppp.toDouble()).toInt().coerceAtLeast(1)
            return DshGoMetrics(w, h, ppp, factor)
        }
    }
}
