package com.dsh.launcher.pet.workshop

import com.dsh.launcher.pet.dshgo.DshGoJson
import com.dsh.launcher.pet.dshgo.DshGoJsonArray
import com.dsh.launcher.pet.dshgo.DshGoJsonBool
import com.dsh.launcher.pet.dshgo.DshGoJsonNumber
import com.dsh.launcher.pet.dshgo.DshGoJsonObject
import com.dsh.launcher.pet.dshgo.DshGoJsonNull
import com.dsh.launcher.pet.dshgo.DshGoJsonString
import java.util.Calendar
import java.util.TimeZone

class WorkshopException(val code: String, override val message: String, val hint: String = "") : Exception(message)
class WorkshopCancelled : Exception("已取消")

data class WorkshopPreviewDescriptor(
    val path: String,
    val sha256: String,
    val size: Int,
    val width: Int,
    val height: Int,
)

data class WorkshopEntry(
    val kind: String,
    val id: String,
    val version: String,
    val minApp: String,
    val titleZh: String,
    val titleEn: String,
    val author: String,
    val category: String,
    val license: String,
    val source: String,
    val urlPath: String,
    val sha256: String,
    val size: Long,
    val tags: List<String>,
    val preview: WorkshopPreviewDescriptor?,
    val blockedVersions: List<String>,
    val description: String = "",
) {
    val key: String get() = kind + ":" + id + ":" + version + ":" + sha256
    fun title(): String {
        val zh = titleZh.trim()
        val en = titleEn.trim()
        if (zh.isNotEmpty() && en.isNotEmpty() && zh == en) return zh
        return zh.ifEmpty { en }.ifEmpty { id }
    }
    fun localizedTitle(useChinese: Boolean): String {
        val zh = titleZh.trim()
        val en = titleEn.trim()
        return if (useChinese) zh.ifEmpty { en }.ifEmpty { id } else en.ifEmpty { zh }.ifEmpty { id }
    }
}

data class WorkshopWithdrawn(val kind: String, val id: String, val version: String)

data class WorkshopCatalog(
    val generatedAt: String,
    val entries: List<WorkshopEntry>,
    val withdrawn: List<WorkshopWithdrawn>,
) {
    fun petEntries(): List<WorkshopEntry> = entries.filter { it.kind == "pet" }
    fun blockedKeys(): Set<String> {
        val out = HashSet<String>()
        for (e in entries) for (v in e.blockedVersions) out.add(e.kind + "/" + e.id + "/" + v)
        for (w in withdrawn) out.add(w.kind + "/" + w.id + "/" + w.version)
        return out
    }
}

data class WorkshopCapabilities(
    val supportsPet: Boolean,
    val supportsPreviewPng: Boolean,
    val maxArchiveBytes: Long,
)

/** 创意工坊只读公开接口的严格模型；URL 解析和网络隔离由 Repository 承担。 */
object WorkshopModels {
    const val ORIGIN = "https://go.chimneys.ai"
    const val CATALOG_PATH = "/market/workshop.json"
    const val CAPABILITIES_PATH = "/api/workshop/v1/capabilities"
    const val MAX_CATALOG_BYTES = 8 * 1024 * 1024
    const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = 50L * 1024 * 1024
    private val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SEMVER = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+([+-][0-9A-Za-z.-]+)?$")
    private val SHA = Regex("^[0-9a-f]{64}$")
    private val ISO = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,9}))?Z$")
    private val PET_CATEGORIES = setOf("ai", "game", "animal", "anime", "original", "other")

    fun parseIsoUtcMillis(text: String): Long? {
        val m = ISO.matchEntire(text) ?: return null
        return try {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.isLenient = false
            cal.set(Calendar.YEAR, m.groupValues[1].toInt())
            cal.set(Calendar.MONTH, m.groupValues[2].toInt() - 1)
            cal.set(Calendar.DAY_OF_MONTH, m.groupValues[3].toInt())
            cal.set(Calendar.HOUR_OF_DAY, m.groupValues[4].toInt())
            cal.set(Calendar.MINUTE, m.groupValues[5].toInt())
            cal.set(Calendar.SECOND, m.groupValues[6].toInt())
            val fraction = m.groupValues[7]
            val millis = if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').take(3).toInt()
            cal.set(Calendar.MILLISECOND, millis)
            cal.timeInMillis
        } catch (_: Exception) { null }
    }

    private fun err(code: String, message: String): Nothing = throw WorkshopException(code, message, "稍后刷新；若持续失败，说明工坊目录格式已更新")

    fun parseCapabilities(bytes: ByteArray): WorkshopCapabilities {
        val root = try { DshGoJson.parseUtf8(bytes, 32).values } catch (e: Exception) { err("workshop_bad_capabilities", "工坊能力响应不是合法 JSON") }
        if ((root["schema"] as? DshGoJsonNumber)?.double != 1.0) err("workshop_bad_capabilities", "工坊能力 schema 不受支持")
        val kinds = (root["kinds"] as? DshGoJsonArray)?.values?.mapNotNull { (it as? DshGoJsonString)?.value }.orEmpty()
        val previewObj = root["preview"] as? DshGoJsonObject
        val sources = (previewObj?.values?.get("sources") as? DshGoJsonArray)?.values?.mapNotNull { (it as? DshGoJsonString)?.value }.orEmpty()
        val format = (previewObj?.values?.get("format") as? DshGoJsonString)?.value
        val limits = root["limits"] as? DshGoJsonObject
        val archive = (limits?.values?.get("archiveBytes") as? DshGoJsonNumber)?.double?.toLong()
            ?.coerceIn(1L, MAX_ARCHIVE_BYTES) ?: MAX_ARCHIVE_BYTES
        return WorkshopCapabilities("pet" in kinds, "pet-idle" in sources && format == "png", archive)
    }

    fun parseCatalog(bytes: ByteArray, requirePreviewSupport: Boolean = false): WorkshopCatalog {
        val root = try { DshGoJson.parseUtf8(bytes, 48).values } catch (e: Exception) { err("workshop_bad_catalog", "工坊目录不是合法 JSON") }
        if ((root["schema"] as? DshGoJsonNumber)?.double != 1.0) err("workshop_bad_catalog", "工坊目录 schema 不受支持")
        val generated = (root["generatedAt"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "目录缺少 generatedAt")
        if (parseIsoUtcMillis(generated) == null) err("workshop_bad_catalog", "目录 generatedAt 不是 UTC ISO-8601")
        val entries = ArrayList<WorkshopEntry>()
        val arr = root["entries"] as? DshGoJsonArray ?: err("workshop_bad_catalog", "目录缺少 entries")
        // 新 Worker 将大于 20 MiB 的条目投影到可选 largeEntries；两项必须合并校验，作品身份不能重复。
        val large = when (val rawLarge = root["largeEntries"]) {
            null -> emptyList()
            is DshGoJsonArray -> rawLarge.values
            else -> err("workshop_bad_catalog", "largeEntries 必须是数组")
        }
        if (arr.values.size + large.size > 10000) err("workshop_bad_catalog", "目录条目过多")
        val identities = HashSet<String>()
        for (raw in arr.values + large) {
            val m = raw as? DshGoJsonObject ?: err("workshop_bad_catalog", "目录条目不是对象")
            val v = m.values
            val kind = (v["kind"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "目录条目缺少 kind")
            if (kind != "pet") continue
            val entry = parseEntry(v)
            if (!identities.add(entry.kind + "\u0000" + entry.id + "\u0000" + entry.version)) {
                err("workshop_bad_catalog", "目录里出现重复的作品身份：" + entry.id + "@" + entry.version)
            }
            entries.add(entry)
        }
        val withdrawn = ArrayList<WorkshopWithdrawn>()
        (root["withdrawn"] as? DshGoJsonArray)?.values?.forEach { raw ->
            val w = raw as? DshGoJsonObject ?: return@forEach
            val kind = (w.values["kind"] as? DshGoJsonString)?.value ?: return@forEach
            val id = (w.values["id"] as? DshGoJsonString)?.value ?: return@forEach
            val ver = (w.values["version"] as? DshGoJsonString)?.value ?: return@forEach
            if (kind == "pet" && ID.matches(id) && ver.isNotEmpty() && ver.length <= 80) withdrawn.add(WorkshopWithdrawn(kind, id, ver))
        }
        return WorkshopCatalog(generated, entries, withdrawn)
    }

    private fun parseEntry(v: Map<String, com.dsh.launcher.pet.dshgo.DshGoJsonValue>): WorkshopEntry {
        val id = (v["id"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "工坊宠物缺少 id")
        if (!ID.matches(id) || id.length > 40) err("workshop_bad_catalog", "工坊宠物 id 不合法")
        val version = (v["version"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "工坊宠物缺少 version")
        if (version.length > 80 || !SEMVER.matches(version)) err("workshop_bad_catalog", "工坊宠物 version 不合法")
        val minApp = (v["minApp"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "工坊宠物缺少 minApp")
        if (minApp.length > 80 || !SEMVER.matches(minApp)) err("workshop_bad_catalog", "minApp 不合法")
        val title = v["title"] as? DshGoJsonObject ?: err("workshop_bad_catalog", "工坊宠物缺少 title")
        val zh = (title.values["zh"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "title.zh 不合法")
        val en = (title.values["en"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "title.en 不合法")
        if (zh.length !in 1..120 || en.length !in 1..120) err("workshop_bad_catalog", "标题长度不合法")
        val author = (v["author"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "缺少 author")
        if (author.length > 256) err("workshop_bad_catalog", "author 过长")
        // category / description / tags 是可选展示 metadata；缺省或空串合法，但错误类型或受控枚举外的值必须拒绝。
        val category = when (val cv = v["category"]) {
            null -> ""
            is DshGoJsonString -> {
                if (cv.value.isNotEmpty() && cv.value !in PET_CATEGORIES) err("workshop_bad_catalog", "宠物分类不受支持")
                cv.value
            }
            else -> err("workshop_bad_catalog", "category 类型错误")
        }
        val description = when (val dv = v["description"]) {
            null -> ""
            is DshGoJsonString -> {
                if (dv.value.codePointCount(0, dv.value.length) > 512) err("workshop_bad_catalog", "description 过长")
                dv.value
            }
            else -> err("workshop_bad_catalog", "description 类型错误")
        }
        val license = (v["license"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "缺少 license")
        val source = (v["source"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "缺少 source")
        if (source.length > 2048 || !source.startsWith("https://")) err("workshop_bad_catalog", "source 必须是 https 链接")
        val sha = (v["sha256"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "缺少 sha256")
        if (!SHA.matches(sha)) err("workshop_bad_catalog", "sha256 不合法")
        val sizeNum = (v["size"] as? DshGoJsonNumber)?.decimal ?: err("workshop_bad_catalog", "缺少 size")
        val size = try { sizeNum.longValueExact() } catch (_: Exception) { -1L }
        if (size !in 1..MAX_ARCHIVE_BYTES) err("workshop_bad_catalog", "zip 大小超出范围")
        val expectedUrl = "/market/workshop/pet/" + id + "/" + version + "/" + sha + ".zip"
        val url = (v["url"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "缺少下载地址")
        if (url != expectedUrl) err("workshop_bad_catalog", "下载地址未严格绑定 kind/id/version/sha")
        val tags = ArrayList<String>()
        when (val tv = v["tags"]) {
            null -> {}
            is DshGoJsonArray -> {
                if (tv.values.size > 8) err("workshop_bad_catalog", "tags 过多")
                for (tag in tv.values) {
                    val s = (tag as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "tag 类型错误")
                    if (s.isBlank() || s.codePointCount(0, s.length) > 32 || s in tags) err("workshop_bad_catalog", "tag 内容不合法")
                    tags.add(s)
                }
            }
            else -> err("workshop_bad_catalog", "tags 类型错误")
        }
        val previewSource = when (val pv = v["previewSource"]) {
            null -> null
            is DshGoJsonString -> {
                if (pv.value != "pet-idle") err("workshop_bad_catalog", "当前客户端不支持此预览来源")
                pv.value
            }
            else -> err("workshop_bad_catalog", "previewSource 类型错误")
        }
        val previewRaw = v["preview"]
        if (previewRaw != null && previewRaw !is DshGoJsonObject && previewRaw !is DshGoJsonNull) {
            err("workshop_bad_catalog", "preview 类型错误")
        }
        if (previewRaw is DshGoJsonObject && previewSource != "pet-idle") {
            err("workshop_bad_catalog", "目录含预览图但未声明 pet-idle 来源")
        }
        val preview = (previewRaw as? DshGoJsonObject)?.let { po ->
            val pv = po.values
            val pSha = (pv["sha256"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "预览缺少 sha256")
            if (!SHA.matches(pSha)) err("workshop_bad_catalog", "预览 sha256 不合法")
            val pSize = try { (pv["size"] as? DshGoJsonNumber)?.decimal?.intValueExact() ?: -1 } catch (_: Exception) { -1 }
            val pW = ((pv["width"] as? DshGoJsonNumber)?.decimal?.toInt() ?: -1)
            val pH = ((pv["height"] as? DshGoJsonNumber)?.decimal?.toInt() ?: -1)
            if (pSize !in 1..MAX_PREVIEW_BYTES || pW !in 1..512 || pH !in 1..512 || pW.toLong() * pH.toLong() > 262144L) {
                err("workshop_bad_catalog", "预览尺寸或大小超出范围")
            }
            val expectedPreview = "/market/workshop/pet/" + id + "/" + version + "/" + sha + "/preview/" + pSha + ".png"
            val pPath = (pv["path"] as? DshGoJsonString)?.value ?: err("workshop_bad_catalog", "预览缺少 path")
            if (pPath != expectedPreview) err("workshop_bad_catalog", "预览地址未与当前 zip sha 绑定")
            WorkshopPreviewDescriptor(pPath, pSha, pSize, pW, pH)
        }
        val blocked = (v["blockedVersions"] as? DshGoJsonArray)?.values?.mapNotNull { (it as? DshGoJsonString)?.value }?.filter { it.length <= 80 }.orEmpty()
        return WorkshopEntry("pet", id, version, minApp, zh, en, author, category, license, source, url, sha, size, tags, preview, blocked, description)
    }
}
