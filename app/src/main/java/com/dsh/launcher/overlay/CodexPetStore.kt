package com.dsh.launcher.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * Codex 桌宠包加载器。
 *
 * 兼容 Codex Pet Contract（awesome-codex-pet / petdex 桌宠格式）：
 * 每个桌宠是一个目录，内含 pet.json（id / displayName / description / spritesheetPath）
 * 与精灵表 spritesheet.webp 或 .png（v1：1536x1872，8 列 x 9 行，单元格 192x208；
 * v2：1536x2288，8 列 x 11 行，前 9 行动画布局相同）。
 *
 * 搜索顺序：
 * 1. 应用私有目录 filesDir/codex-pets/<id>/（导入的桌宠包放这里）；
 * 2. 共享目录 /sdcard/Download/DshLauncher/codex-pets/<id>/（文件管理器直接拷贝）；
 * 3. 内置默认桌宠 assets/codex-pets/default/（Codex 格式，兜底始终可用）。
 */
data class CodexPetInfo(
    val id: String,
    val displayName: String,
    val description: String,
    val author: String = "",
    val version: String = "",
    val replies: List<String> = emptyList(),
    val source: PetSource
)

sealed class PetSource {
    object BundledDefault : PetSource()
    data class Folder(val dir: File) : PetSource()
}

/**
 * 解码后的精灵表（已按屏幕密度采样）。cellW/cellH 为采样后的单元格尺寸；
 * rowBounds 缓存每行动画所有帧的不透明轮廓（格内坐标），用于紧贴实际轮廓建窗与命中。
 */
class CodexPetAtlas(val bitmap: Bitmap, val cellW: Int, val cellH: Int, val columns: Int = 8) {
    val rows: Int get() = if (cellH > 0) bitmap.height / cellH else 0

    private val boundsCache = HashMap<Int, VisualBounds?>()

    /** 指定动画行的可见轮廓并集；全透明/越界返回整格兜底。 */
    fun rowBounds(row: Int): VisualBounds {
        val safeRow = row.coerceIn(0, maxOf(0, rows - 1))
        synchronized(boundsCache) {
            if (boundsCache.containsKey(safeRow)) return boundsCache[safeRow] ?: fullCell()
        }
        val cellCount = this.columns.coerceAtLeast(1)
        val scanned = AlphaBoundsScanner.scanCells(bitmap, cellW, cellH, safeRow, cellCount)
        synchronized(boundsCache) { boundsCache[safeRow] = scanned }
        return scanned ?: fullCell()
    }

    /** 待机轮廓：窗口初始大小与角色基准缩放都按它计算。 */
    fun idleBounds(): VisualBounds = rowBounds(0)

    fun fullCell(): VisualBounds = VisualBounds(0, 0, cellW, cellH)

    fun alphaAt(row: Int, col: Int, x: Int, y: Int): Boolean {
        if (cellW <= 0 || cellH <= 0) return false
        val px = col * cellW + x
        val py = row * cellH + y
        return AlphaBoundsScanner.isOpaque(bitmap, px, py)
    }
}

object CodexPetStore {

    const val DEFAULT_PET_ID = "dsh-default"
    const val DIR_NAME = "codex-pets"
    const val BUNDLED_DIR = "codex-pets/default"

    fun defaultPet(): CodexPetInfo = CodexPetInfo(
        id = DEFAULT_PET_ID,
        displayName = "小豆丁",
        description = "DshLauncher 内置默认桌宠（Codex 桌宠格式）",
        author = "DshLauncher",
        version = "1.0",
        replies = listOf(
            "你好呀，我是小豆丁！",
            "主人，我在呢～",
            "要不要点气泡打开 dsh Web 看看？",
            "今天也要加油哦！"
        ),
        source = PetSource.BundledDefault
    )

    /** 扫描全部可用桌宠：私有目录 + 共享目录 + 内置默认。同 id 时用户包优先。 */
    fun scanPets(context: Context): List<CodexPetInfo> {
        val found = LinkedHashMap<String, CodexPetInfo>()
        scanDir(File(context.filesDir, DIR_NAME), found)
        try {
            val shared = File(
                Environment.getExternalStorageDirectory(),
                "Download/DshLauncher/$DIR_NAME"
            )
            scanDir(shared, found)
        } catch (_: Exception) {
            // 共享目录不可读时忽略
        }
        val list = found.values.toMutableList()
        if (list.none { it.id == DEFAULT_PET_ID }) list.add(0, defaultPet())
        return list
    }

    private fun scanDir(dir: File, out: LinkedHashMap<String, CodexPetInfo>) {
        if (!dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (!child.isDirectory) continue
            val meta = readMeta(child) ?: continue
            val id = meta.optString("id").ifBlank { child.name }
            if (out.containsKey(id)) continue
            out[id] = CodexPetInfo(
                id = id,
                displayName = meta.optString("displayName").ifBlank { id },
                description = meta.optString("description"),
                author = meta.optString("author"),
                version = meta.optString("version"),
                replies = readReplies(meta),
                source = PetSource.Folder(child)
            )
        }
    }

    /** 收集 pet.json 中的互动回复：顶层 replies，或 interactions[].replies / responses。 */
    fun readReplies(meta: JSONObject): List<String> {
        val out = mutableListOf<String>()
        meta.optJSONArray("replies")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) out.add(s)
            }
        }
        meta.optJSONArray("interactions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rs = obj.optJSONArray("replies") ?: obj.optJSONArray("responses") ?: continue
                for (j in 0 until rs.length()) {
                    val s = rs.optString(j)
                    if (s.isNotBlank()) out.add(s)
                }
            }
        }
        return out.distinct()
    }

    /** 读取目录中的 pet.json，失败返回 null。 */
    fun readMeta(dir: File): JSONObject? = try {
        val f = File(dir, "pet.json")
        if (!f.isFile) null else JSONObject(f.readText())
    } catch (e: Exception) {
        null
    }

    /** 读取桌宠包元数据（M8）：支持内置 assets 包与用户文件夹两种来源。 */
    private fun readMetaOf(context: Context, pet: CodexPetInfo): JSONObject? = when (val src = pet.source) {
        is PetSource.BundledDefault -> try {
            JSONObject(
                context.assets.open("$BUNDLED_DIR/pet.json")
                    .bufferedReader().use { it.readText() }
            )
        } catch (e: Exception) {
            null
        }
        is PetSource.Folder -> readMeta(src.dir)
    }

    /** 打开精灵表（按目标显示尺寸采样解码），失败返回 null。
     *  targetHeightDp：桌宠显示高度（dp），决定解码清晰度（默认 132）。 */
    fun openAtlas(context: Context, pet: CodexPetInfo, targetHeightDp: Int = 132): CodexPetAtlas? {
        return try {
            openSheetStream(context, pet)?.use { first ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(first, null, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                // 网格推断优先级（M8）：
                //  1. pet.json 显式声明的 columns/rows（作者最清楚自己的表）；
                //  2. 官方 v1/v2 标准尺寸（1536×1872 / 1536×2288 → 192×208）；
                //  3. 兜底按 8 列猜，行数用「列宽整除」反推，避免把 8x11 表按 9 行错切。
                val meta = readMetaOf(context, pet)
                val cols = meta?.optInt("columns", 0)?.takeIf { it > 0 }
                    ?: if (bounds.outWidth == 1536) 8 else 0
                val rows = meta?.optInt("rows", 0)?.takeIf { it > 0 }
                val baseCellW = when {
                    cols > 0 -> bounds.outWidth / cols
                    else -> bounds.outWidth / 8
                }
                val baseCellH = when {
                    rows != null && rows > 0 -> bounds.outHeight / rows
                    bounds.outWidth == 1536 && (bounds.outHeight == 1872 || bounds.outHeight == 2288) ->
                        bounds.outHeight / if (bounds.outHeight == 2288) 11 else 9
                    else -> bounds.outHeight / 9
                }
                if (baseCellW <= 0 || baseCellH <= 0) return null
                // 按「单元格显示像素」采样：保证解码后每格像素不低于屏幕显示所需，
                // 避免整表宽度比较导致的高倍降采样糊成一片
                val density = context.resources.displayMetrics.density
                val displayCellW = (targetHeightDp * density * baseCellW / baseCellH.toFloat()).toInt()
                var sample = 1
                // 降采样上界：解码后单元格仍不小于显示所需即可（原第二个条件要求
                // 「整表宽度 ≥2048」——对标准 1536 宽的表恒为假，整个循环一次都不进，
                // 等于没有上限约束；改为只看单元格，语义与注释一致）
                while (sample * 2 <= 16 && baseCellW / (sample * 2) >= displayCellW) {
                    sample *= 2
                }
                // 内存兜底：解码后总像素不超过约 12M（ARGB_8888 ≈ 48MB）
                while ((bounds.outWidth / sample.toLong()) *
                    (bounds.outHeight / sample) > 12_000_000L
                ) {
                    sample *= 2
                }
                openSheetStream(context, pet)?.use { second ->
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bmp = BitmapFactory.decodeStream(second, null, opts) ?: return null
                    // 网格按解码前的基准单元格除以采样倍数，v1/v2/自定义表都一致
                    CodexPetAtlas(bmp, baseCellW / sample, baseCellH / sample, if (cols > 0) cols else 8)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun openSheetStream(context: Context, pet: CodexPetInfo): InputStream? {
        return when (val src = pet.source) {
            is PetSource.BundledDefault -> try {
                val path = readMetaOf(context, pet)?.optString("spritesheetPath", "spritesheet.png")
                    ?: "spritesheet.png"
                context.assets.open("$BUNDLED_DIR/$path")
            } catch (e: Exception) {
                null
            }
            is PetSource.Folder -> {
                val path = readMetaOf(context, pet)?.optString("spritesheetPath", "spritesheet.webp")
                    ?: "spritesheet.webp"
                val file = when {
                    File(src.dir, path).isFile -> File(src.dir, path)
                    File(src.dir, "spritesheet.webp").isFile -> File(src.dir, "spritesheet.webp")
                    File(src.dir, "spritesheet.png").isFile -> File(src.dir, "spritesheet.png")
                    else -> null
                }
                file?.inputStream()
            }
        }
    }
}
