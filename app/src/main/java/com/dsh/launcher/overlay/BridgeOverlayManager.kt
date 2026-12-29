package com.dsh.launcher.overlay

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.text.method.ScrollingMovementMethod
import java.util.Locale
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.random.Random
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.pet.dshgo.DshGoPetStore
import com.dsh.launcher.pet.dshgo.DshGoPetView
import com.dsh.launcher.R

/**
 * 通用 dsh 状态悬浮窗管理器。
 * 可被普通前台服务（TYPE_APPLICATION_OVERLAY）或无障碍服务（TYPE_ACCESSIBILITY_OVERLAY）复用。
 *
 * 支持两种模式（prefs key: overlay_style）：
 * - "pill"：原状态条模式（紧凑文字悬浮窗）；
 * - "pet"：安卓桌宠模式（Codex 桌宠格式精灵动画 + 状态气泡）。
 * 长按悬浮窗可在两种模式间切换；桌宠本体点击互动、气泡点击打开 dsh Web，拖动调整位置。
 * 桌宠大小（pet_size：small/medium/large）、气泡开关（pet_show_bubble）与
 * TTS 发声（pet_tts）均由设置页配置。
 */
class BridgeOverlayManager(
    private val context: Context,
    requestedWindowType: Int,
    private val requiresOverlayPermission: Boolean
) {
    // TYPE_APPLICATION_OVERLAY 需要 API 26+；API 24/25 回退 TYPE_PHONE，保持与旧实现一致
    @Suppress("DEPRECATION")
    private val windowType: Int = if (
        requestedWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY &&
        Build.VERSION.SDK_INT < 26
    ) {
        WindowManager.LayoutParams.TYPE_PHONE
    } else {
        requestedWindowType
    }
    /** 窗口 add/update/remove 统一经薄宿主，所有操作幂等且吞掉已脱离窗口异常。 */
    private val windows = OverlayWindowHost(context)
    private var overlayView: LinearLayout? = null
    private var overlayText: TextView? = null
    private var overlayDot: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    /** 偏好读取门面（P1-6 拆分）。 */
    private val bp = BridgePrefs(context)
    private val petSpeaker = PetSpeaker(context, bp)
    /** 已应用的「重置位置」序号；设置页递增后下一次 update 把当前窗口搬回默认点。 */
    private var appliedResetSeq = bp.positionResetGeneration()
    /** dp→px 密度（OverlayStyle.roundedDrawable 需要）。 */
    private val density: Float get() = context.resources.displayMetrics.density

    // 垃圾桶：拖动悬浮窗时出现在屏幕底部，拖上去停留片刻（防误关）再松手关闭悬浮窗
    private var trashView: TextView? = null
    private var trashParams: WindowManager.LayoutParams? = null
    private var trashShown = false
    private var trashHovering = false
    private var trashHoverSince = 0L

    // 桌宠模式
    private var petView: PetOverlayView? = null
    private var nativePetView: DshGoPetView? = null
    /** 原生/Codex 请求键：id + 尺寸 + 原生安装时间，安装完新版立刻重建。 */
    private var petRequestKey: String? = null
    /** 当前宠物窗口建立时使用的旋转后可用内容区；坐标必须与 OverlayGeometry.screenSize() 同一坐标系。 */
    private var petWindowBounds: OverlaySize? = null
    private var nativeDragActive = false
    private var petLoadedId: String? = null
    private var petName: String = ""
    private var petReplies: List<String> = emptyList()

    /**
     * 图集及其解码时所用的高度（L2）。
     *
     * 旧实现用三个可分离的字段（petAtlas / petAtlasForHeightDp / defaultAtlasForHeightDp）
     * 分别记录，且在失败回退分支里用 `if (x != null) 赋值 else 保持旧值` 的写法，
     * 极易出现「图集是 A 高度解码的、标记却是 B 高度」的错配 → 用错图集或反复重解码。
     * 把二者绑成一个值对象后，图集与高度永远同步变化。
     */
    /**
     * 图集与其解码目标绑定。除 dp 高度外还要记密度：720×1520@2x 与 1080×2280@3x 的
     * 短边 dp 相同，只比 dp 会让新密度继续沿用旧密度的位图（偏糊或偏大）。
     */
    private class SizedAtlas(val atlas: CodexPetAtlas?, val heightDp: Int, val density: Float) {
        val valid: Boolean get() = atlas != null
        fun matches(dp: Int, density: Float): Boolean =
            atlas != null && heightDp == dp && kotlin.math.abs(this.density - density) < 0.001f
    }

    /** 当前生效图集（含其解码高度）。 */
    private var petSized: SizedAtlas = SizedAtlas(null, PetDisplaySizing.MEDIUM_VISIBLE_DP, 0f)
    /** 内置默认图集缓存（含其解码高度与密度）。 */
    private var defaultSized: SizedAtlas = SizedAtlas(null, PetDisplaySizing.MEDIUM_VISIBLE_DP, 0f)

    // 气泡独立悬浮窗（可点击，跟随宠物窗，贴边翻转朝向；其余区域触摸自然透传）
    private var petBubble: TextView? = null
    private var petBubbleAdded = false
    private var petBubbleParams: WindowManager.LayoutParams? = null
    /** 桌宠窗口当前对应的可见轮廓尺寸；动作切换时用它把窗口裁到真实轮廓。 */
    private var petVisualSize: OverlaySize? = null
    private var pendingPetBounds: VisualBounds? = null
    /** 手指按下期间冻结窗口尺寸，避免动作切换让窗口在指针下跳动。 */
    private var petTouchActive = false

    private val handler = Handler(Looper.getMainLooper())
    private var downOnPet = false

    // 气泡临时内容（点击桌宠展开完整内容 / 无内容时随机台词兜底 / 问候 / 闲时冒泡）
    private var transientText: String? = null
    private var transientKey: String? = null
    private var transientRunnable: Runnable? = null

    // 任务完成气泡自动收起：显示 bp.petCompletionHoldMs() 后清除「已完成」状态，
    // 避免气泡一直停留在完成态；状态变化（新任务/空闲）后重置，下次完成再显示
    private var completionClearKey: String? = null
    private var completionClearRunnable: Runnable? = null

    // 互动与闲时行为（参考 codex-pet-live 的 patpat / 主动气泡模型）
    // 连点爆发检测：每次点击即时挥手，静默 tapSettleMs 后按爆发内总点击数一次性分发。
    // 旧实现里双击分支会把计数清零——快速连点每两击就触发一次双击、计数在 0/1/2 间震荡，
    // 「连点 5 次戳烦了」只有按 400ms~4s 间隔慢慢点才可能达成，与「连点」语义矛盾。
    private var burstCount = 0
    private var burstDispatch: Runnable? = null
    private var ambientRunnable: Runnable? = null
    private var greeted = false

    // 待机随机小动作：idle 时每 20~45s 随机挥手一次，打破无限循环待机的机械感
    private var idleActRunnable: Runnable? = null

    // 动画行切换稳定窗口：同一目标行连续 ≥2 次轮询（≈2s）才真正切换，
    // 避免 tool/call ↔ assistant/message 状态抖动导致桌宠频繁换动作
    private var pendingRow = -1
    private var pendingRowCount = 0
    /** 互动动作（点击挥手/连点跳跃/待机挥手）开始时间：保护窗内轮询不抢占动作，避免"点击招手后突然跳起/落地"。 */
    private var lastInteractAt = 0L

    private var currentStyle: String? = null
    /**
     * 当前窗口构建时所用的样式（S1）。
     * 位置偏好的键（pet_x/y 与 overlay_x/y）必须按「这个窗口是哪种样式」来选，
     * 不能按 [bp.overlayStyle()] 的实时值——样式切换后到下一轮轮询生效之间存在
     * 最多一个轮询周期（≤1s）的窗口，此时若发生拖动/落地保存，坐标会写进另一种
     * 样式的键里：桌宠的坐标被写进 overlay_x/y，下次切回状态条就跳到屏幕角落。
     * 同理，show()/showPet() 建窗时各自只认自己的键，才不会互相污染。
     */
    private var builtStyle: String? = null
    private var lastStatus: String? = null
    private var lastText: String? = null
    private var lastProgress: BridgeProgress? = null
    private var lastProgressReceivedWallMs: Long = 0L
    private var lastEvent: String? = null

    private var dragStartX = 0
    private var dragStartY = 0
    private var dragStartTouchX = 0f
    private var dragStartTouchY = 0f
    private var dragMoved = false
    private var downAt = 0L
    // 长按切换样式阈值：原 600ms 与双击窗（400ms）之间留有死区——按住 400~600ms
    // 松手会误触发"单击台词"；压到 350ms 后快速点按归点击、稳住即切换，语义清晰
    private val longPressToggleMs = 350L
    /** 连点爆发判定窗：两次点击间隔 ≤ 此值算同一次连点（也是单击台词的分发节拍延迟）。 */
    private val tapSettleMs = 320L
    /** 触发「被戳烦了」跳起吐槽所需的连点次数。 */
    private val annoyTapCount = 5
    // 略大的拖动阈值：点击时手指微抖（几像素）不误判为拖动，避免误触"轻放/抛出落地"
    private val dragSlop = dp(12)

    // 拖拽抛落物理（参考 codex-pet-live 的 drop/gravity）：松手后抛物线坠落、
    // 撞墙反弹、落地小弹跳后自动走回屏幕侧边待机（抬升避开底部导航）
    private val FALL_GRAVITY = 2400f // px/s²
    private var falling = false
    private var fallVx = 0f
    private var fallVy = 0f
    private var fallBounces = 0
    /** 拖动采样：时间戳用 Long——Float 尾数 24 位，uptime 超 ~4.6h 后毫秒精度丢失，
     *  抛掷速度估算会失真。 */
    private val moveSamples = ArrayDeque<MotionSample>()
    private val fallTicker = object : Runnable {
        override fun run() = stepFall()
    }
    private var walking = false
    private var walkTargetX = 0
    private var walkTargetY = 0
    private val walkTicker = object : Runnable {
        override fun run() = stepWalk()
    }

    /** 悬浮窗统一开关状态：
     *  - 「悬浮窗显示」关闭 → 无论普通还是无障碍通道一律隐藏；
     *  - 无障碍通道 5 秒内刷新过存活时间戳 → 普通悬浮窗让位，避免双窗口叠加。
     *    （旧布尔 a11y_overlay_active 在宿主被杀时回调不执行、陈旧残留且跨重启持久化，
     *     曾让普通通道永久让位 → 双通道全灭；时间戳化后自动过期自愈。） */
    private fun overlayEnabled(): Boolean {
        if (!bp.overlayEnabled()) return false
        // 无障碍通道自己不参与让位；普通通道在 a11y 活跃时让位
        if (windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY &&
            KeepAliveAccessibilityService.shouldYieldToA11y(context)
        ) {
            return false
        }
        return true
    }
    // 偏好读取已迁移至 BridgePrefs（bp）；样式工厂迁移至 OverlayStyle。

    /**
     * 屏幕当前可见（亮屏、非 AOD/息屏、且未锁屏）才允许挂悬浮窗；查询失败按可见处理
     * （宁可多画不可失联）。
     *
     * 息屏指纹界面的两个坑（实测回归）：
     *  - 部分 ROM 的 AOD 会令 PowerManager.isInteractive 报 true（屏微亮），需用
     *    Display 的 DOZE 态兜底——AOD 时 displayState 为 STATE_DOZE/DOZE_SUSPEND；
     *  - 指纹认证窗口会把 KeyguardManager.isKeyguardLocked 短暂翻回 false（设备仍未解锁），
     *    需用 inKeyguardRestrictedInputMode 兜底——锁屏/灭屏期间输入受限恒为 true。
     */
    @Suppress("DEPRECATION") // inKeyguardRestrictedInputMode 于 API 29 起弃用，但覆盖锁屏/灭屏更全，targetSdk 28 下仍可靠
    private fun screenVisible(): Boolean {
        // 记忆化（M7）：本方法每轮轮询（亮屏档位 1s × 两个通道）都会调用，而
        // inKeyguardRestrictedInputMode 是到 KeyguardService 的 binder IPC。
        // 亮屏/锁屏状态变化的时间尺度是秒级，500ms 内复用上次结论即可，
        // 悬浮窗的挂载/移除因此最多延迟半个轮询周期，用户无感。
        val now = android.os.SystemClock.uptimeMillis()
        if (now - screenVisibleAt < SCREEN_VISIBLE_TTL_MS) return screenVisibleCached
        val visible = queryScreenVisible()
        screenVisibleCached = visible
        screenVisibleAt = now
        return visible
    }

    private fun queryScreenVisible(): Boolean = try {
        val pm = systemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val km = systemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val dm = systemService(Context.DISPLAY_SERVICE) as? DisplayManager
        if (pm == null || km == null || dm == null) {
            true
        } else {
            val displayState = dm.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_ON
            val displayOn = displayState == Display.STATE_ON || displayState == Display.STATE_UNKNOWN
            val inputFree = !km.isKeyguardLocked && !km.inKeyguardRestrictedInputMode()
            pm.isInteractive && displayOn && inputFree
        }
    } catch (_: Exception) {
        true
    }

    /** getSystemService 缓存：ContextImpl 内部本有缓存，这里再省一次查找与类型转换。 */
    private fun systemService(name: String): Any? =
        systemServices.getOrPut(name) { context.getSystemService(name) }

    private val systemServices = HashMap<String, Any?>()

    /** 屏幕可见性缓存值与采集时间（主线程专用，无并发）。 */
    private var screenVisibleCached = true
    private var screenVisibleAt = 0L

    private companion object {
        /** 屏幕状态记忆化窗口：远小于轮询间隔变化的时间尺度。 */
        const val SCREEN_VISIBLE_TTL_MS = 500L
        /** 拖动期间轻微变淡，提示窗口正被移动且不遮挡下方内容。 */
        const val DRAG_ALPHA = 0.86f
    }

    fun update(status: String, text: String, event: String? = null, progress: BridgeProgress? = null) {
        lastStatus = status
        lastText = text
        lastEvent = event
        lastProgress = progress
        lastProgressReceivedWallMs = if (progress != null) System.currentTimeMillis() else 0L
        applyPendingPositionReset()
        if (!overlayEnabled()) {
            remove()
            return
        }
        // 锁屏/灭屏（含息屏指纹界面）不显示悬浮窗，避免遮挡系统锁屏界面。
        // 实时查询 KeyguardManager：旧方案依赖无障碍接收器维护的 screen_visible 共享键，
        // a11y 关闭时无人写入 → 门禁失效（锁屏常亮悬浮窗）或残留 false 永久隐藏。
        if (!screenVisible()) {
            remove()
            return
        }
        if (bp.hideWhenIdle() && status == "idle") {
            remove()
            return
        }
        if (requiresOverlayPermission && !Settings.canDrawOverlays(context)) {
            remove()
            return
        }
        val style = bp.overlayStyle()
        if (currentStyle != style) {
            remove()
            currentStyle = style
        }
        if (style == "pet") {
            showPet(status, text, event, progress)
        } else {
            show(status, text, event, progress)
        }
    }

    fun resetDismissed() = bp.resetDismissed()

    /** 悬浮窗是否已挂载（供诊断心跳使用）。 */
    fun hasOverlay(): Boolean = overlayView?.isAttachedToWindow == true

    // ---------------- 状态条模式 ----------------

    private fun show(status: String, text: String, event: String?, progress: BridgeProgress?) {
        if (bp.dismissed()) return
        if (overlayView != null) {
            if (overlayView?.isAttachedToWindow == true) {
                updateText(status, text, event, progress)
                return
            }
            resetViews()
        }
        builtStyle = "pill" // 位置键按本窗口的实际样式选取（S1）
        overlayDot = View(context).apply {
            background = OverlayStyle.circleDrawable(OverlayStyle.statusColor(status))
        }
        overlayText = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFFF2F5FA.toInt())
            includeFontPadding = false
            isSingleLine = bp.displayMode() != "full"
            maxLines = if (bp.displayMode() == "full") 3 else 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.72).toInt()
        }
        overlayView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "dsh 状态条：点击打开 Web，拖动时底部出现垃圾桶，拖上去松手关闭"
            background = OverlayStyle.roundedDrawable(0xDD101722.toInt(), 14, density, 1, 0x33283A55.toInt())
            if (Build.VERSION.SDK_INT >= 21) elevation = dp(6).toFloat()
            setPadding(dp(12), dp(8), dp(6), dp(8))
            addView(overlayDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
            addView(overlayText, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            setOnTouchListener(overlayTouchListener)
        }
        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            OverlayStyle.overlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            x = bp.pillX(dp(10))
            // 默认放低一些，避免覆盖应用标题区（y=80 会遮住主界面标题）
            y = bp.pillY(dp(150))
        }
        val added = overlayView?.let { windows.add(it, overlayParams ?: return@let false) } == true
        if (!added) { resetViews(); return }
        updateText(status, text, event, progress)
    }

    private fun progressElapsedMs(progress: BridgeProgress?): Long {
        if (progress == null || progress.phaseStartedAt <= 0L) return 0L
        // 插件与 Android 同一台机器同一时钟：直接拿当前墙钟减 phaseStartedAt，
        // 这样 PTC 静默执行（没有新子调用）时已用时间也持续增长。
        return (System.currentTimeMillis() - progress.phaseStartedAt).coerceAtLeast(0L)
    }

    private fun updateText(status: String, text: String, event: String?, progress: BridgeProgress?) {
        val tv = overlayText ?: return
        overlayDot?.background = OverlayStyle.circleDrawable(OverlayStyle.statusColor(status))
        overlayView?.background = OverlayStyle.roundedDrawable(
            OverlayStyle.statusBackground(status),
            14,
            density,
            1,
            OverlayStyle.statusBorder(status)
        )
        val full = bp.useFullMode(text)
        tv.text = buildOverlayText(
            status,
            event,
            text,
            bp.showStatus(),
            bp.showLastText(),
            full,
            progress,
            progressElapsedMs(progress)
        )
        tv.isSingleLine = !full
        tv.maxLines = if (full) 3 else 1
    }

    // ---------------- 桌宠模式 ----------------

    private fun showPet(status: String, text: String, event: String?, progress: BridgeProgress?) {
        if (bp.dismissed()) return
        val wantedId = bp.petId()
        val screen = ScreenMetricsReader.read(context)
        // 分辨率/密度不同则按屏幕短边等比适配；两种桌宠共用同一「可见身体高度」基准。
        val wantedHeight = PetDisplaySizing.scaledVisibleHeightDp(bp.petSize(), screen)
        val nativeBody = wantedHeight
        val nativePet = DshGoPetStore.findByOverlayId(context, wantedId)
        val windowBounds = ScreenMetricsReader.readWindowSize(context)
        // 屏幕尺寸进键：旋转/改分辨率/改密度/可用内容区变化后窗口按新尺寸重建，而不是沿用旧像素。
        val reqKey = wantedId + "|" + wantedHeight + "|" + nativeBody + "|" + (nativePet != null) + "|" +
            (nativePet?.meta?.installedAt ?: 0L) + "|" + screen.widthPx + "x" + screen.heightPx + "@" + screen.density +
            "|win" + windowBounds.width + "x" + windowBounds.height
        var carriedPoint: OverlayPoint? = null
        var carriedHome: OverlayPoint? = null
        var oldBounds: OverlaySize? = null
        var oldWindow: OverlaySize? = null
        if (overlayView != null) {
            if (overlayView?.isAttachedToWindow == true) {
                if (petRequestKey == reqKey) {
                    updatePet(status, text, event, progress)
                    return
                }
                // 旋转/分屏/退出分屏：先记住旧窗口的实际锚点再重建，随后按新可用区反向映射，避免跳回竖屏像素或贴错边。
                val oldP = overlayParams
                val oldB = petWindowBounds
                val oldW = petVisualSize
                if (oldP != null && oldB != null && oldW != null && (oldB.width != windowBounds.width || oldB.height != windowBounds.height)) {
                    carriedPoint = OverlayPoint(oldP.x, oldP.y); oldBounds = oldB; oldWindow = oldW
                    val hx = bp.petHomeX(); val hy = bp.petHomeY()
                    if (hx >= 0 && hy >= 0) carriedHome = OverlayPoint(hx, hy)
                }
                // 设置页更换了桌宠、大小或重新安装了当前宠物包：重建窗口
                resetViews()
            } else {
                resetViews()
            }
        }
        builtStyle = "pet"
        val petToAdd: View
        val petW: Int
        val petH: Int
        if (nativePet != null) {
            petView?.stop()
            petView = null
            val view = DshGoPetView(context, nativePet, nativeBody)
            nativePetView = view
            petLoadedId = wantedId
            petSized = SizedAtlas(null, wantedHeight, screen.density)
            petName = nativePet.displayName
            petReplies = listOf(
                "你好呀，我是" + petName + "！",
                "主人，我在呢～",
                "要不要点气泡打开 dsh Web 看看？",
                "今天也要加油哦！",
            )
            petW = view.preferredWidth
            petH = view.preferredHeight
            petToAdd = view
        } else {
            nativePetView?.stop()
            nativePetView = null
            if (petLoadedId != wantedId || !petSized.matches(wantedHeight, screen.density)) {
                val pets = CodexPetStore.scanPets(context)
                val pet = pets.firstOrNull { it.id == wantedId }
                    ?: pets.firstOrNull()
                    ?: CodexPetStore.defaultPet()
                petName = pet.displayName
                petReplies = pet.replies
                val loaded = SizedAtlas(
                    CodexPetStore.openAtlas(context, pet, wantedHeight),
                    wantedHeight,
                    screen.density,
                )
                petSized = if (loaded.valid) loaded else {
                    // 用户包加载失败时回退内置默认；默认图集按「高度 + 密度」缓存，避免每轮重新解码。
                    if (!defaultSized.matches(wantedHeight, screen.density)) {
                        defaultSized = SizedAtlas(
                            CodexPetStore.openAtlas(context, CodexPetStore.defaultPet(), wantedHeight),
                            wantedHeight,
                            screen.density,
                        )
                    }
                    defaultSized
                }
                // 请求键来自偏好而不是实际回退到的默认宠物：缺失的用户包不会导致每轮重建窗口。
                petLoadedId = wantedId
            }
            val atlas = petSized.atlas ?: return
            // 可见身体高度 → 美术像素缩放：只按待机轮廓求解一次，切换动作不改角色大小。
            val idle = atlas.idleBounds().let { if (it.isEmpty) atlas.fullCell() else it }
            val scale = dp(wantedHeight).toFloat() / idle.height.toFloat()
            val pet = PetOverlayView(context, atlas, scale, idle)
            val bounds = pet.currentVisualBounds()
            petH = bounds.height.coerceAtLeast(1)
            petW = bounds.width.coerceAtLeast(1)
            petView = pet
            petToAdd = pet
        }
        petBubble = TextView(context).apply {
            textSize = 12f
            setTextColor(0xFFF2F5FA.toInt())
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = minOf((context.resources.displayMetrics.widthPixels * 0.45).toInt(), dp(230))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = OverlayStyle.roundedDrawable(0xE0101722.toInt(), 12, density, 1, 0x336C8CFF.toInt())
            // 气泡独立成窗（可点）：有临时气泡（点击台词/展开内容）时点击立即收起；无则打开 dsh Web
            setOnClickListener {
                if (transientText != null) cancelTransient() else openWeb()
            }
        }
        // 动画轮廓变化时只调整窗口裁剪与锚点，不重建 View，也不改变角色缩放。
        val visualListener: (VisualBounds) -> Unit = { applyPetVisualBounds(it) }
        when (petToAdd) {
            is PetOverlayView -> petToAdd.setVisualBoundsListener(visualListener)
            is DshGoPetView -> petToAdd.setVisualBoundsListener(visualListener)
        }
        overlayView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            contentDescription = "dsh 桌宠：单击互动，双击展开完整回复，快速连点 5 次它会跳起来吐槽；拖动可扔进底部垃圾桶关闭，长按切回状态条"
            if (Build.VERSION.SDK_INT >= 21) elevation = dp(6).toFloat()
            // 宠物窗只包精灵本体；气泡在独立窗口，空白区域触摸自然透传给下层应用
            addView(petToAdd, LinearLayout.LayoutParams(petW, petH))
            setOnTouchListener(overlayTouchListener)
        }
        var placedPosition = OverlayPoint(0, 0)
        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            OverlayStyle.overlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            // 所有位置/夹紧统一使用旋转后的物理屏幕尺寸；窗口 flag/cutout 模式允许真正到达四边。
            val saved = OverlayPoint(
                bp.petX(windowBounds.width - dp(150)),
                bp.petY(windowBounds.height - dp(420)),
            )
            val rawPosition = if (carriedPoint != null && oldBounds != null && oldWindow != null) {
                OverlayGeometry.remapPosition(carriedPoint, oldBounds, oldWindow, windowBounds, OverlaySize(petW, petH), dp(4))
            } else saved
            val clamped = OverlayGeometry.clampToScreen(
                rawPosition,
                OverlaySize(petW, petH),
                windowBounds,
                dp(4),
            )
            placedPosition = clamped
            x = clamped.x
            y = clamped.y
        }
        val added = overlayView?.let { windows.add(it, overlayParams ?: return@let false) } == true
        if (!added) { resetViews(); return }
        petVisualSize = OverlaySize(petW, petH)
        petWindowBounds = windowBounds
        petRequestKey = reqKey
        // 首次落窗/旋转重映射后的合法坐标立即持久化，后续动画/重启不再用旧方向像素。
        bp.savePetPosition(placedPosition.x, placedPosition.y)
        // 停靠点同样属于旧屏幕坐标系；不迁移的话下一次落地会把右侧误认成左半屏走过去。
        if (carriedHome != null && oldBounds != null && oldWindow != null) {
            val home = OverlayGeometry.remapPosition(carriedHome, oldBounds, oldWindow, windowBounds, OverlaySize(petW, petH), dp(4))
            bp.setPetHome(home.x, home.y)
        }
        updatePet(status, text, event, progress)
    }

    private fun updatePet(status: String, text: String, event: String?, progress: BridgeProgress?) {
        // DSH-Go 原生包直接消费每次轮询信号；Codex 行号稳定窗口只作用于旧图集播放器。
        nativePetView?.onAgentSignal(status, event)
        // 动作稳定窗口：同目标行连续 ≥2 次轮询才切换，避免状态抖动引发频繁变动作
        // （靠边走回待机中不作状态行切换，保持行走动画）
        val target = PetOverlayView.actionRowFor(status, event)
        if (!walking) {
            if (SystemClock.uptimeMillis() - lastInteractAt < 1600L) {
                // 互动动作（挥手/跳跃）表演中：不抢占，改记目标行待播完后再接管
                pendingRow = target
                pendingRowCount = 0
            } else if (target == pendingRow) {
                pendingRowCount++
            } else {
                pendingRow = target
                pendingRowCount = 1
            }
            if (pendingRowCount >= 2) petView?.play(target, "$status|${event ?: ""}")
        }
        petSpeaker.setCurrentPhaseIsPtc(progress?.phase == "ptc")
        petSpeaker.speakForStatus(status, event)
        // TTS 朗读最近输出与气泡显示无关：在气泡分支之外无条件调用，
        // 否则关闭「显示气泡」后 TTS 朗读会一并失效。
        // 用形参 text 而非字段 lastText：二者此刻相等，但形参才是本帧的真实输入，
        // 未来若有人在别处调用 updatePet 也不会错位（M3）。
        petSpeaker.speakContent(text, status, event)
        petSpeaker.speakProgress(status, progress, progressElapsedMs(progress))
        petBubble?.let { bubble ->
            val key = "$status|${event ?: ""}"
            if (transientText != null) {
                if (key == transientKey) return@let // 展开完整内容中且状态未变：保持不动
                cancelTransient() // 状态变化：收起，恢复常规气泡
            }
            val isFinished = status == "finished"
            if (!isFinished) {
                // 离开完成态（新任务/空闲）：重置完成气泡收起标记，下次完成再显示
                completionClearKey = null
                completionClearRunnable?.let { handler.removeCallbacks(it) }
                completionClearRunnable = null
            }
            val bubbleText = buildPetBubbleText(status, text, event, petName, progress, progressElapsedMs(progress))
            when {
                // 完成气泡已到点收起：状态变化前保持收起，不被每轮轮询重新显示
                isFinished && completionClearKey == key -> {
                    bubble.visibility = View.GONE
                    hideBubbleWindow()
                }
                bp.showPetBubble() && bubbleText.isNotBlank() -> {
                    showBubbleWindow()
                    bubble.maxLines = 2
                    bubble.ellipsize = TextUtils.TruncateAt.END
                    bubble.maxWidth = minOf((context.resources.displayMetrics.widthPixels * 0.45).toInt(), dp(230))
                    // 常规两行状态气泡：还原滚动/限高（上一轮可能是可滚动的长文视图）
                    bubble.movementMethod = null
                    bubble.maxHeight = Int.MAX_VALUE
                    bubble.text = bubbleText
                    bubble.visibility = View.VISIBLE
                    if (isFinished) scheduleCompletionClear(key, bubble)
                    relayoutBubble()
                }
                else -> {
                    // 无内容（或关闭气泡）时不显示空框：气泡窗口整体移除，触摸透传
                    bubble.visibility = View.GONE
                    hideBubbleWindow()
                }
            }
            syncBubbleWindow() // 气泡窗独立定位：跟随宠物窗，朝屏幕内侧
            if (!greeted) {
                greeted = true
                if (bp.showPetBubble()) showGreeting()
            }
            if (ambientRunnable == null) scheduleAmbient()
            if (idleActRunnable == null) scheduleIdleAct()
        }
    }

    /**
     * 任务完成后延时自动收起完成气泡（时长可在设置页调，<=0 表示不自动收起）；
     * 期间用户展开完整回复（transient 非空）不打扰。
     */
    private fun scheduleCompletionClear(key: String, bubble: TextView) {
        completionClearKey = key
        completionClearRunnable?.let { handler.removeCallbacks(it) }
        val holdMs = bp.petCompletionHoldMs()
        if (holdMs <= 0L) return // 不自动收起：显示到状态变化为止
        val r = Runnable {
            completionClearRunnable = null
            if (completionClearKey == key && transientText == null) {
                // 清除完成状态：收起气泡，直到状态变化前保持收起
                bubble.visibility = View.GONE
                hideBubbleWindow()
            }
        }
        completionClearRunnable = r
        handler.postDelayed(r, holdMs)
    }

    private fun buildPetBubbleText(
        status: String,
        text: String,
        event: String?,
        name: String,
        progress: BridgeProgress? = lastProgress,
        elapsedMs: Long = progressElapsedMs(progress),
    ): String =
        OverlayText.petBubble(status, text, event, name, bp.showPetName(), bp.showStatus(), bp.showLastText(), progress, elapsedMs)

    /** 气泡独立悬浮窗：显示在宠物窗上方/下方（视空间而定），可点击，贴边时朝屏幕内侧对齐。 */
    private fun showBubbleWindow() {
        if (petBubbleAdded) return
        val b = petBubble ?: return
        petBubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            OverlayStyle.overlayFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            x = 0
            y = 0
        }
        b.visibility = View.VISIBLE
        if (!windows.add(b, petBubbleParams ?: return)) {
            petBubbleAdded = false
            petBubbleParams = null
            return
        }
        petBubbleAdded = true
        b.post { syncBubbleWindow() } // 等首次测量完成后再定位
    }

    /**
     * 文本/样式变更后强制重排并重新定位：WindowManager 下 WRAP_CONTENT 窗口的
     * size 只在 updateViewLayout 时重算，setText 后立刻读 b.height 拿到的是
     * 上一轮的旧值——长文收短时气泡保持旧高度、下半截空白（偶发「气泡远高于
     * 文字」即此）。requestLayout 触发重测量，post 回调等测量完成后再 sync。
     */
    private fun relayoutBubble() {
        val b = petBubble ?: return
        if (!petBubbleAdded) return
        b.requestLayout()
        b.post { syncBubbleWindow() }
    }

    private fun hideBubbleWindow() {
        if (!petBubbleAdded) return
        petBubbleAdded = false
        petBubble?.let { b -> windows.remove(b) }
        petBubbleAdded = false
        petBubbleParams = null
    }


    /**
     * 把当前动画的可见轮廓应用到窗口：裁剪尺寸取 bbox 宽高，底部中心锚点保持不变，
     * 再夹紧在屏内。只在手指未按下且轮廓尺寸真正变化时调用。
     */
    private fun applyPetVisualBounds(bounds: VisualBounds) {
        if (bounds.isEmpty) return
        if (petTouchActive) { pendingPetBounds = bounds; return }
        val view = overlayView ?: return
        val sprite = petView ?: nativePetView ?: return
        val p = overlayParams ?: return
        val current = petVisualSize
        if (current != null && current.width == bounds.width && current.height == bounds.height) return
        // 始终从当前窗口坐标推导脚底，拖动/抛掷/走动后轮廓变化也不会弹回旧位置。
        val bottom = p.y + (current?.height ?: bounds.height)
        val cx = p.x + (current?.width ?: bounds.width) / 2
        val newX = cx - bounds.width / 2
        val newY = bottom - bounds.height
        val clamped = OverlayGeometry.clampToScreen(
            OverlayPoint(newX, newY),
            OverlaySize(bounds.width, bounds.height),
            screenSize(),
            dp(4),
        )
        val lp = (sprite.layoutParams as? LinearLayout.LayoutParams)
            ?: LinearLayout.LayoutParams(bounds.width, bounds.height)
        lp.width = bounds.width
        lp.height = bounds.height
        sprite.layoutParams = lp
        view.requestLayout()
        p.x = clamped.x
        p.y = clamped.y
        windows.update(view, p)
        petVisualSize = OverlaySize(bounds.width, bounds.height)
        view.post { syncBubbleWindow() }
    }
    /** 同步气泡窗位置：优先宠物上方（留 4dp 间距）；上方放不下且下方放得下则翻到下方；
     *  两端都放不下（超长内容）→ 贴上下两端中空间更大的一端并夹紧在屏内（配合限高滚动，
     *  保证全文可读且不再把气泡压到宠物身上）；水平朝屏幕内侧对齐并夹紧在屏内。 */
    private fun syncBubbleWindow() {
        if (!petBubbleAdded) return
        val b = petBubble ?: return
        val p = overlayParams ?: return
        val v = overlayView ?: return
        val pp = petBubbleParams ?: return
        // 轮廓调整后父容器布局可能尚未提交：优先用记录的目标尺寸，避免气泡按旧矩形定位。
        val petW = petVisualSize?.width ?: v.width
        val petH = petVisualSize?.height ?: v.height
        if (petW == 0 || petH == 0) return
        val bw = b.width
        val bh = b.height
        if (bw == 0 || bh == 0) return
        val placement = OverlayGeometry.placeBubble(
            anchor = OverlayPoint(p.x, p.y),
            pet = OverlaySize(petW, petH),
            bubble = OverlaySize(bw, bh),
            screen = screenSize(),
            gap = dp(4),
            margin = dp(8),
        )
        if (pp.x != placement.x || pp.y != placement.y) {
            pp.x = placement.x
            pp.y = placement.y
            windows.update(b, pp)
        }
    }

    /** 点击桌宠本体（参考 codex-pet-live patpat）：每击即时挥手反馈；静默 [tapSettleMs]
     *  后按本次连点爆发的总次数一次性分发：
     *  快速连点 ≥[annoyTapCount] 次 → 被戳烦了跳一下 + 吐槽台词；
     *  双击 → 挥手 + 气泡展开最近完整回复；
     *  其余（单击 / 3~4 击未达阈值）→ 随机台词短气泡。
     *  爆发期间不提前分发台词，计数不会被双击清零——快速连点 5 次稳定可触发。 */
    private fun showTapFeedback(x: Float, y: Float) {
        lastInteractAt = SystemClock.uptimeMillis() // 互动动作保护窗：轮询不抢占挥手/跳跃动画
        if (nativePetView != null) nativePetView?.handleTap(x, y)
        else petView?.play(PetOverlayView.ROW_WAVING)
        burstCount++
        burstDispatch?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            val n = burstCount
            burstCount = 0
            burstDispatch = null
            dispatchTapBurst(n)
        }
        burstDispatch = r
        handler.postDelayed(r, tapSettleMs)
    }

    /** 按一次连点爆发的总点击数分发互动结果。 */
    private fun dispatchTapBurst(n: Int) {
        if (n >= annoyTapCount) {
            if (nativePetView != null) nativePetView?.onRandomReaction("tickle")
            else petView?.play(PetOverlayView.ROW_JUMPING)
            postTransient("主人别戳啦～", 2, 0.6f, 3500L)
            // 互动台词：排队接续即可（APPEND）。旧默认参数是 FLUSH，会把排队中的
            // 正文整队清掉——用户戳一下桌宠，正在朗读的回答就再也不续播了（S4'）。
            petSpeaker.speak("主人别戳啦～", EdgeTts.Mode.APPEND)
            return
        }
        if (n == 2) {
            // 双击：展开完整回复（较长展示，8 秒或状态变化后收起）
            val full = lastText?.takeIf { it.isNotBlank() }
            if (full != null) {
                val dm = context.resources.displayMetrics
                val p = overlayParams
                val petW = overlayView?.width ?: 0
                // 气泡朝屏幕内侧展开：取宠物左右两侧更宽的一侧计算可用宽度。
                // 旧实现只按右侧余量算——宠物贴右边缘时长回复被压成一条窄竖条。
                val spaceLeft = if (p != null) p.x + petW else dm.widthPixels
                val spaceRight = if (p != null) dm.widthPixels - p.x else dm.widthPixels
                val avail = maxOf(spaceLeft, spaceRight) - dp(8)
                // 宽度上限 62% 屏幕，避免长文本把窗口撑得过宽
                val width = minOf((dm.widthPixels * 0.62f).toInt(), avail.coerceAtLeast(dp(140)))
                postTransient(full, 1000, width.toFloat(), 8000L)
            } else {
                val reply = randomPhrase()
                postTransient(reply, 2, 0.6f, 8000L)
                petSpeaker.speak(reply, EdgeTts.Mode.APPEND)
            }
            return
        }
        // 单击（或 3~4 击未达阈值）：随机台词短气泡（快速、不挡视线）
        val quip = randomPhrase()
        postTransient(quip, 2, 0.6f, 5000L)
        petSpeaker.speak(quip, EdgeTts.Mode.APPEND)
    }

    /** 统一气泡临时内容：设置文本与样式，durationMs 后或状态变化时自动收起恢复常规气泡。
     *  maxLines > 2 视为「完整回复」视图：高度封顶半屏 + 手指拖动滚动（否则超屏长文
     *  尾部被截在屏幕外无法阅读）；短台词视图则还原为不可滚动。 */
    private fun postTransient(text: String, maxLines: Int, maxWidth: Float, durationMs: Long) {
        val bubble = petBubble ?: return
        showBubbleWindow() // 即使「显示气泡」关闭，互动台词也以独立气泡窗展示
        cancelTransient()
        val dm = context.resources.displayMetrics
        bubble.maxLines = maxLines
        bubble.ellipsize = if (maxLines > 2) null else TextUtils.TruncateAt.END
        bubble.maxWidth = maxWidth.toInt()
        if (maxLines > 2) {
            bubble.movementMethod = ScrollingMovementMethod()
            bubble.maxHeight = (dm.heightPixels * 0.5f).toInt()
        } else {
            bubble.movementMethod = null
            bubble.maxHeight = Int.MAX_VALUE
        }
        bubble.text = text
        bubble.visibility = View.VISIBLE
        transientText = text
        transientKey = "$lastStatus|${lastEvent ?: ""}"
        val r = Runnable {
            cancelTransient()
            val s = lastStatus
            val t = lastText
            if (s != null && t != null) updatePet(s, t, lastEvent, lastProgress)
        }
        transientRunnable = r
        handler.postDelayed(r, durationMs)
        relayoutBubble() // 大段文本重排后高度变化，等测量完成再定位（旧高度会让气泡悬空）
    }

    private fun cancelTransient() {
        transientRunnable?.let { handler.removeCallbacks(it) }
        transientRunnable = null
        transientText = null
        transientKey = null
    }

    /**
     * 随机台词（L5）：优先宠物包自带的 replies，其次内置短句池，最后兜底固定句。
     * 原实现有两个几乎相同的函数（randomPetPhrase / randomQuip），仅兜底不同，
     * 已合并——冒泡与点击互动共用同一套台词来源。
     */
    private val quipPool = listOf(
        "主人，我在呢～", "怎么啦？", "嘿嘿，戳我干嘛～", "我在认真盯任务呢！", "想我了吗～"
    )

    private fun randomPhrase(): String = when {
        petReplies.isNotEmpty() -> petReplies[Random.nextInt(petReplies.size)]
        quipPool.isNotEmpty() -> quipPool[Random.nextInt(quipPool.size)]
        else -> "主人，我在呢～"
    }

    /** 登场问候一次（参考 codex-pet-live 的 greeting 气泡）。 */
    private fun showGreeting() {
        val name = petName.takeIf { it.isNotBlank() }
        val phrase = if (name != null) "你好呀，我是 $name！" else "你好呀～"
        postTransient(phrase, 2, 0.6f, 4000L)
    }

    /** 闲时主动冒泡（参考 codex-pet-live 的 ambient/scheduled 气泡）：dsh 空闲时
     *  每隔 2.5~5 分钟随机说一句台词，播完恢复状态气泡。 */
    private fun scheduleAmbient() {
        ambientRunnable?.let { handler.removeCallbacks(it) }
        val delay = Random.nextLong(150_000L, 300_000L)
        val r = Runnable {
            maybeShowAmbientBubble()
            scheduleAmbient()
        }
        ambientRunnable = r
        handler.postDelayed(r, delay)
    }

    private fun maybeShowAmbientBubble() {
        if (!bp.showAmbientBubble()) return
        if (lastStatus != "idle") return // 只在闲时冒泡
        if (transientText != null) return
        if (petBubble == null) return
        val phrase = randomPhrase()
        postTransient(phrase, 2, 0.6f, 5000L)
        petSpeaker.speak(phrase, EdgeTts.Mode.APPEND)
    }

    /** 待机随机小动作（参考 codex-pet-live 的随机动作池）：idle 时随机挥手，纯动作不打扰气泡。 */
    private fun scheduleIdleAct() {
        idleActRunnable?.let { handler.removeCallbacks(it) }
        val delay = Random.nextLong(20_000L, 45_000L)
        val r = Runnable {
            maybeIdleAct()
            scheduleIdleAct()
        }
        idleActRunnable = r
        handler.postDelayed(r, delay)
    }

    private fun maybeIdleAct() {
        if (falling || walking) return
        if (lastStatus != "idle") return
        if (petView == null || nativePetView != null) return
        // 只做挥手：一次性动作自动落地，且不干扰后续「完成」跳跃庆祝
        lastInteractAt = SystemClock.uptimeMillis()
        petView?.play(PetOverlayView.ROW_WAVING)
    }

    /**
     * 服务销毁时调用：先同步、幂等地拆除全部窗口和本管理器投递的定时任务，再释放 TTS。
     * 旧实现只释放语音，窗口拆除依赖调用方另发一个异步 remove；引用先置空时该消息会空跑。
     */
    fun release() {
        remove()
        handler.removeCallbacksAndMessages(null)
        petSpeaker.release()
    }

    // ---------------- 公共移除/切换 ----------------

    fun remove() {
        resetViews()
        currentStyle = null
        builtStyle = null
    }

    /** 彻底拆除当前悬浮窗（含窗口移除、动画停止、临时气泡取消），引用全部置空。 */
    private fun resetViews() {
        cancelTransient()
        stopFall()
        stopWalk()
        idleActRunnable?.let { handler.removeCallbacks(it) }
        idleActRunnable = null
        ambientRunnable?.let { handler.removeCallbacks(it) }
        ambientRunnable = null
        greeted = false
        burstCount = 0
        burstDispatch?.let { handler.removeCallbacks(it) }
        burstDispatch = null
        completionClearKey = null
        completionClearRunnable?.let { handler.removeCallbacks(it) }
        completionClearRunnable = null
        petView?.stop()
        nativePetView?.stop()
        nativePetView = null
        petRequestKey = null
        nativeDragActive = false
        petSpeaker.resetTransientState()
        pendingRow = -1
        pendingRowCount = 0
        overlayView?.alpha = 1f
        builtStyle = null // 窗口已拆：后续保存位置须等新窗口重建后重新确定样式（S1）
        overlayView?.let { windows.remove(it) }
        overlayView = null
        overlayText = null
        overlayDot = null
        hideTrash()
        hideBubbleWindow()
        overlayParams = null
        petView = null
        petBubble = null
        petVisualSize = null
        petWindowBounds = null
        pendingPetBounds = null
        petTouchActive = false
    }

    /** 长按切换状态条/桌宠模式，下次状态轮询（≤1s）生效。 */
    private fun toggleStyle() {
        val next = if (bp.overlayStyle() == "pet") "pill" else "pet"
        bp.setOverlayStyle(next)
        remove()
    }


    // ---------------- 样式工具（已迁移 OverlayStyle） ----------------


    // ---------------- 垃圾桶（替代 × 关闭按钮） ----------------

    /** 拖动开始时在屏幕底部显示垃圾桶（不可触摸，不拦截拖动事件）。 */
    private fun showTrash() {
        if (trashShown || !windows.available) return
        val ctx = context
        val size = dp(58)
        val tv = TextView(ctx).apply {
            text = "🗑️"
            textSize = 30f
            gravity = Gravity.CENTER
            background = OverlayStyle.roundedDrawable(0xB3101722.toInt(), 29, density, 2, 0x88FF6C6C.toInt())
            elevation = dp(4).toFloat()
        }
        trashParams = WindowManager.LayoutParams(
            size, size,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            val screen = ScreenMetricsReader.readWindowSize(ctx)
            x = screen.width / 2 - size / 2
            y = screen.height - size - dp(64)
        }
        if (windows.add(tv, trashParams ?: return)) {
            trashView = tv
            trashShown = true
        } else {
            trashView = null
            trashParams = null
        }
    }

    private fun hideTrash() {
        trashShown = false
        trashHovering = false
        trashHoverSince = 0L
        trashView?.let { v -> windows.remove(v) }
        trashView = null
        trashParams = null
    }

    /** 拖动中检测桌宠窗与垃圾桶是否相交：进入悬停开始计时并高亮，离开恢复。 */
    private fun updateTrashHover(p: WindowManager.LayoutParams, v: View) {
        val r = trashParams ?: return
        val hit = p.x < r.x + r.width && p.x + v.width > r.x &&
            p.y < r.y + r.height && p.y + v.height > r.y
        if (hit && !trashHovering) {
            trashHovering = true
            trashHoverSince = SystemClock.uptimeMillis()
            highlightTrash(true)
            v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        } else if (!hit && trashHovering) {
            trashHovering = false
            highlightTrash(false)
        }
    }

    private fun highlightTrash(on: Boolean) {
        val tv = trashView ?: return
        tv.background = if (on) {
            OverlayStyle.roundedDrawable(0xFFD9303E.toInt(), 29, density, 2, 0xFFFF8A8A.toInt())
        } else {
            OverlayStyle.roundedDrawable(0xB3101722.toInt(), 29, density, 2, 0x88FF6C6C.toInt())
        }
        tv.textSize = if (on) 40f else 30f
    }

    private fun openWeb() {
        try {
            context.startActivity(
                Intent(context, WebViewActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
            // Activity 启动失败时静默忽略，保持悬浮窗可用
        }
    }

    private val overlayTouchListener = View.OnTouchListener { _, event ->
        val p = overlayParams ?: return@OnTouchListener false
        if (!windows.available) return@OnTouchListener false
        val view = overlayView ?: return@OnTouchListener false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                petTouchActive = true
                stopFall()
                stopWalk()
                moveSamples.clear()
                downOnPet = isTapOnPet(event.x, event.y)
                nativeDragActive = false
                if (downOnPet && nativePetView != null) nativePetView?.onUserTouchDown(event.x, event.y)
                dragStartX = p.x
                dragStartY = p.y
                dragStartTouchX = event.rawX
                dragStartTouchY = event.rawY
                dragMoved = false
                downAt = SystemClock.uptimeMillis()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                // 从透明留白按下时不进入拖动/垃圾桶，避免“点空白却把桌宠拖走”。
                // 状态条样式整条可点可拖，不受桌宠轮廓限制。
                val petStyle = (builtStyle ?: bp.overlayStyle()) == "pet"
                if (!OverlayGeometry.allowsDrag(if (petStyle) "pet" else "pill", downOnPet)) return@OnTouchListener true
                val dx = event.rawX - dragStartTouchX
                val dy = event.rawY - dragStartTouchY
                if (!dragMoved && (Math.abs(dx) > dragSlop || Math.abs(dy) > dragSlop)) {
                    dragMoved = true
                    if (nativePetView != null) {
                        nativeDragActive = true
                        nativePetView?.onDragStart()
                    }
                    view.alpha = DRAG_ALPHA
                    showTrash() // 开始拖动：屏幕底部出现垃圾桶
                }
                if (dragMoved) {
                    val rawX = dragStartX + dx.toInt()
                    val rawY = dragStartY + dy.toInt()
                    // 新：拖动全过程夹紧，不再允许窗口被拖出屏幕/恢复后找不到。
                    val bounded = if (view.width > 0 && view.height > 0) {
                        OverlayGeometry.clampToScreen(
                            OverlayPoint(rawX, rawY),
                            OverlaySize(view.width, view.height),
                            screenSize(),
                        )
                    } else OverlayPoint(rawX, rawY)
                    p.x = bounded.x
                    p.y = bounded.y
                    moveSamples.addLast(MotionSample(p.x.toFloat(), p.y.toFloat(), SystemClock.uptimeMillis()))
                    val nowMs = SystemClock.uptimeMillis()
                    while (moveSamples.size > 10 || (moveSamples.isNotEmpty() &&
                            nowMs - moveSamples.first().t > 250L)
                    ) {
                        moveSamples.removeFirst()
                    }
                    windows.update(view, p)
                    updateTrashHover(p, view) // 悬停垃圾桶计时（防误关）
                    syncBubbleWindow()
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                stopFall()
                petTouchActive = false
                if (nativeDragActive) {
                    nativeDragActive = false
                    nativePetView?.onDragEnd()
                }
                // 需在垃圾桶上悬停 ≥350ms 才算确认关闭（快速甩过/路过不触发）
                val dropped = dragHoveringLongEnough()
                hideTrash()
                view.alpha = 1f
                if (!dragMoved) {
                    val petStyle = (builtStyle ?: bp.overlayStyle()) == "pet"
                    if (!petStyle) {
                        // 状态条：整条可点开 Web；长按任意位置切回桌宠。
                        if (SystemClock.uptimeMillis() - downAt >= longPressToggleMs) toggleStyle() else openWeb()
                    } else if (downOnPet) {
                        // 桌宠：长按身体切换状态条，短按互动；透明留白不响应。
                        if (SystemClock.uptimeMillis() - downAt >= longPressToggleMs) toggleStyle()
                        else showTapFeedback(event.x, event.y)
                    }
                } else if (dropped) {
                    // 拖进垃圾桶：关闭悬浮窗（下次启动/重置可重新显示）
                    bp.setDismissed(true)
                    remove()
                } else {
                    finishDrag(p, view, estimateThrowSpeed())
                }
                pendingPetBounds?.let { pending -> pendingPetBounds = null; applyPetVisualBounds(pending) }
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                // 系统打断触摸：撤销本次位移回到按下前，清掉垃圾桶与半透明反馈。
                if (nativeDragActive) {
                    nativeDragActive = false
                    nativePetView?.onDragEnd()
                }
                hideTrash()
                view.alpha = 1f
                if (dragMoved) {
                    p.x = dragStartX
                    p.y = dragStartY
                    windows.update(view, p)
                    syncBubbleWindow()
                }
                dragMoved = false
                moveSamples.clear()
                petTouchActive = false
                pendingPetBounds?.let { pending -> pendingPetBounds = null; applyPetVisualBounds(pending) }
                true
            }
            else -> false
        }
    }

    private fun dragHoveringLongEnough(): Boolean =
        trashHovering && SystemClock.uptimeMillis() - trashHoverSince >= 350L

    /**
     * 松手落位策略（从触摸回调里拆出，便于和纯几何测试对应）：
     * 1. 桌宠开启抛落且手势够快 → 沿用抛物线物理；
     * 2. 其余轻放且开启贴边 → 状态条直接靠边，桌宠记录吸附后的停靠点并走过去；
     * 3. 关闭贴边 → 保持原行为：状态条停在原地；桌宠轻放记为家，关闭抛落则只保存位置。
     */
    private fun finishDrag(p: WindowManager.LayoutParams, view: View, throwSpeed: Float) {
        val pet = (builtStyle ?: bp.overlayStyle()) == "pet"
        val screen = screenSize()
        val windowSize = if (view.width > 0 && view.height > 0) OverlaySize(view.width, view.height) else null
        if (pet && bp.petFall() && throwSpeed >= placeSpeedThreshold()) {
            savePosition(p)
            startFallFromDrag(p)
            return
        }
        val snapActive = bp.edgeSnapEnabled() && windowSize != null
        if (pet) {
            if (snapActive) {
                val target = OverlayGeometry.snapToEdge(OverlayPoint(p.x, p.y), windowSize!!, screen, dp(4))
                bp.setPetHome(target.x, target.y)
                // 立即持久化最终停靠点；视觉上仍从松手位置走过去，进程中途被杀也不会留下半路坐标。
                bp.savePetPosition(target.x, target.y)
                petVisualIdle()
                postTransient("我在这里歇会儿～", 2, 0.6f, 3000L)
                walkHome(p)
                view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            } else {
                savePosition(p)
                if (bp.petFall()) {
                    bp.setPetHome(p.x, p.y)
                    petVisualIdle()
                    postTransient("我在这里歇会儿～", 2, 0.6f, 3000L)
                }
            }
        } else if (snapActive) {
            val target = OverlayGeometry.snapToEdge(OverlayPoint(p.x, p.y), windowSize!!, screen, dp(4))
            p.x = target.x
            p.y = target.y
            windows.update(view, p)
            syncBubbleWindow()
            bp.savePillPosition(p.x, p.y)
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        } else {
            savePosition(p)
        }
    }

    /** 所有宠物/气泡/拖拽/坠落/轮廓夹紧共用的旋转感知可用区快照。 */
    private fun screenSize(): OverlaySize = ScreenMetricsReader.readWindowSize(context)

    /** 设置页重置位置后递增序号；下一轮状态更新把当前存活窗口搬回默认点（不改样式/开关）。 */
    private fun applyPendingPositionReset() {
        val seq = bp.positionResetGeneration()
        if (seq == appliedResetSeq) return
        appliedResetSeq = seq
        stopFall()
        stopWalk()
        val p = overlayParams ?: return
        val view = overlayView ?: return
        val style = builtStyle ?: bp.overlayStyle()
        val screen = screenSize()
        val raw = OverlayGeometry.defaultPosition(style, screen, density)
        val target = if (view.width > 0 && view.height > 0) {
            OverlayGeometry.clampToScreen(raw, OverlaySize(view.width, view.height), screen)
        } else raw
        p.x = target.x
        p.y = target.y
        windows.update(view, p)
        if (style == "pet") petVisualIdle()
        // 等 WindowManager 完成本轮布局再定位气泡，避免读取到旧的子 View 尺寸。
        view.post { syncBubbleWindow() }
    }

    private fun savePosition(p: WindowManager.LayoutParams) {
        // 用窗口构建时的样式，而非实时偏好（S1）：见 [builtStyle] 注释
        if ((builtStyle ?: bp.overlayStyle()) == "pet") bp.savePetPosition(p.x, p.y)
        else bp.savePillPosition(p.x, p.y)
    }

    // ---------------- 拖拽抛落物理（参考 codex-pet-live） ----------------

    /** 松开即视为轻放（放置停靠位）的速度阈值（px/s）；低于它不触发坠落。 */
    private fun placeSpeedThreshold(): Float = 320f

    /** 根据最近拖动采样估算松手瞬时速率（px/s），纯几何规则见 OverlayGeometry。 */
    private fun estimateThrowSpeed(): Float = OverlayGeometry.estimateThrowVelocity(moveSamples.toList())

    /** 把当前位置记为桌宠的停靠位（家）。 */
    private fun setHome(x: Int, y: Int) = bp.setPetHome(x, y)

    private fun stopFall() {
        falling = false
        handler.removeCallbacks(fallTicker)
    }

    /** 松手瞬间根据最近拖动采样估算抛出速度，开始抛物线坠落。 */
    private fun startFallFromDrag(p: WindowManager.LayoutParams) {
        val vector = OverlayGeometry.throwVector(moveSamples.toList(), 3200f)
        falling = true
        fallVx = vector?.first ?: 0f
        fallVy = vector?.second ?: 0f
        fallBounces = 0
        handler.removeCallbacks(fallTicker)
        handler.postDelayed(fallTicker, 16L)
    }

    /** 一帧物理：重力下落、空气阻力、撞左右墙反弹、落地小弹跳（最多 2 次）后静止。 */
    private fun stepFall() {
        if (!falling) return
        val p = overlayParams ?: return
        val view = overlayView ?: return
        // WRAP_CONTENT 窗口首帧测量前 width/height 为 0 → floor 会算到屏幕底之外，等下一帧
        val vw = view.width
        val vh = view.height
        if (vw == 0 || vh == 0) {
            handler.postDelayed(fallTicker, 16L)
            return
        }
        val dm = context.resources.displayMetrics
        val dt = 0.016f
        fallVy += FALL_GRAVITY * dt
        fallVx *= 0.998f
        var nx = p.x + fallVx * dt
        var ny = p.y + fallVy * dt
        val right = (dm.widthPixels - vw).toFloat()
        if (nx < 0f) {
            nx = 0f
            fallVx = -fallVx * 0.55f
        }
        if (nx > right) {
            nx = right
            fallVx = -fallVx * 0.55f
        }
        val floor = (dm.heightPixels - vh).toFloat()
        if (ny >= floor) {
            ny = floor
            if (fallVy > 260f && fallBounces < 2) {
                fallVy = -fallVy * 0.38f
                fallVx *= 0.7f
                fallBounces++
                if (nativePetView != null) nativePetView?.onRandomReaction("tickle")
                else petView?.play(PetOverlayView.ROW_JUMPING)
            } else {
                falling = false
                handler.removeCallbacks(fallTicker)
                petVisualIdle()
                walkHome(p) // 落地后自动走回停靠位（家）
                return
            }
        }
        p.x = nx.toInt()
        p.y = ny.toInt()
        windows.update(view, p)
        syncBubbleWindow()
        if (falling) handler.postDelayed(fallTicker, 16L)
    }

    /** 落地后自动走回停靠位（家）：未设置过家时默认停在屏幕最底部（贴地），左右取较近侧边。 */
    /**
     * 落地/贴边后走向停靠位：优先保存的 pet_home；没有时取离当前位置更近的侧边并贴地。
     * 开启贴边后将旧配置里可能位于屏幕中央的家也规范到最近侧边；关闭时只做屏幕内夹紧。
     */
    private fun walkHome(p: WindowManager.LayoutParams) {
        val view = overlayView ?: return
        if (view.width == 0 || view.height == 0) return // 测量未完成：位置未知，不导航
        val screen = screenSize()
        val petSize = OverlaySize(view.width, view.height)
        val storedX = bp.petHomeX()
        val storedY = bp.petHomeY()
        val raw = if (storedX >= 0 && storedY >= 0) {
            OverlayPoint(storedX, storedY)
        } else if (p.x + view.width / 2 < screen.width / 2) {
            OverlayPoint(0, screen.height - view.height)
        } else {
            OverlayPoint(screen.width - view.width, screen.height - view.height)
        }
        val target = if (bp.edgeSnapEnabled()) {
            OverlayGeometry.snapToEdge(raw, petSize, screen, dp(4))
        } else {
            OverlayGeometry.clampToScreen(raw, petSize, screen)
        }
        walkTargetX = target.x
        walkTargetY = target.y
        if (walkTargetX == p.x && walkTargetY == p.y) {
            stopWalk()
            savePosition(p)
            return
        }
        walking = true
        handler.removeCallbacks(walkTicker)
        handler.postDelayed(walkTicker, 16L)
    }

    /** 靠边行走一帧：水平固定步速走向目标边；纵向同速爬升（每帧 ≤4px，与横向一致，
     *  竖向不会比横向快）；横向到位后停止左右跑（竖向剩余行程改用通用跑动动画，
     *  原地攀爬感），到位后停住保存位置。 */
    private fun stepWalk() {
        if (!walking) return
        val p = overlayParams ?: return
        val view = overlayView ?: return
        val dx = walkTargetX - p.x
        val dy = walkTargetY - p.y
        var nx = p.x.toFloat()
        when {
            dx > 4 -> {
                petView?.play(PetOverlayView.ROW_RUNNING_RIGHT)
                nativePetView?.onTransport(dx.toFloat())
                nx = p.x + 4f
            }
            dx < -4 -> {
                petView?.play(PetOverlayView.ROW_RUNNING_LEFT)
                nativePetView?.onTransport(dx.toFloat())
                nx = p.x - 4f
            }
            else -> {
                nx = walkTargetX.toFloat()
                // 横向已到位、竖向仍有行程：用通用跑动动画（方向中性的原地跑/攀爬感），
                // 呼吸 idle 太静态看不出在移动；完全到位后由停住分支切回 idle
                if (Math.abs(dy) > 2) petView?.play(PetOverlayView.ROW_RUNNING)
            }
        }
        val ny = if (Math.abs(dy) <= 2) walkTargetY.toFloat()
        else (p.y + Math.signum(dy.toFloat()) * Math.max(2f, Math.min(Math.abs(dy) * 0.08f, 4f))).toFloat()
        p.x = nx.toInt()
        p.y = ny.toInt()
        windows.update(view, p)
        syncBubbleWindow()
        if (Math.abs(walkTargetX - p.x) <= 4 && Math.abs(walkTargetY - p.y) <= 2) {
            // 真机发现旧容差会在距目标 1~4px 时提前停住并覆盖已保存的精确停靠点；
            // 结束前对齐到整数目标，保证持久化坐标与吸附/家坐标一致。
            p.x = walkTargetX
            p.y = walkTargetY
            windows.update(view, p)
            syncBubbleWindow()
            walking = false
            handler.removeCallbacks(walkTicker)
            pendingRow = -1
            nativePetView?.onTransportEnd()
            petVisualIdle()
            savePosition(p)
            return
        }
        handler.postDelayed(walkTicker, 16L)
    }

    private fun stopWalk() {
        walking = false
        handler.removeCallbacks(walkTicker)
    }

    /** 触点是否落在桌宠本体上（相对悬浮窗根视图坐标）。 */
    private fun petVisualIdle() {
        petView?.play(PetOverlayView.ROW_IDLE)
        nativePetView?.onClearReaction()
    }

    private fun isTapOnPet(x: Float, y: Float): Boolean {
        nativePetView?.let { return it.hitTest(x, y) }
        val pet = petView ?: return false
        return pet.alphaHitTest(x, y)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
