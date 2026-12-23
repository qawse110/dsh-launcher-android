package com.dsh.launcher.pet.workshop

import android.app.AlertDialog
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.dsh.launcher.overlay.BridgePrefs
import com.dsh.launcher.pet.dshgo.DshGoInstallMeta
import com.dsh.launcher.pet.dshgo.DshGoInstalledPet
import com.dsh.launcher.pet.dshgo.DshGoPetException
import com.dsh.launcher.pet.dshgo.DshGoPetStore
import com.dsh.launcher.pet.dshgo.DshGoReplaceConflict
import com.dsh.launcher.ui.Ui
import com.dsh.launcher.ui.miuix.components.PetWorkshopMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 只读公开宠物创意工坊：目录/搜索/预览缩略图/下载校验与安装，不包含账号或投稿功能。 */
class PetWorkshopActivity : AppCompatActivity() {
    private lateinit var repo: WorkshopRepository
    private val io = Executors.newFixedThreadPool(2)
    private val thumbs = Executors.newFixedThreadPool(3)
    private val destroyed = AtomicBoolean(false)
    private val cancelDownload = AtomicBoolean(false)

    private var catalog: WorkshopCatalog? = null
    @Volatile private var catalogFetchedAt = 0L
    private var query = ""
    private var category = "全部"
    private var refreshing = false
    private var installingKey: String? = null
    private var pendingDownload: DownloadedWorkshopZip? = null
    private var selectedCategoryChip: String = "全部"

    private var workshopUi by mutableStateOf(WorkshopUiState())
    private var pendingConfirmEntry: WorkshopEntry? = null
    private val previewBitmaps = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()
    private val previewFailed = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private var statusView: TextView? = null
    private var progressView: ProgressBar? = null
    private var cancelButton: Button? = null
    private var listContainer: LinearLayout? = null
    private var chipsContainer: LinearLayout? = null
    private var countView: TextView? = null
    private var root: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = WorkshopRepository.forContext(applicationContext)
        val cached = repo.readCache()
        if (cached != null) {
            catalog = cached.catalog
            catalogFetchedAt = cached.fetchedAt
        }
        setMiuixContent {
            PetWorkshopMiuixScreen(
                state = workshopUi,
                onBack = { finish() },
                onRefresh = { refreshCatalog() },
                onQueryChange = { value -> query = value; rebuildList() },
                onCategory = { value -> category = value; bindCatalog() },
                onCancel = { cancelCurrentDownload() },
                onInstall = { key ->
                    catalog?.petEntries()?.firstOrNull { it.key == key }?.let { entry ->
                        if (installingKey == null) confirmAndInstall(entry)
                    }
                },
                onLoadPreview = { key -> loadWorkshopPreview(key) },
                onDismissConfirm = { dismissWorkshopConfirm() },
                onAcceptConfirm = { acceptWorkshopConfirm() },
            )
        }
        if (catalog != null) {
            showStatus("已显示本地缓存目录，正在检查公开目录更新…", Ui.TEXT_SECONDARY)
            bindCatalog()
        } else {
            showStatus("正在获取公开宠物目录…", Ui.TEXT_SECONDARY)
        }
        refreshCatalog()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun showStatus(message: String, color: Int = Ui.TEXT_SECONDARY) {
        val tone = when (color) {
            Ui.SUCCESS -> WorkshopTone.SUCCESS
            Ui.WARNING -> WorkshopTone.WARNING
            Ui.DANGER -> WorkshopTone.ERROR
            Ui.BRAND -> WorkshopTone.ACCENT
            else -> WorkshopTone.MUTED
        }
        runOnUiThread {
            if (destroyed.get()) return@runOnUiThread
            workshopUi = workshopUi.copy(status = message, tone = tone)
        }
    }

    private fun refreshCatalog() {
        if (refreshing) return
        refreshing = true
        runOnUiThread { if (!destroyed.get()) workshopUi = workshopUi.copy(refreshing = true) }
        showStatus(if (catalog == null) "正在获取能力信息与公开目录…" else "正在检查公开目录更新…", Ui.TEXT_SECONDARY)
        io.execute {
            val result = repo.refreshCatalog()
            runOnUiThread {
                refreshing = false
                if (destroyed.get()) return@runOnUiThread
                workshopUi = workshopUi.copy(refreshing = false)
                if (destroyed.get()) return@runOnUiThread
                val fresh = result.cached
                if (fresh != null) {
                    catalog = fresh.catalog
                    catalogFetchedAt = fresh.fetchedAt
                    bindCatalog()
                }
                val error = result.error
                if (error == null) {
                    val count = catalog?.petEntries()?.size ?: 0
                    showStatus("已加载公开目录：当前列出 " + count + " 个宠物源条目（含撤回/屏蔽记录）。", Ui.SUCCESS)
                } else if (fresh != null) {
                    showStatus("目录更新失败，继续使用本地缓存：" + error, Ui.WARNING)
                } else {
                    showStatus("目录加载失败：" + error + "。请检查网络后重试。", Ui.DANGER)
                }
            }
        }
    }

    private fun bindCatalog() {
        val entries = catalog?.petEntries().orEmpty()
        val categories = LinkedHashSet<String>()
        categories.add("全部")
        for (e in entries) if (e.category.isNotBlank()) categories.add(e.category)
        if (category !in categories) category = "全部"
        workshopUi = workshopUi.copy(categories = categories.toList(), category = category)
        rebuildList()
    }

    private fun rebuildList() {
        if (destroyed.get()) return
        val entries = catalog?.petEntries().orEmpty()
        val categories = LinkedHashSet<String>()
        categories.add("全部")
        for (e in entries) if (e.category.isNotBlank()) categories.add(e.category)
        if (category !in categories) category = "全部"
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = entries.filter { e ->
            val catOk = category == "全部" || e.category == category
            val hay = (e.title() + " " + e.titleEn + " " + e.author + " " + e.category + " " + e.tags.joinToString(" ") + " " + e.id).lowercase(Locale.ROOT)
            catOk && (q.isEmpty() || q in hay)
        }
        val installed = DshGoPetStore.scan(this)
        val selectedId = BridgePrefs(this).petId()
        val rows = filtered.map { entry ->
            val isInstalled = installed.any {
                it.meta?.workshopItemId == entry.id && it.meta?.version == entry.version && it.meta?.sha256 == entry.sha256
            }
            val isSelected = installed.any {
                it.meta?.workshopItemId == entry.id && it.meta?.version == entry.version &&
                    it.meta?.sha256 == entry.sha256 && it.overlayId == selectedId
            }
            WorkshopEntryUi(
                key = entry.key,
                id = entry.id,
                title = entry.title(),
                meta = buildString {
                    if (entry.author.isNotBlank()) append("作者 ").append(entry.author)
                    if (entry.category.isNotBlank()) { if (isNotEmpty()) append(" · "); append(entry.category) }
                    if (entry.license.isNotBlank()) { if (isNotEmpty()) append(" · "); append(entry.license) }
                },
                details = "v" + entry.version + " · " +
                    String.format(Locale.ROOT, "%.1f MiB", entry.size / 1048576.0) +
                    " · id " + entry.id + if (entry.tags.isNotEmpty()) " · " + entry.tags.joinToString(" ") else "",
                installed = isInstalled,
                selected = isSelected,
                installing = installingKey == entry.key,
                previewBitmap = previewBitmaps[entry.key],
                previewLoaded = previewBitmaps.containsKey(entry.key) || previewFailed.contains(entry.key) || entry.preview == null,
            )
        }
        workshopUi = workshopUi.copy(
            query = query,
            category = category,
            categories = categories.toList(),
            countText = "匹配 ${filtered.size} / ${entries.size} 个公开来源条目 · 只读公示信息",
            loading = catalog == null,
            busy = installingKey != null,
            entries = rows,
        )
    }

    private fun loadWorkshopPreview(key: String) {
        if (destroyed.get()) return
        val entry = catalog?.petEntries()?.firstOrNull { it.key == key } ?: return
        if (entry.preview == null || previewBitmaps.containsKey(key) || previewFailed.contains(key)) return
        val descriptor = entry.preview
        thumbs.execute {
            val bitmap: Bitmap? = try { repo.loadPreviewBitmap(descriptor, 144) } catch (_: Exception) { null }
            runOnUiThread {
                if (destroyed.get()) return@runOnUiThread
                if (bitmap != null) previewBitmaps[key] = bitmap else previewFailed.add(key)
                rebuildList()
            }
        }
    }

    private fun emptyCard(title: String, detail: String): View = Ui.card(this).apply {
        addView(LinearLayout(this@PetWorkshopActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
            addView(TextView(this@PetWorkshopActivity).apply {
                text = title
                textSize = 14f
                setTextColor(Ui.TEXT_PRIMARY)
            })
            addView(TextView(this@PetWorkshopActivity).apply {
                text = detail
                textSize = 12f
                setTextColor(Ui.TEXT_SECONDARY)
                setPadding(0, dp(4), 0, 0)
            })
        })
    }

    private fun buildEntryCard(entry: WorkshopEntry, installed: List<DshGoInstalledPet>, selectedId: String): View {
        val card = Ui.card(this, background = Ui.SURFACE_CONTAINER)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val isInstalled = installed.any { it.meta?.workshopItemId == entry.id && it.meta?.version == entry.version && it.meta?.sha256 == entry.sha256 }
        val isSelected = installed.any { it.meta?.workshopItemId == entry.id && it.meta?.version == entry.version && it.meta?.sha256 == entry.sha256 && it.overlayId == selectedId }
        val thumb = ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setBackgroundColor(Ui.SURFACE_INPUT)
            contentDescription = entry.title() + " 的预览图"
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        row.addView(thumb, LinearLayout.LayoutParams(dp(72), dp(72)).apply { rightMargin = dp(11) })
        if (entry.preview != null) {
            val descriptor = entry.preview
            thumb.tag = entry.key
            thumbs.execute {
                val bitmap: Bitmap? = try { repo.loadPreviewBitmap(descriptor, 144) } catch (_: Exception) { null }
                runOnUiThread {
                    if (destroyed.get()) return@runOnUiThread
                    if (thumb.tag == entry.key) {
                        if (bitmap != null) thumb.setImageBitmap(bitmap)
                        else thumb.setImageResource(android.R.drawable.ic_menu_gallery)
                    }
                }
            }
        } else {
            thumb.setImageResource(android.R.drawable.ic_menu_gallery)
            thumb.contentDescription = entry.title() + "，无公开预览图"
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(TextView(this).apply {
            text = entry.title()
            textSize = 15.5f
            setTextColor(Ui.TEXT_PRIMARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val meta = buildString {
            if (entry.author.isNotBlank()) append("作者 ").append(entry.author)
            if (entry.category.isNotBlank()) { if (isNotEmpty()) append(" · "); append(entry.category) }
            if (entry.license.isNotBlank()) { if (isNotEmpty()) append(" · "); append(entry.license) }
        }
        if (meta.isNotBlank()) body.addView(TextView(this).apply {
            text = meta
            textSize = 11.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(2), 0, 0)
        })
        val details = "v" + entry.version + " · " + String.format(Locale.ROOT, "%.1f MiB", entry.size / 1048576.0) + " · id " + entry.id + if (entry.tags.isNotEmpty()) " · " + entry.tags.joinToString(" ") else ""
        body.addView(TextView(this).apply {
            text = details
            textSize = 11f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(0, dp(3), 0, dp(7))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val busy = installingKey != null
        val buttonLabel = when {
            installingKey == entry.key -> "正在下载/安装…"
            isSelected -> "使用中 ✓"
            isInstalled -> "重新安装"
            else -> "下载并安装"
        }
        val action = Ui.button(this, buttonLabel, {
            if (installingKey == null) confirmAndInstall(entry)
        }, filled = !isInstalled, compact = true)
        action.isEnabled = !busy
        body.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        return card
    }

    private fun confirmAndInstall(entry: WorkshopEntry) {
        if (installingKey != null) return
        pendingConfirmEntry = entry
        workshopUi = workshopUi.copy(confirm = WorkshopConfirmUi(
            WorkshopConfirmKind.INSTALL,
            "安装「" + entry.title() + "」？",
            "来源：公开创意工坊目录\n作者：" + entry.author.ifBlank { "未注明" } +
                "\n许可：" + entry.license.ifBlank { "未注明" } + "\n版本：v" + entry.version +
                "\n大小：" + String.format(Locale.ROOT, "%.1f MiB", entry.size / 1048576.0) +
                "\n\n将从固定工坊地址下载到应用私有临时目录，在完整校验 ZIP、pack.json、PNG 与帧网格后安装。若与已安装的同 id 宠物来源不同，会再次询问是否替换。",
            "下载并校验", "取消",
        ))
    }

    private fun acceptWorkshopConfirm() {
        val request = workshopUi.confirm ?: return
        workshopUi = workshopUi.copy(confirm = null)
        val entry = pendingConfirmEntry
        pendingConfirmEntry = null
        when (request.kind) {
            WorkshopConfirmKind.INSTALL -> if (entry != null) startInstall(entry, false, null)
            WorkshopConfirmKind.REPLACE -> {
                val p = pendingDownload
                pendingDownload = null
                installingKey = null
                if (p == null || entry == null) finishInstallError("临时下载包已不可用，请重试。")
                else startInstall(entry, true, p)
            }
        }
    }

    private fun dismissWorkshopConfirm() {
        val request = workshopUi.confirm ?: return
        workshopUi = workshopUi.copy(confirm = null)
        pendingConfirmEntry = null
        if (request.kind == WorkshopConfirmKind.REPLACE) {
            closePending()
            installingKey = null
            resetProgressUi()
            workshopUi = workshopUi.copy(busy = false)
            showStatus("已取消替换，保留现有宠物。", Ui.TEXT_SECONDARY)
            rebuildList()
        }
    }

    private fun startInstall(entry: WorkshopEntry, allowReplace: Boolean, existingDownload: DownloadedWorkshopZip?) {
        if (installingKey != null) {
            existingDownload?.close()
            return
        }
        installingKey = entry.key
        cancelDownload.set(false)
        runOnUiThread {
            if (destroyed.get()) return@runOnUiThread
            workshopUi = workshopUi.copy(busy = true, cancelVisible = true, cancelEnabled = true, progress = 0f)
            showStatus("准备下载「" + entry.title() + "」…", Ui.TEXT_SECONDARY)
            rebuildList()
        }
        io.execute {
            var handedToDialog = false
            var downloaded: DownloadedWorkshopZip? = existingDownload
            try {
                if (downloaded == null) {
                    if (destroyed.get() || cancelDownload.get()) throw WorkshopCancelled()
                    downloaded = repo.downloadAndValidate(entry, onProgress = { done, total ->
                        if (!destroyed.get() && installingKey == entry.key) {
                            val max = (total ?: entry.size).coerceAtLeast(1L)
                            val permille = ((done.toDouble() / max.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
                            runOnUiThread {
                                if (!destroyed.get() && installingKey == entry.key) {
                                    workshopUi = workshopUi.copy(progress = permille / 1000f)
                                    showStatus("正在下载并验证「" + entry.title() + "」：" + (permille / 10) + "% · " + (done / 1024) + " / " + (max / 1024) + " KiB", Ui.TEXT_SECONDARY)
                                }
                            }
                        }
                    }, isCancelled = { destroyed.get() || cancelDownload.get() })
                }
                if (destroyed.get() || cancelDownload.get()) throw WorkshopCancelled()
                val zip = downloaded ?: throw WorkshopException("workshop_download", "没有取得下载文件")
                if (existingDownload == null) showStatus("下载完成，正在校验并写入本地宠物目录…", Ui.TEXT_SECONDARY)
                val manifest = zip.validation.manifest
                val meta = DshGoInstallMeta(
                    installedFrom = "workshop",
                    manifestId = manifest.id,
                    workshopItemId = entry.id,
                    version = entry.version,
                    sha256 = entry.sha256,
                    releaseUrl = WorkshopModels.ORIGIN + entry.urlPath,
                    installedAt = System.currentTimeMillis(),
                )
                val installed = DshGoPetStore.installWorkshopZip(applicationContext, zip.file, zip.validation, meta, allowReplace)
                if (cancelDownload.get() && existingDownload == null) {
                    // 已落盘，不假装取消；正常报告安装结果。
                }
                zip.close()
                downloaded = null
                runOnUiThread {
                    installingKey = null
                    resetProgressUi()
                    workshopUi = workshopUi.copy(busy = false)
                    if (destroyed.get()) return@runOnUiThread
                    BridgePrefs(this).setPetId(installed.overlayId)
                    showStatus("✓ 已安装并选择「" + installed.displayName + "」v" + entry.version + "。返回桌宠设置可预览，悬浮窗下一轮会加载新宠物。", Ui.SUCCESS)
                    rebuildList()
                }
            } catch (e: DshGoReplaceConflict) {
                val pending = downloaded
                if (pending == null) {
                    finishInstallError("安装冲突，但没有可重试的临时包，请重新下载。")
                } else if (destroyed.get() || cancelDownload.get()) {
                    pending.close()
                    finishInstallCancelled()
                } else {
                    handedToDialog = true
                    runOnUiThread {
                        if (destroyed.get()) {
                            pending.close()
                            pendingDownload = null
                            installingKey = null
                            return@runOnUiThread
                        }
                        pendingDownload = pending
                        workshopUi = workshopUi.copy(cancelVisible = false)
                        val existingName = e.existing.displayName
                        val incomingName = e.incoming.manifest.name
                        pendingConfirmEntry = entry
                        workshopUi = workshopUi.copy(confirm = WorkshopConfirmUi(
                            WorkshopConfirmKind.REPLACE,
                            "存在同名 id 的已安装宠物",
                            "已安装：「" + existingName + "」\n新下载：「" + incomingName + "」v" + entry.version +
                                "\n\n两者使用同一个包 id，但来源/版本不同。继续会替换当前本地的这个 id；不会改动其它桌宠。是否替换并安装新版本？",
                            "替换并安装", "保留已安装版本",
                        ))
                    }
                }
            } catch (e: WorkshopCancelled) {
                finishInstallCancelled()
            } catch (e: WorkshopException) {
                finishInstallError(e.message + if (e.hint.isNotBlank()) "。建议：" + e.hint else "")
            } catch (e: DshGoPetException) {
                finishInstallError(e.message + if (e.hint.isNotBlank()) "。建议：" + e.hint else "")
            } catch (e: Exception) {
                finishInstallError(e.message ?: "安装失败，请稍后重试")
            } finally {
                if (!handedToDialog) downloaded?.close()
            }
        }
    }

    private fun closePending() {
        try { pendingDownload?.close() } catch (_: Exception) {}
        pendingDownload = null
    }

    private fun resetProgressUi() {
        runOnUiThread {
            if (destroyed.get()) return@runOnUiThread
            workshopUi = workshopUi.copy(progress = null, cancelVisible = false, cancelEnabled = true)
        }
    }

    private fun finishInstallCancelled() {
        runOnUiThread {
            if (destroyed.get()) return@runOnUiThread
            installingKey = null
            cancelDownload.set(false)
            resetProgressUi()
            workshopUi = workshopUi.copy(busy = false)
            showStatus("已取消下载/安装，没有改动已安装的宠物。", Ui.TEXT_SECONDARY)
            rebuildList()
        }
    }

    private fun finishInstallError(message: String) {
        runOnUiThread {
            if (destroyed.get()) return@runOnUiThread
            installingKey = null
            cancelDownload.set(false)
            resetProgressUi()
            workshopUi = workshopUi.copy(busy = false)
            showStatus("安装失败：" + message, Ui.DANGER)
            rebuildList()
        }
    }

    private fun cancelCurrentDownload() {
        if (installingKey == null) return
        if (pendingDownload != null) {
            closePending()
            installingKey = null
            resetProgressUi()
            workshopUi = workshopUi.copy(busy = false)
            showStatus("已取消替换。", Ui.TEXT_SECONDARY)
            rebuildList()
            return
        }
        cancelDownload.set(true)
        workshopUi = workshopUi.copy(cancelEnabled = false)
        showStatus("正在取消下载…", Ui.WARNING)
    }

    override fun onDestroy() {
        destroyed.set(true)
        cancelDownload.set(true)
        closePending()
        root?.let { r ->
            // 清理可能仍绑定在缩略图上的 Bitmap 引用，避免 Activity 泄漏。
            clearImageTags(r)
        }
        io.shutdownNow()
        thumbs.shutdownNow()
        super.onDestroy()
    }

    private fun clearImageTags(view: View) {
        if (view is ImageView) view.setImageDrawable(null)
        if (view is ViewGroup) for (i in 0 until view.childCount) clearImageTags(view.getChildAt(i))
    }
}
