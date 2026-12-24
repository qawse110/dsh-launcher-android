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
import com.dsh.launcher.overlay.AlphaBoundsScanner
import com.dsh.launcher.overlay.VisualBounds
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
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
    /** 协议里 contentBox.h 只是「身体参考框」；真实包常有透明留白，尺度必须先按墨迹高度归一。 */
    private val bodyRefArt: Float = run {
        val idleAnim = manifest.animations[manifest.animationForState(DshGoPetState.IDLE)]
        val ink = idleAnim?.let { idleInkHeight(it) }
        if (ink != null && ink > 0) ink.toFloat() else manifest.contentBox.h.toFloat()
    }
    val metrics: DshGoMetrics = DshGoMetrics.forManifest(
        host.resources.displayMetrics.density, bodyDp, manifest, bodyRefArt,
    )
    /** 当前动作轮廓对应的窗口首选尺寸（像素）。 */
    val preferredWidth: Int get() = currentVisualBoundsPx().width.coerceAtLeast(1)
    val preferredHeight: Int get() = currentVisualBoundsPx().height.coerceAtLeast(1)
    private val boundsCache = HashMap<String, VisualBounds>()
    private var lastBoundsKey: String? = null
    private var visualBoundsListener: ((VisualBounds) -> Unit)? = null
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
            notifyBoundsIfChanged(now)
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


    /** 待机动画的墨迹高度（协议坐）：用于把可见身体高度换算为一致的像素尺度。 */
    private fun idleInkHeight(anim: DshGoAnimation): Int? {
        val bitmap = DshGoSheetCache.get(installed.dir, anim.sheet) ?: return null
        val unit = manifest.scale.toDouble().coerceAtLeast(1.0)
        var top = Double.MAX_VALUE
        var bottom = -Double.MAX_VALUE
        for (f in anim.frames) {
            val cellLeft = (f.i % anim.cols) * anim.frameW
            val cellTop = (f.i / anim.cols) * anim.frameH
            val ink = AlphaBoundsScanner.scan(bitmap, cellLeft, cellTop, anim.frameW, anim.frameH) ?: continue
            val t = anim.box.y + (ink.top - cellTop) / unit
            val b = anim.box.y + (ink.bottom - cellTop) / unit
            if (t < top) top = t
            if (b > bottom) bottom = b
        }
        if (bottom <= top) return null
        return ceil(bottom - top).toInt().coerceAtLeast(1)
    }

    /** 当前动画的可见轮廓（窗口坐标，屏幕像素）。 */
    fun currentVisualBoundsPx(now: Long = clock()): VisualBounds {
        val frame = resolveDisplay(now) ?: return fallbackBoundsPx()
        return animationBounds(frame.anim, frame.mirror).scale(metrics.pxPerArt)
    }

    fun setVisualBoundsListener(listener: ((VisualBounds) -> Unit)?) {
        visualBoundsListener = listener
        listener?.invoke(currentVisualBoundsPx())
    }

    private fun notifyBoundsIfChanged(now: Long) {
        val frame = resolveDisplay(now) ?: return
        // 同一动画在朝左/朝右行走时镜像位置不同，必须把 mirror 纳入判重键，否则漏通知。
        val key = frame.anim.name + "|mirror=" + frame.mirror
        if (key == lastBoundsKey) return
        lastBoundsKey = key
        visualBoundsListener?.invoke(currentVisualBoundsPx(now))
    }

    private fun fallbackBoundsPx(): VisualBounds {
        val box = manifest.contentBox
        return VisualBounds(
            floor(box.rx * metrics.pxPerArt).toInt(),
            floor(box.ry * metrics.pxPerArt).toInt(),
            ceil((box.rx + box.rw) * metrics.pxPerArt).toInt(),
            ceil((box.ry + box.rh) * metrics.pxPerArt).toInt(),
        )
    }

    /**
     * 动画所有帧的不透明并集（美术坐标）；扫描失败回退协议 hitBox/contentBox。
     *
     * 只有真正发生水平镜像（行走朝向）时才并入镜像包围盒；否则会把本不存在于
     * 画面中的镜像空间算进窗口，造成「窗口一半是透明空白」。
     */
    private fun animationBounds(anim: DshGoAnimation, mirror: Boolean): VisualBounds {
        val key = anim.sheet + "|" + anim.name + "|" + anim.frameW + "x" + anim.frameH + "|" +
            anim.cols + "|mirror=" + mirror
        boundsCache[key]?.let { return it }
        val bitmap = DshGoSheetCache.get(installed.dir, anim.sheet)
        if (bitmap == null) return hitBoxBounds(anim).also { boundsCache[key] = it }
        val unit = manifest.scale.toDouble().coerceAtLeast(1.0)
        var union: VisualBounds? = null
        for (f in anim.frames) {
            val col = f.i % anim.cols
            val row = f.i / anim.cols
            val cellLeft = col * anim.frameW
            val cellTop = row * anim.frameH
            val ink = AlphaBoundsScanner.scan(bitmap, cellLeft, cellTop, anim.frameW, anim.frameH) ?: continue
            val left = floor(anim.box.x + (ink.left - cellLeft) / unit).toInt()
            val top = floor(anim.box.y + (ink.top - cellTop) / unit).toInt()
            val right = ceil(anim.box.x + (ink.right - cellLeft) / unit).toInt()
            val bottom = ceil(anim.box.y + (ink.bottom - cellTop) / unit).toInt()
            // 绘制时若镜像，画面上只有镜像后的那一份；不能再把未镜像的位置也算进窗口。
            val drawn = if (mirror) {
                val axis = manifest.anchorX
                val mirrorLeft = floor(axis * 2.0 - right).toInt()
                val mirrorRight = ceil(axis * 2.0 - left).toInt()
                VisualBounds(mirrorLeft, top, mirrorRight.coerceAtLeast(mirrorLeft + 1), bottom.coerceAtLeast(top + 1))
            } else {
                VisualBounds(left, top, right.coerceAtLeast(left + 1), bottom.coerceAtLeast(top + 1))
            }
            union = VisualBounds.union(union, drawn)
        }
        val result = union ?: hitBoxBounds(anim)
        boundsCache[key] = result
        return result
    }

    private fun hitBoxBounds(anim: DshGoAnimation): VisualBounds {
        val rect = manifest.hitBoxes.resolve(anim.name, manifest.contentBox)
        return VisualBounds(rect.rx, rect.ry, rect.rx + rect.rw, rect.ry + rect.rh)
    }

    /** 当前帧是否落在不透明像素上（透明留白不参与点击/拖动）。 */
    private fun alphaHitTest(
        x: Float,
        y: Float,
        frame: Display,
        now: Long = clock(),
        sheet: Bitmap? = DshGoSheetCache.get(installed.dir, frame.anim.sheet),
    ): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        val bitmap = sheet ?: return false
        val unit = manifest.scale.toDouble().coerceAtLeast(1.0)
        val cell = frame.anim.frames[frame.frameIndex]
        val cellLeft = (cell.i % frame.anim.cols) * frame.anim.frameW
        val cellTop = (cell.i / frame.anim.cols) * frame.anim.frameH
        val crop = currentVisualBoundsPx(now)
        var px = x + crop.left
        val py = y + crop.top
        if (frame.mirror) {
            val axis = (manifest.anchorX * metrics.pxPerArt).toFloat()
            px = axis * 2f - px
        }
        val localX = floor((px / metrics.pxPerArt - frame.anim.box.x) * unit).toInt()
        val localY = floor((py / metrics.pxPerArt - frame.anim.box.y) * unit).toInt()
        if (localX < 0 || localY < 0 || localX >= frame.anim.frameW || localY >= frame.anim.frameH) return false
        return AlphaBoundsScanner.isOpaque(bitmap, cellLeft + localX, cellTop + localY)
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
            val crop = currentVisualBoundsPx(clock())
            val displayX = x + crop.left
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

    /** 命中优先按当前帧真实 alpha；图集不可读时回退协议 hitBox。透明空白不响应。 */
    fun hitTest(x: Float, y: Float, now: Long = clock()): Boolean {
        if (width <= 0 || height <= 0) return false
        val frame = resolveDisplay(now) ?: return false
        val sheet = DshGoSheetCache.get(installed.dir, frame.anim.sheet)
        if (sheet != null) return alphaHitTest(x, y, frame, now, sheet)
        val rect = manifest.hitBoxes.resolve(frame.anim.name, manifest.contentBox)
        // 窗口已按当前动画轮廓裁剪：先加回轮廓偏移，再映射到整张动画画布。
        val crop = currentVisualBoundsPx(now)
        val px = x + crop.left
        val py = y + crop.top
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
        val crop = currentVisualBoundsPx(now)
        canvas.save()
        // 窗口已经按当前动作轮廓收紧：只平移到该轮廓左上角，不再二次拉伸角色。
        canvas.translate(-crop.left.toFloat(), -crop.top.toFloat())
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
) {
    companion object {
        fun forManifest(
            density: Float,
            bodyDp: Int,
            manifest: DshGoPetManifest,
            bodyRefArt: Float = manifest.contentBox.h.toFloat(),
        ): DshGoMetrics {
            val target = bodyDp * density
            // 不再强制整数倍：整数取整会让同一档位在 1× / 2× 图集间跳一个像素级缩放档，
            // 高分辨率包显得比低分辨率包小。最近邻绘制仍由 pixelArt 控制，尺寸优先准确。
            val ppp = (target / bodyRefArt.coerceAtLeast(1f)).coerceAtLeast(0.01f)
            val w = Math.ceil(manifest.canvasW * ppp.toDouble()).toInt().coerceAtLeast(1)
            val h = Math.ceil(manifest.canvasH * ppp.toDouble()).toInt().coerceAtLeast(1)
            return DshGoMetrics(w, h, ppp)
        }
    }
}
