package com.dsh.launcher.pet.dshgo

import java.math.BigDecimal

/** 把严格 JSON 转成 Android 导入可用的 DSH-Go 清单；未知字段忽略，错误字段不猜测修复。 */
object DshGoManifestParser {
    const val MAX_PACK_JSON_BYTES = 262_144
    private const val MAX_COORD = 1_073_741_824

    fun parse(bytes: ByteArray): DshGoPetManifest {
        if (bytes.size > MAX_PACK_JSON_BYTES) {
            throw DshGoPetException("pack-size", "pack.json 超过 256 KiB", "精简清单或拆分宠物包")
        }
        val root = DshGoJson.parseUtf8(bytes, 60).values
        val schemaRaw = root["schema"] as? DshGoJsonNumber
        if (schemaRaw == null || DshGoJson.wholeInt(schemaRaw, 1, 1) != 1) {
            throw bad("pack-schema", "pack.json: schema", "schema 必须是整数 1")
        }
        val id = root["id"] as? DshGoJsonString ?: throw bad("pack-schema", "pack.json: id", "id 必须是非空字符串")
        if (id.value.isEmpty()) throw bad("pack-schema", "pack.json: id", "id 必须是非空字符串")
        val name = (root["name"] as? DshGoJsonString)?.value ?: id.value
        val author = (root["author"] as? DshGoJsonString)?.value ?: ""
        val license = (root["license"] as? DshGoJsonString)?.value ?: ""
        val source = (root["source"] as? DshGoJsonString)?.value ?: ""
        val pixelArt = (root["pixelArt"] as? DshGoJsonBool)?.value ?: true

        val scale = if (!root.containsKey("scale")) 1 else {
            val n = root["scale"] as? DshGoJsonNumber
                ?: throw bad("pack-overlay", "pack.json: scale", "scale 必须是 1–4096 的整数")
            DshGoJson.wholeInt(n, 1, 4096)
                ?: throw bad("pack-overlay", "pack.json: scale", "scale 必须是 1–4096 的整数")
        }
        val canvas = root["canvas"] as? DshGoJsonObject
            ?: throw bad("pack-schema", "pack.json: canvas", "canvas 必须是含 w/h 的对象")
        val canvasW = intOf(canvas.values["w"], 1, MAX_COORD)
            ?: throw bad("pack-schema", "pack.json: canvas", "canvas.w/h 必须是 1–1073741824 的整数")
        val canvasH = intOf(canvas.values["h"], 1, MAX_COORD)
            ?: throw bad("pack-schema", "pack.json: canvas", "canvas.w/h 必须是 1–1073741824 的整数")
        val contentBox = rect(root["contentBox"])
            ?: throw bad("pack-schema", "pack.json: contentBox", "contentBox 需要数字 x/y/w/h，且 w、h 大于 0")
        val anchorRaw = root["anchor"] as? DshGoJsonObject
        val anchorX = num(anchorRaw?.values?.get("x")) ?: (canvasW / 2.0)
        val anchorBaseline = num(anchorRaw?.values?.get("baseline")) ?: canvasH.toDouble()

        val animsRaw = root["animations"] as? DshGoJsonObject
            ?: throw bad("pack-schema", "pack.json: animations", "animations 必须是非空对象")
        val animations = LinkedHashMap<String, DshGoAnimation>()
        for ((key, raw) in animsRaw.values) {
            val a = raw as? DshGoJsonObject
                ?: throw bad("pack-schema", "pack.json: animation " + key, "动画必须是对象")
            val av = a.values
            val sheet = (av["sheet"] as? DshGoJsonString)?.value
                ?: throw bad("pack-schema", "pack.json: animation " + key, "缺少 sheet")
            val fw = intOf(av["frameW"], 1, 4096)
                ?: throw bad("pack-overlay", "pack.json: animation " + key, "frameW 必须是 1–4096 的整数")
            val fh = intOf(av["frameH"], 1, 4096)
                ?: throw bad("pack-overlay", "pack.json: animation " + key, "frameH 必须是 1–4096 的整数")
            val cols = intOf(av["cols"], 1, 4096)
                ?: throw bad("pack-overlay", "pack.json: animation " + key, "cols 必须是 1–4096 的整数")
            val box = rect(av["box"])
                ?: throw bad("pack-schema", "pack.json: animation " + key, "box 需要数字 x/y/w/h，且 w、h 大于 0")
            val framesRaw = av["frames"] as? DshGoJsonArray
                ?: throw bad("pack-schema", "pack.json: frames of " + key, "frames 必须是非空数组")
            if (framesRaw.values.isEmpty()) throw bad("pack-schema", "pack.json: frames of " + key, "frames 不能为空")
            val frames = ArrayList<DshGoFrame>(framesRaw.values.size)
            for (fr in framesRaw.values) {
                val fo = fr as? DshGoJsonObject
                    ?: throw bad("pack-overlay", "pack.json: frames of " + key, "每一帧都需要整数 i 和 ms")
                val i = intOf(fo.values["i"], 0, MAX_COORD)
                    ?: throw bad("pack-overlay", "pack.json: frames of " + key, "帧 i 必须是 0–1073741824 的整数")
                val ms = intOf(fo.values["ms"], 1, MAX_COORD)
                    ?: throw bad("pack-overlay", "pack.json: frames of " + key, "帧 ms 必须是 1–1073741824 的整数")
                frames.add(DshGoFrame(i, ms))
            }
            val expectedW = (box.w.toFloat() * scale.toFloat()).toInt()
            val expectedH = (box.h.toFloat() * scale.toFloat()).toInt()
            if (fw != expectedW || fh != expectedH) {
                throw bad("pack-overlay", "pack.json: frameW, frameH of " + key + " ≠ box × scale", "按 trunc(Float32(box.w/h) × scale) 对齐图集格子，或改 scale")
            }
            animations[key] = DshGoAnimation(
                name = key, sheet = sheet, frameW = fw, frameH = fh, cols = cols,
                box = box, frames = frames, loop = (av["loop"] as? DshGoJsonBool)?.value != false,
            )
        }
        if (animations.isEmpty()) throw bad("pack-schema", "pack.json: animations", "至少需要一段动画")

        val statesRaw = root["states"] as? DshGoJsonObject
            ?: throw bad("pack-schema", "pack.json: states", "states 必须是对象且含非空 idle")
        val states = LinkedHashMap<String, List<String>>()
        for ((key, raw) in statesRaw.values) {
            val list = raw as? DshGoJsonArray ?: continue
            if (list.values.isEmpty()) continue
            val names = ArrayList<String>(list.values.size)
            for (entry in list.values) {
                val anim = (entry as? DshGoJsonString)?.value
                    ?: throw bad("pack-schema", "pack.json: states." + key, "状态只能引用动画名")
                if (!animations.containsKey(anim)) throw bad("pack-schema", "pack.json: states." + key + " → " + anim, "该动画在 animations 中不存在")
                names.add(anim)
            }
            if (names.isNotEmpty()) states[key] = names
        }
        if (states[DshGoPetState.IDLE].isNullOrEmpty()) {
            throw bad("pack-schema", "pack.json: states.idle", "states.idle 必须是非空的动画数组")
        }

        val tiers = LinkedHashMap<String, List<DshGoTier>>()
        val tiersRaw = root["tiers"] as? DshGoJsonObject
        tiersRaw?.values?.forEach { (key, raw) ->
            val list = raw as? DshGoJsonArray ?: return@forEach
            val out = ArrayList<DshGoTier>()
            for (item in list.values) {
                val m = item as? DshGoJsonObject
                    ?: throw bad("pack-schema", "pack.json: tiers." + key, "档位需要 {min, anim}")
                val anim = (m.values["anim"] as? DshGoJsonString)?.value
                if (anim == null || !animations.containsKey(anim)) {
                    throw bad("pack-schema", "pack.json: tiers." + key + " → " + m.values["anim"], "档位引用的动画不存在")
                }
                val min = num(m.values["min"])?.let { DshGoJson.roundHalfAway(it).toInt().coerceAtLeast(1) } ?: 1
                out.add(DshGoTier(min, anim))
            }
            if (out.isNotEmpty()) tiers[key] = out.sortedByDescending { it.min }
        }

        val timingsRaw = root["timings"] as? DshGoJsonObject
        fun timingMap(name: String): Map<String, Long> {
            val map = timingsRaw?.values?.get(name) as? DshGoJsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, Long>()
            for ((k, v) in map.values) {
                val d = num(v) ?: continue
                if (d > 0.0) out[k] = DshGoJson.roundHalfAway(d)
            }
            return out
        }
        val wakeRaw = timingsRaw?.values?.get("wakeMs")
        val wakeMs = num(wakeRaw)?.let { DshGoJson.roundHalfAway(it) }
        val timings = DshGoTimings(timingMap("minDisplay"), timingMap("autoReturn"), timingMap("playMs"), wakeMs)

        val reactions = LinkedHashMap<String, MutableList<String>>()
        val reactionsRaw = root["reactions"] as? DshGoJsonObject
        reactionsRaw?.values?.forEach { (key, raw) ->
            val entries = when (raw) {
                is DshGoJsonArray -> raw.values
                is DshGoJsonString -> listOf(raw)
                else -> emptyList()
            }
            for (entry in entries) {
                val anim = (entry as? DshGoJsonString)?.value
                if (anim == null || !animations.containsKey(anim)) {
                    throw bad("pack-schema", "pack.json: reactions." + key, "反应引用的动画不存在")
                }
                reactions.getOrPut(key) { ArrayList() }.add(anim)
            }
        }
        for (key in reactions.keys.toList()) {
            val match = Regex("^(.*?)([0-9]+)$").matchEntire(key) ?: continue
            val base = match.groupValues[1]
            val number = match.groupValues[2].toIntOrNull() ?: continue
            if (number < 2 || !reactions.containsKey(base)) continue
            val extra = reactions.remove(key) ?: continue
            reactions[base]?.addAll(extra)
        }

        val roamRaw = root["roam"] as? DshGoJsonObject
        val roam = if (roamRaw == null) null else {
            val rv = roamRaw.values
            val animRaw = rv["anim"]
            val anim = if (animRaw == null || animRaw === DshGoJsonNull) null else {
                val s = (animRaw as? DshGoJsonString)?.value
                if (s == null || !animations.containsKey(s)) throw bad("pack-schema", "pack.json: roam.anim", "roam 引用的动画不存在")
                s
            }
            val facingRaw = (rv["faces"] as? DshGoJsonString)?.value ?: (rv["facing"] as? DshGoJsonString)?.value
            val facing = if ((rv["flip"] as? DshGoJsonBool)?.value == false) "front" else when (facingRaw) {
                "left", "right", "front" -> facingRaw
                else -> "front"
            }
            DshGoRoam(anim, facing)
        }

        val sleepRaw = root["sleep"] as? DshGoJsonObject
        val sleepAfter = num(sleepRaw?.values?.get("afterMs"))?.let { DshGoJson.roundHalfAway(it) } ?: 60_000L

        val hitsRaw = root["hitBoxes"] as? DshGoJsonObject
        val hv = hitsRaw?.values
        val hitDefault = rect(hv?.get("default"))
        val hitWide = rect(hv?.get("wide"))
        val hitSleep = rect(hv?.get("sleeping"))
        val wideAnims = (hv?.get("wideAnims") as? DshGoJsonArray)?.values?.mapNotNull { (it as? DshGoJsonString)?.value }?.toSet().orEmpty()
        val sleepingAnims = (hv?.get("sleepingAnims") as? DshGoJsonArray)?.values?.mapNotNull { (it as? DshGoJsonString)?.value }?.toSet().orEmpty()
        val hitByAnim = LinkedHashMap<String, DshGoRect>()
        (hv?.get("byAnim") as? DshGoJsonObject)?.values?.forEach { (k, v) -> rect(v)?.let { hitByAnim[k] = it } }
        val hitBoxes = DshGoHitBoxes(hitDefault, hitWide, hitSleep, hitByAnim, wideAnims, sleepingAnims)

        var idleExplicit = false
        val idleAnims = ArrayList<DshGoIdleAnim>()
        val poolRaw = root["idlePool"]
        val poolItems: List<DshGoJsonValue> = when (poolRaw) {
            is DshGoJsonArray -> { idleExplicit = true; poolRaw.values }
            is DshGoJsonObject -> {
                val list = poolRaw.values["anims"] as? DshGoJsonArray
                if (list != null) idleExplicit = true
                list?.values ?: emptyList()
            }
            else -> emptyList()
        }
        for (item in poolItems) {
            val m = item as? DshGoJsonObject
                ?: throw bad("pack-schema", "pack.json: idlePool", "idlePool 条目需要 {anim, ms, weight}")
            val anim = (m.values["anim"] as? DshGoJsonString)?.value
            if (anim == null || !animations.containsKey(anim)) throw bad("pack-schema", "pack.json: idlePool → " + m.values["anim"], "待机池引用的动画不存在")
            val ms = num(m.values["ms"])?.let { DshGoJson.roundHalfAway(it) } ?: 0L
            val weight = (num(m.values["weight"]) ?: 1.0).coerceIn(0.0, 1000.0)
            idleAnims.add(DshGoIdleAnim(anim, ms, weight))
        }
        if (idleAnims.isEmpty()) idleExplicit = false
        val every = (poolRaw as? DshGoJsonObject)?.values?.get("everyMs") as? DshGoJsonObject
        val everyV = every?.values
        val meanMs = num(everyV?.get("mean"))?.let { DshGoJson.roundHalfAway(it) } ?: 120_000L
        val minMs = num(everyV?.get("min"))?.let { DshGoJson.roundHalfAway(it) } ?: 45_000L
        val maxMs = num(everyV?.get("max"))?.let { DshGoJson.roundHalfAway(it) } ?: 300_000L
        val idlePool = DshGoIdlePool(idleAnims, meanMs, minMs, maxMs, idleExplicit)

        val bonus = LinkedHashMap<String, DshGoBonus>()
        (root["bonus"] as? DshGoJsonObject)?.values?.forEach { (state, raw) ->
            val m = raw as? DshGoJsonObject ?: return@forEach
            val list = ArrayList<String>()
            for (item in (m.values["anims"] as? DshGoJsonArray)?.values.orEmpty()) {
                val anim = (item as? DshGoJsonString)?.value
                if (anim == null || !animations.containsKey(anim)) {
                    throw bad("pack-schema", "pack.json: bonus." + state, "bonus 引用的动画不存在")
                }
                list.add(anim)
            }
            val chance = (num(m.values["chance"]) ?: 0.0).coerceIn(0.0, 1.0)
            if (list.isNotEmpty() && chance > 0.0) bonus[state] = DshGoBonus(list, chance)
        }

        return DshGoPetManifest(
            schema = 1, id = id.value, name = name, author = author, license = license, source = source,
            pixelArt = pixelArt, scale = scale, canvasW = canvasW, canvasH = canvasH,
            anchorX = anchorX, anchorBaseline = anchorBaseline, contentBox = contentBox,
            animations = animations, states = states, tiers = tiers, timings = timings,
            reactions = reactions.mapValues { it.value.toList() }, roam = roam, sleepAfterMs = sleepAfter,
            hitBoxes = hitBoxes, idlePool = idlePool, bonus = bonus,
        )
    }

    private fun bad(code: String, msg: String, hint: String) = DshGoPetException(code, msg, hint)
    private fun num(v: DshGoJsonValue?): Double? = (v as? DshGoJsonNumber)?.double
    private fun intOf(v: DshGoJsonValue?, min: Int, max: Int): Int? = (v as? DshGoJsonNumber)?.let { DshGoJson.wholeInt(it, min, max) }
    private fun rect(v: DshGoJsonValue?): DshGoRect? {
        val m = v as? DshGoJsonObject ?: return null
        val x = num(m.values["x"]) ?: return null
        val y = num(m.values["y"]) ?: return null
        val w = num(m.values["w"]) ?: return null
        val h = num(m.values["h"]) ?: return null
        if (w <= 0.0 || h <= 0.0) return null
        return DshGoRect(x, y, w, h)
    }

    /** 规范化重写：只写本 App 认识的字段，绝不携带 codexImport、未知元数据或工坊凭据。 */
    fun canonicalJson(m: DshGoPetManifest): String {
        val sb = StringBuilder()
        sb.append("{\n")
        val fields = ArrayList<String>()
        fun field(name: String, value: String) { fields.add("  " + DshGoJson.quote(name) + ": " + value) }
        fun rectJson(r: DshGoRect) = "{\"x\":" + number(r.x) + ",\"y\":" + number(r.y) + ",\"w\":" + number(r.w) + ",\"h\":" + number(r.h) + "}"
        field("schema", "1")
        field("id", DshGoJson.quote(m.id))
        field("name", DshGoJson.quote(m.name))
        if (m.author.isNotEmpty()) field("author", DshGoJson.quote(m.author))
        if (m.license.isNotEmpty()) field("license", DshGoJson.quote(m.license))
        if (m.source.isNotEmpty()) field("source", DshGoJson.quote(m.source))
        field("pixelArt", m.pixelArt.toString())
        field("scale", m.scale.toString())
        field("canvas", "{\"w\":" + m.canvasW + ",\"h\":" + m.canvasH + "}")
        field("anchor", "{\"x\":" + number(m.anchorX) + ",\"baseline\":" + number(m.anchorBaseline) + "}")
        field("contentBox", rectJson(m.contentBox))
        val anims = m.animations.values.joinToString(",") { a ->
            DshGoJson.quote(a.name) + ":{\"sheet\":" + DshGoJson.quote(a.sheet) +
                ",\"frameW\":" + a.frameW + ",\"frameH\":" + a.frameH + ",\"cols\":" + a.cols +
                ",\"box\":" + rectJson(a.box) +
                ",\"frames\":[" + a.frames.joinToString(",") { f -> "{\"i\":" + f.i + ",\"ms\":" + f.ms + "}" } + "]" +
                ",\"loop\":" + a.loop + "}"
        }
        field("animations", "{" + anims + "}")
        field("states", "{" + m.states.entries.joinToString(",") { (k, v) -> DshGoJson.quote(k) + ":[" + v.joinToString(",") { DshGoJson.quote(it) } + "]" } + "}")
        if (m.tiers.isNotEmpty()) {
            field("tiers", "{" + m.tiers.entries.joinToString(",") { (k, list) ->
                DshGoJson.quote(k) + ":[" + list.joinToString(",") { t -> "{\"min\":" + t.min + ",\"anim\":" + DshGoJson.quote(t.anim) + "}" } + "]"
            } + "}")
        }
        val t = m.timings
        val timingFields = ArrayList<String>()
        fun timingMapObj(name: String, map: Map<String, Long>) {
            if (map.isNotEmpty()) timingFields.add(DshGoJson.quote(name) + ":{" + map.entries.joinToString(",") { (k, v) -> DshGoJson.quote(k) + ":" + v } + "}")
        }
        timingMapObj("minDisplay", t.minDisplay)
        timingMapObj("autoReturn", t.autoReturn)
        timingMapObj("playMs", t.playMs)
        if (t.wakeMs != null) timingFields.add("\"wakeMs\":" + t.wakeMs)
        if (timingFields.isNotEmpty()) field("timings", "{" + timingFields.joinToString(",") + "}")
        if (m.reactions.isNotEmpty()) {
            field("reactions", "{" + m.reactions.entries.joinToString(",") { (k, list) -> DshGoJson.quote(k) + ":[" + list.joinToString(",") { DshGoJson.quote(it) } + "]" } + "}")
        }
        m.roam?.let { r ->
            val parts = ArrayList<String>()
            if (r.anim != null) parts.add("\"anim\":" + DshGoJson.quote(r.anim))
            parts.add("\"faces\":" + DshGoJson.quote(r.facing))
            field("roam", "{" + parts.joinToString(",") + "}")
        }
        field("sleep", "{\"afterMs\":" + m.sleepAfterMs + "}")
        val h = m.hitBoxes
        val hp = ArrayList<String>()
        h.default?.let { hp.add("\"default\":" + rectJson(it)) }
        h.wide?.let { hp.add("\"wide\":" + rectJson(it)) }
        h.sleeping?.let { hp.add("\"sleeping\":" + rectJson(it)) }
        if (h.byAnim.isNotEmpty()) hp.add("\"byAnim\":{" + h.byAnim.entries.joinToString(",") { (k, v) -> DshGoJson.quote(k) + ":" + rectJson(v) } + "}")
        if (h.wideAnims.isNotEmpty()) hp.add("\"wideAnims\":[" + h.wideAnims.joinToString(",") { DshGoJson.quote(it) } + "]")
        if (h.sleepingAnims.isNotEmpty()) hp.add("\"sleepingAnims\":[" + h.sleepingAnims.joinToString(",") { DshGoJson.quote(it) } + "]")
        if (hp.isNotEmpty()) field("hitBoxes", "{" + hp.joinToString(",") + "}")
        val idle = m.idlePool
        val every = "{\"mean\":" + idle.meanMs + ",\"min\":" + idle.minMs + ",\"max\":" + idle.maxMs + "}"
        if (idle.explicit) {
            field("idlePool", "{\"anims\":[" + idle.anims.joinToString(",") { a -> "{\"anim\":" + DshGoJson.quote(a.anim) + ",\"ms\":" + a.ms + ",\"weight\":" + number(a.weight) + "}" } + "],\"everyMs\":" + every + "}")
        } else {
            field("idlePool", "{\"everyMs\":" + every + "}")
        }
        if (m.bonus.isNotEmpty()) {
            field("bonus", "{" + m.bonus.entries.joinToString(",") { (k, b) ->
                DshGoJson.quote(k) + ":{\"anims\":[" + b.anims.joinToString(",") { DshGoJson.quote(it) } + "],\"chance\":" + number(b.chance) + "}"
            } + "}")
        }
        sb.append(fields.joinToString(",\n"))
        sb.append("\n}\n")
        return sb.toString()
    }

    private fun number(d: Double): String {
        if (d == 0.0) return "0"
        if (d.isFinite() && d == Math.rint(d) && Math.abs(d) <= 9_007_199_254_740_992.0) return d.toLong().toString()
        return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
    }
}
