package com.dsh.launcher.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.pet.dshgo.DshGoPetException
import com.dsh.launcher.pet.dshgo.DshGoPetStore
import com.dsh.launcher.pet.dshgo.DshGoPackageValidator
import com.dsh.launcher.pet.workshop.PetWorkshopActivity
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.ui.miuix.components.OverlaySettingsMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent

/**
 * dsh 状态桥接配置页：
 * - 悬浮窗样式（状态条 / 桌宠模式）与桌宠包选择/导入；
 * - 悬浮窗 / 声音 / 通知开关；
 * - 显示内容（状态、最近 AI 输出、紧凑/完整模式）；
 * - 启动/停止桥接服务、授予悬浮窗权限。
 */
class OverlaySettingsActivity : AppCompatActivity() {

    /** 悬浮窗/桥接偏好统一门面；本页不再直接拼 SharedPreferences 键。 */
    private val bp by lazy { BridgePrefs(this) }
    /** 外观实时预览宿主（页签重建会换新 View 树，字段随之更新）。 */
    private var previewView: OverlayPreviewView? = null
    /** 预览图集按「宠物id:高度」缓存，切换开关时无需反复解码精灵表。 */
    private var previewAtlasKey: String? = null
    private var previewAtlas: CodexPetAtlas? = null
    /** TTS 试听结果提示（失败时告知已回退系统引擎，别让用户对着没声音的按钮发愣）。 */
    /** 试听用的系统 TTS（懒初始化，页面销毁时释放）。 */
    private var previewTts: android.speech.tts.TextToSpeech? = null
    /** 本页是否已登记过 EdgeTts 持有者（决定 onDestroy 是否需要 release）。 */
    private var previewBtnUsed = false
    /** 试听状态文案（跨 rebuild 保留：切换引擎/音色会重建 View 树，提示不该被冲掉）。 */
    /** 当前页签仅是本页视图状态，不写入任何设置。 */
    private var activeTab = 0
    /** 导入在后台校验/落盘；界面只展示结果，不把大 zip 读进主线程。 */
    private var importingNative = false
    private var lastImportMessage: String? = null
    private var resumedOnce = false
    private val importExecutor = Executors.newSingleThreadExecutor()
    private var uiOverlay by mutableStateOf(OverlaySettingsUiState())
    private var pendingRemovePetId: String? = null
    private val ttsVoiceNames = linkedMapOf(
        "zh-CN-XiaoxiaoNeural" to "晓晓 · 女声自然",
        "en-US-EmmaMultilingualNeural" to "艾玛 · 中英双语",
        "zh-CN-XiaoyiNeural" to "晓伊 · 女声活泼",
        "zh-CN-YunxiNeural" to "云希 · 男声年轻",
        "zh-CN-YunjianNeural" to "云健 · 男声运动",
        "zh-CN-YunyangNeural" to "云扬 · 男声新闻",
        "zh-CN-liaoning-XiaobeiNeural" to "晓北 · 女声东北",
        "zh-CN-shaanxi-XiaoniNeural" to "晓妮 · 女声陕西",
    )

    private val importPet = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) importFromTree(uri)
    }

    private val importNativeZip = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importDshGoFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        previewView = OverlayPreviewView(this)
        setMiuixContent {
            OverlaySettingsMiuixScreen(
                state = uiOverlay, preview = previewView!!,
                onBack = { finish() },
                onTab = { tab -> activeTab = tab.coerceIn(0, 2); reloadUi(); refreshPermissionHint() },
                onStyle = { setStyle(it) },
                onPetSize = { bp.setPetSize(it); rebuild() },
                onHold = { bp.setPetCompletionHoldMs(it); reloadUi() },
                onToggle = { key, value -> setToggle(key, value) },
                onSelectPet = { id -> bp.setPetId(id); rebuild() },
                onRemovePet = { id -> removeNativePet(id) },
                onWorkshop = { startActivity(Intent(this@OverlaySettingsActivity, PetWorkshopActivity::class.java)) },
                onImportNative = {
                    if (!importingNative) importNativeZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                },
                onImportLegacy = { importPet.launch(null) },
                onRefreshPets = { rebuild() },
                onResetPositions = {
                    bp.resetPositions()
                    com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("已恢复状态条和桌宠的默认位置")
                },
                onStartService = { startBridgeService() },
                onStopService = { StatusBridgeService.stop(this) },
                onGrantOverlay = { openOverlaySettings() },
                onGrantBattery = { openBatteryOptimizationSettings() },
                onA11ySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                onA11yFix = { repairA11yChannel() },
                onOpenWeb = { startActivity(Intent(this@OverlaySettingsActivity, WebViewActivity::class.java)) },
                onTtsEngine = { next -> if (bp.ttsEngine() != next) { bp.setTtsEngine(next); rebuild() } },
                onTtsVoice = { id -> bp.setTtsEdgeVoice(id); reloadUi() },
                onPreviewVoice = { previewTtsVoice() },
                onKeepAlive = { minutes -> bp.setIdleKeepAliveMinutes(minutes); PowerGovernor.setIdleKeepAliveMinutes(minutes); reloadUi() },
                onDismissConfirm = { uiOverlay = uiOverlay.copy(confirm = null); pendingRemovePetId = null },
                onAcceptConfirm = { acceptOverlayConfirm() },
                onAlternateConfirm = { uiOverlay = uiOverlay.copy(confirm = null); startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            )
        }
        rebuild()
        refreshPermissionHint()
        refreshOverlayPreview()
    }

    private fun refreshOverlayPreview() {
        val preview = previewView ?: return
        // 预览与悬浮窗共用同一套分辨率适配，避免「设置里看着合适、桌面却过大/过小」。
        val screen = ScreenMetricsReader.read(this)
        if (bp.overlayStyle() == "pet") {
            val native = DshGoPetStore.findByOverlayId(this, bp.petId())
            if (native != null) {
                val bodyDp = PetDisplaySizing.scaledVisibleHeightDp(bp.petSize(), screen)
                val sample = "正在分析项目结构并整理下一步修改建议。"
                val bubble = OverlayText.petBubble(
                    "running", sample, "tool/call", native.displayName,
                    bp.showPetName(), bp.showStatus(), bp.showLastText()
                )
                preview.showDshGoPet(native, bodyDp, bubble, bp.showPetBubble())
                return
            }
            val pets = CodexPetStore.scanPets(this)
            val pet = pets.firstOrNull { it.id == bp.petId() } ?: pets.firstOrNull() ?: CodexPetStore.defaultPet()
            val heightDp = PetDisplaySizing.scaledVisibleHeightDp(bp.petSize(), screen)
            val key = pet.id + ":" + heightDp + "@" + screen.density
            val atlas = if (previewAtlasKey == key) previewAtlas else {
                CodexPetStore.openAtlas(this, pet, heightDp)?.also {
                    previewAtlasKey = key
                    previewAtlas = it
                }
            }
            val sample = "正在分析项目结构并整理下一步修改建议。"
            val bubble = OverlayText.petBubble(
                "running", sample, "tool/call", pet.displayName,
                bp.showPetName(), bp.showStatus(), bp.showLastText()
            )
            preview.showPet(atlas, heightDp, bubble, bp.showPetBubble())
        } else {
            val sample = "正在分析项目结构并整理下一步修改建议，稍后会给出完整的重构方案与验证结果。"
            preview.showPill(
                "running", sample, "tool/call", bp.showStatus(), bp.showLastText(), bp.useFullMode(sample)
            )
        }
    }

    private fun setStyle(style: String) {
        bp.setOverlayStyle(style)
        rebuild()
    }

    private fun rebuild() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            reloadUi()
            refreshOverlayPreview()
        }
    }

    /** 从 BridgePrefs 和磁盘宠物列表重建 Compose 状态，不重建 Activity 或 View。 */
    private fun reloadUi() {
        val old = uiOverlay
        val selected = bp.petId()
        val legacy = CodexPetStore.scanPets(this).map { pet ->
            val meta = listOf(pet.description, pet.author, pet.version).filter { it.isNotBlank() }.joinToString(" · ")
            OverlayPetRowUi(pet.id, pet.displayName, meta, false)
        }
        val native = DshGoPetStore.scan(this).map { pet ->
            val version = pet.meta?.version?.let { "v$it · " } ?: ""
            OverlayPetRowUi(pet.overlayId, pet.displayName, "DSH-Go 原生 · ${pet.manifest.author} · ${pet.manifest.license} · ${version}长按或点移除", true)
        }
        val voice = bp.ttsEdgeVoice()
        uiOverlay = OverlaySettingsUiState(
            activeTab = activeTab,
            style = bp.overlayStyle(),
            petSize = bp.petSize(),
            showPetBubble = bp.showPetBubble(),
            petTts = bp.petTts(),
            showPetName = bp.showPetName(),
            showAmbientBubble = bp.showAmbientBubble(),
            petFall = bp.petFall(),
            petCompletionHoldMs = bp.petCompletionHoldMs(),
            pets = legacy + native,
            selectedPetId = selected,
            edgeSnap = bp.edgeSnapEnabled(),
            overlayEnabled = bp.overlayEnabled(),
            showStatus = bp.showStatus(),
            showLastText = bp.showLastText(),
            hideWhenIdle = bp.hideWhenIdle(),
            displayModeAuto = bp.displayModeAuto(),
            displayModeFull = bp.displayModeFull(),
            soundEnabled = bp.soundEnabled(),
            notifyEnabled = bp.notifyEnabled(),
            ttsEngine = bp.ttsEngine(),
            ttsVoice = voice,
            ttsVoiceLabel = ttsVoiceNames[voice] ?: voice,
            idleKeepAliveMinutes = bp.idleKeepAliveMinutes(PowerGovernor.DEFAULT_IDLE_KEEPALIVE_MIN),
            permissionHint = old.permissionHint, permissionTone = old.permissionTone,
            importHint = lastImportMessage ?: old.importHint, previewStatus = old.previewStatus, previewTone = old.previewTone,
            importingNative = importingNative, confirm = old.confirm,
        )
    }

    private fun setToggle(key: OverlayToggle, value: Boolean) {
        var previewChanged = false
        when (key) {
            OverlayToggle.PET_BUBBLE -> { bp.setShowPetBubble(value); previewChanged = true }
            OverlayToggle.PET_TTS -> bp.setPetTts(value)
            OverlayToggle.PET_NAME -> { bp.setShowPetName(value); previewChanged = true }
            OverlayToggle.AMBIENT -> bp.setShowAmbientBubble(value)
            OverlayToggle.PET_FALL -> bp.setPetFall(value)
            OverlayToggle.EDGE_SNAP -> { bp.setEdgeSnapEnabled(value); previewChanged = true }
            OverlayToggle.OVERLAY -> {
                bp.setOverlayEnabled(value)
                if (value) BridgePrefs(this).resetDismissed()
            }
            OverlayToggle.SHOW_STATUS -> { bp.setShowStatus(value); previewChanged = true }
            OverlayToggle.SHOW_LAST_TEXT -> { bp.setShowLastText(value); previewChanged = true }
            OverlayToggle.HIDE_IDLE -> bp.setHideWhenIdle(value)
            OverlayToggle.AUTO_MODE -> { bp.setDisplayModeAuto(value); previewChanged = true }
            OverlayToggle.FULL_MODE -> { bp.setDisplayModeFull(value); previewChanged = true }
            OverlayToggle.SOUND -> bp.setSoundEnabled(value)
            OverlayToggle.NOTIFY -> bp.setNotifyEnabled(value)
        }
        reloadUi()
        if (previewChanged) refreshOverlayPreview()
    }

    private fun startBridgeService() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 200)
        StatusBridgeService.resetDismissed(this)
        StatusBridgeService.start(this)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= 23 && !pm.isIgnoringBatteryOptimizations(packageName)) {
            setPermissionHint("⚠ 建议开启“忽略电池优化”，否则后台可能被系统杀死", OverlayTone.WARNING)
        }
    }

    private fun removeNativePet(id: String) {
        val pet = DshGoPetStore.findByOverlayId(this, id) ?: return
        pendingRemovePetId = id
        uiOverlay = uiOverlay.copy(confirm = OverlayConfirmUi(
            OverlayConfirmKind.REMOVE_NATIVE_PET, "移除「${pet.displayName}」？",
            "将删除应用私有目录里的已导入原生宠物包" + (if (bp.petId() == id) "；当前正在使用，移除后会切回默认桌宠。" else "。"),
            "移除",
        ))
    }

    private fun acceptOverlayConfirm() {
        val request = uiOverlay.confirm ?: return
        uiOverlay = uiOverlay.copy(confirm = null)
        when (request.kind) {
            OverlayConfirmKind.REMOVE_NATIVE_PET -> {
                val id = pendingRemovePetId ?: return
                pendingRemovePetId = null
                val pet = DshGoPetStore.findByOverlayId(this, id)
                val wasSelected = bp.petId() == id
                val ok = DshGoPetStore.delete(this, id)
                if (wasSelected && ok) bp.setPetId(CodexPetStore.DEFAULT_PET_ID)
                lastImportMessage = if (ok) "已移除原生宠物：${pet?.displayName ?: id}" else "无法移除：文件可能已经被删除"
                rebuild()
            }
            OverlayConfirmKind.A11Y_FIX -> {
                val command = "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cb.setPrimaryClip(android.content.ClipData.newPlainText("adb", command))
                setPermissionHint("✓ 命令已复制，电脑执行后再点「一键修复」", OverlayTone.SUCCESS)
            }
        }
    }

    private fun previewTtsVoice() {
        val v = bp.ttsEdgeVoice()
        setPreviewStatus("正在合成…", OverlayTone.MUTED)
        if (!previewBtnUsed) {
            previewBtnUsed = true
            EdgeTts.init(this) { text, flush ->
                runOnUiThread {
                    setPreviewStatus("在线合成失败，已回退系统引擎播放（检查网络）", OverlayTone.WARNING)
                    speakFallback(text, flush)
                }
            }
        }
        EdgeTts.enqueue("你好，这是当前的语音效果。", v, EdgeTts.Mode.FLUSH)
    }

    private fun setPermissionHint(text: String, tone: OverlayTone) {
        uiOverlay = uiOverlay.copy(permissionHint = text, permissionTone = tone)
    }

    private fun setImportHint(text: String?) {
        lastImportMessage = text
        uiOverlay = uiOverlay.copy(importHint = text)
    }

    private fun setPreviewStatus(text: String, tone: OverlayTone) {
        uiOverlay = uiOverlay.copy(previewStatus = text, previewTone = tone)
    }

    private fun importDshGoFromUri(uri: Uri) {
        if (importingNative) return
        importingNative = true
        lastImportMessage = "正在读取并校验 DSH-Go 宠物包…"
        rebuild()
        importExecutor.execute {
            var temp: File? = null
            val result = try {
                temp = File(cacheDir, "dshgo-import-" + UUID.randomUUID().toString() + ".zip")
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("无法打开所选文件")
                input.use { src ->
                    temp.outputStream().use { dst ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > DshGoPackageValidator.MAX_ARCHIVE_BYTES) {
                                throw IllegalStateException("宠物包超过 64 MiB 上限")
                            }
                            dst.write(buf, 0, n)
                        }
                    }
                }
                val pet = DshGoPetStore.installLocalZip(applicationContext, temp)
                "✓ 已导入「" + pet.displayName + "」。可在桌宠列表中选择，导入的包只保存在应用私有目录。"
            } catch (e: DshGoPetException) {
                "导入失败：" + e.message + if (e.hint.isNotBlank()) "。建议：" + e.hint else ""
            } catch (e: Exception) {
                "导入失败：" + (e.message ?: "无法读取所选文件")
            } finally {
                temp?.delete()
            }
            runOnUiThread {
                importingNative = false
                lastImportMessage = result
                if (!isFinishing && !isDestroyed) rebuild()
            }
        }
    }

    /** 从 SAF 树导入桌宠包：所选文件夹本身或其一子文件夹含 pet.json 即视为一个桌宠包。 */
    private fun importFromTree(uri: Uri) {
        val root = DocumentFile.fromTreeUri(this, uri)
        if (root == null) {
            setImportHint("无法读取所选文件夹")
            return
        }
        val candidates = mutableListOf<DocumentFile>()
        if (root.findFile("pet.json") != null) candidates.add(root)
        root.listFiles().forEach { child ->
            if (child.isDirectory && child.findFile("pet.json") != null) candidates.add(child)
        }
        val imported = mutableListOf<String>()
        for (dir in candidates) {
            val name = sanitizeFileName(dir.name ?: "pet")
            val targetDir = File(filesDir, "${CodexPetStore.DIR_NAME}/$name")
            val petJson = dir.findFile("pet.json") ?: continue
            if (!targetDir.exists() && !targetDir.mkdirs()) continue
            copyDocFile(petJson, File(targetDir, "pet.json"))
            for (ext in listOf("webp", "png")) {
                dir.findFile("spritesheet.$ext")?.let {
                    copyDocFile(it, File(targetDir, "spritesheet.$ext"))
                }
            }
            imported.add(name)
        }
        if (imported.isNotEmpty()) lastImportMessage = "已导入旧 Codex 桌宠：" + imported.joinToString("、")
        else lastImportMessage = "所选文件夹里没有找到 pet.json"
        rebuild()
        setImportHint(if (imported.isNotEmpty()) {
            "已导入：${imported.joinToString("、")}"
        } else {
            "未找到含 pet.json 的桌宠包"
        })
    }

    private fun copyDocFile(src: DocumentFile, dst: File) {
        try {
            contentResolver.openInputStream(src.uri)?.use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            // 单文件拷贝失败不中断其它文件
        }
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun refreshPermissionHint() {
        val can = Settings.canDrawOverlays(this)
        val a11yEnabled = KeepAliveAccessibilityService.isEnabledInSystemSettings(this)
        val a11yFresh = a11yEnabled && KeepAliveAccessibilityService.isA11yActiveForDiag(this)
        val overlayPart = if (can) "✓ 悬浮窗权限已授予" else "⚠ 未授予悬浮窗权限，悬浮窗不会显示"
        val a11yPart = when {
            !a11yEnabled -> "无障碍通道未开启（可选，强烈推荐）"
            a11yFresh -> "✓ 无障碍通道已连接"
            else -> "⚠ 无障碍已开启但未连接（可点下方「一键修复」，或到系统设置关闭再打开）"
        }
        val tone = when {
            !can -> OverlayTone.WARNING
            a11yEnabled && !a11yFresh -> OverlayTone.WARNING
            can || a11yFresh -> OverlayTone.SUCCESS
            else -> OverlayTone.MUTED
        }
        setPermissionHint("$overlayPart\n$a11yPart", tone)
    }

    /**
     * 一键修复无障碍通道：应用被杀后 ROM 可能保持「开关已登记、服务未连接」的死状态。
     * 已授予 WRITE_SECURE_SETTINGS（adb 一次性授权）时直接重置服务强制系统重绑；
     * 否则弹出引导（展示可复制的授权命令 + 跳转系统无障碍设置手动开关）。
     */
    private fun repairA11yChannel() {
        val granted = try {
            checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
        if (granted) {
            setPermissionHint("正在重置无障碍服务…", OverlayTone.MUTED)
            Thread {
                val ok = KeepAliveAccessibilityService.repairViaSecureSettings(this)
                runOnUiThread {
                    if (ok) {
                        setPermissionHint("✓ 已重置无障碍服务，系统将在数秒内重新连接；若悬浮窗仍未出现请稍候或重启应用", OverlayTone.SUCCESS)
                    } else {
                        setPermissionHint("⚠ 重置失败，请到系统无障碍设置手动关闭再打开", OverlayTone.WARNING)
                    }
                }
            }.start()
        } else {
            uiOverlay = uiOverlay.copy(confirm = OverlayConfirmUi(
                OverlayConfirmKind.A11Y_FIX,
                "一键修复需要一次授权",
                "修复原理：把本应用的无障碍服务从系统设置中摘除再写回，强制系统重新绑定。\n\n" +
                    "需要电脑执行一次 adb 授权（永久有效）：\n" +
                    "adb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS\n\n" +
                    "未授权也可手动修复：到系统无障碍设置把本服务关闭再打开。",
                "复制命令",
                "打开无障碍设置",
            ))
        }
    }

    private fun openOverlaySettings() {
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                startActivity(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
        }
    }

    private fun openBatteryOptimizationSettings() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= 23 && !pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                ))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        } else {
            setPermissionHint("✓ 已忽略电池优化", OverlayTone.SUCCESS)
        }
    }

    /** 试听失败时回退系统 TTS。 */
    private fun speakFallback(text: String, flush: Boolean) {
        val queueMode = if (flush) android.speech.tts.TextToSpeech.QUEUE_FLUSH
        else android.speech.tts.TextToSpeech.QUEUE_ADD
        val existing = previewTts
        if (existing != null) {
            runCatching { existing.speak(text, queueMode, null, "dsh_preview") }
            return
        }
        // 初始化是异步的：回调里的 speak 才是安全的第一句；若回调前已销毁则跳过
        var pending: String? = text
        previewTts = android.speech.tts.TextToSpeech(this) { status: Int ->
            val tts = previewTts
            if (tts != null && status == android.speech.tts.TextToSpeech.SUCCESS) {
                val ok = tts.isLanguageAvailable(java.util.Locale.CHINA)
                tts.setLanguage(
                    if (ok >= android.speech.tts.TextToSpeech.LANG_AVAILABLE) java.util.Locale.CHINA
                    else java.util.Locale.getDefault()
                )
                pending?.let { runCatching { tts.speak(it, queueMode, null, "dsh_preview") } }
                pending = null
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionHint()
        // 从创意工坊返回后刷新已安装宠物列表与预览；首次进入由 onCreate 构建。
        if (resumedOnce) rebuild() else resumedOnce = true
    }

    override fun onDestroy() {
        // 试听登记过 EdgeTts 持有者：不 release 会永久占着计数，
        // 让真正该停机的通道停机失效（S2）
        if (previewBtnUsed) {
            previewBtnUsed = false
            EdgeTts.release()
        }
        runCatching { previewTts?.shutdown() }
        previewTts = null
        previewView = null
        previewAtlas = null
        previewAtlasKey = null
        importExecutor.shutdownNow()
        super.onDestroy()
    }

}
