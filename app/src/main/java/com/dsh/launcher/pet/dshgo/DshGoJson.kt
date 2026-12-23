package com.dsh.launcher.pet.dshgo
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
sealed class DshGoJsonValue
data class DshGoJsonObject(val values: LinkedHashMap<String, DshGoJsonValue>) : DshGoJsonValue()
data class DshGoJsonArray(val values: List<DshGoJsonValue>) : DshGoJsonValue()
data class DshGoJsonString(val value: String) : DshGoJsonValue()
data class DshGoJsonNumber(val raw: String, val decimal: BigDecimal, val double: Double) : DshGoJsonValue()
data class DshGoJsonBool(val value: Boolean) : DshGoJsonValue()
object DshGoJsonNull : DshGoJsonValue()
/**
 * 严格 JSON 读取器。Android JSONObject/org.json 会静默覆盖重复键，且对孤立代理字符、
 * 非有限数和 BOM 的行为不适合作为不可信包的校验门。
 */
object DshGoJson {
    private class Failure(val code: String, message: String) : Exception(message)
    fun parseUtf8(bytes: ByteArray, maxDepth: Int = 60): DshGoJsonObject {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            throw DshGoPetException("json-bom", "pack.json 带 UTF-8 BOM", "请用无 BOM 的 UTF-8 编码保存清单")
        }
        val text = try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            throw DshGoPetException("json-utf8", "pack.json 不是合法的 UTF-8", "请重新以 UTF-8 保存清单", e)
        }
        return try {
            val p = Parser(text, maxDepth)
            val value = p.readValue(0)
            p.skipWs()
            if (!p.atEnd()) p.fail("json-trailing", "JSON 值后还有多余内容")
            value as? DshGoJsonObject
                ?: throw DshGoPetException("json-syntax", "pack.json 顶层必须是对象", "最外层应使用 { }")
        } catch (e: Failure) {
            throw DshGoPetException(e.code, e.message ?: "JSON 不合法", "请对照 DSH-Go 宠物包字段说明修正 pack.json")
        }
    }
    private class Parser(private val s: String, private val maxDepth: Int) {
        private var i = 0
        fun atEnd() = i >= s.length
        fun fail(code: String, msg: String): Nothing = throw Failure(code, msg)
        fun skipWs() {
            while (i < s.length) {
                when (s[i]) {
                    ' ', '\t', '\r', '\n' -> i++
                    else -> return
                }
            }
        }
        fun readValue(depth: Int): DshGoJsonValue {
            skipWs()
            if (i >= s.length) fail("json-syntax", "JSON 意外结束")
            val c = s[i]
            return when (c) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> DshGoJsonString(readString())
                't' -> { literal("true"); DshGoJsonBool(true) }
                'f' -> { literal("false"); DshGoJsonBool(false) }
                'n' -> { literal("null"); DshGoJsonNull }
                else -> if (c == '-' || c in '0'..'9') readNumber() else fail("json-syntax", "JSON 在位置 " + i + " 出现意外字符")
            }
        }
        private fun literal(word: String) {
            if (!s.regionMatches(i, word, 0, word.length)) fail("json-syntax", "JSON 字面量不合法")
            i += word.length
        }
        private fun readObject(depth: Int): DshGoJsonObject {
            if (depth > maxDepth) fail("json-depth", "JSON 嵌套超过 " + maxDepth + " 层")
            i++
            val map = LinkedHashMap<String, DshGoJsonValue>()
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return DshGoJsonObject(map) }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') fail("json-syntax", "对象的键必须是字符串")
                val key = readString()
                if (map.containsKey(key)) fail("json-duplicate-key", "JSON 有重复键：" + key)
                skipWs()
                if (i >= s.length || s[i] != ':') fail("json-syntax", "对象键后缺少冒号")
                i++
                map[key] = readValue(depth)
                skipWs()
                if (i >= s.length) fail("json-syntax", "对象未闭合")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return DshGoJsonObject(map) }
                    else -> fail("json-syntax", "对象成员之间缺少逗号")
                }
            }
        }
        private fun readArray(depth: Int): DshGoJsonArray {
            if (depth > maxDepth) fail("json-depth", "JSON 嵌套超过 " + maxDepth + " 层")
            i++
            val list = ArrayList<DshGoJsonValue>()
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return DshGoJsonArray(list) }
            while (true) {
                list.add(readValue(depth))
                skipWs()
                if (i >= s.length) fail("json-syntax", "数组未闭合")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return DshGoJsonArray(list) }
                    else -> fail("json-syntax", "数组元素之间缺少逗号")
                }
            }
        }
        private fun readString(): String {
            if (s[i] != '"') fail("json-syntax", "缺少字符串起始引号")
            i++
            val b = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("json-syntax", "转义序列不完整")
                        val e = s[i++]
                        when (e) {
                            '"' -> b.append('"')
                            '\\' -> b.append('\\')
                            '/' -> b.append('/')
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000c')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("json-syntax", "Unicode 转义不完整")
                                val cp = s.substring(i, i + 4).toIntOrNull(16) ?: fail("json-syntax", "Unicode 转义不是十六进制")
                                i += 4
                                if (cp in 0xD800..0xDBFF) {
                                    if (i + 6 > s.length || s[i] != '\\' || s[i + 1] != 'u') fail("json-isolated-surrogate", "存在孤立的高代理字符")
                                    val lo = s.substring(i + 2, i + 6).toIntOrNull(16) ?: fail("json-syntax", "Unicode 转义不是十六进制")
                                    if (lo !in 0xDC00..0xDFFF) fail("json-isolated-surrogate", "高低代理字符没有成对出现")
                                    i += 6
                                    b.append(cp.toChar()).append(lo.toChar())
                                } else if (cp in 0xDC00..0xDFFF) {
                                    fail("json-isolated-surrogate", "存在孤立的低代理字符")
                                } else b.append(cp.toChar())
                            }
                            else -> fail("json-syntax", "未知转义：" + e)
                        }
                    }
                    c < ' ' -> fail("json-control", "字符串里存在未转义的控制字符")
                    c.isHighSurrogate() -> {
                        if (i >= s.length || !s[i].isLowSurrogate()) fail("json-isolated-surrogate", "存在孤立的高代理字符")
                        b.append(c).append(s[i++])
                    }
                    c.isLowSurrogate() -> fail("json-isolated-surrogate", "存在孤立的低代理字符")
                    else -> b.append(c)
                }
            }
            fail("json-syntax", "字符串未闭合")
        }
        private fun readNumber(): DshGoJsonNumber {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) fail("json-number", "数字不完整")
            if (s[i] == '0') i++
            else if (s[i] in '1'..'9') { while (i < s.length && s[i].isDigit()) i++ }
            else fail("json-number", "数字格式不合法")
            if (i < s.length && s[i] == '.') {
                i++
                if (i >= s.length || !s[i].isDigit()) fail("json-number", "小数部分为空")
                while (i < s.length && s[i].isDigit()) i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || !s[i].isDigit()) fail("json-number", "指数部分为空")
                while (i < s.length && s[i].isDigit()) i++
            }
            val raw = s.substring(start, i)
            val dec = try { BigDecimal(raw) } catch (e: Exception) { fail("json-number", "数字超出可解析范围") }
            val d = dec.toDouble()
            if (!d.isFinite()) fail("json-number", "数字不是有限值")
            return DshGoJsonNumber(raw, dec, d)
        }
    }
    fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (c < ' ') b.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code)) else b.append(c)
            }
        }
        return b.append('"').toString()
    }
    fun roundHalfAway(d: Double): Long = BigDecimal.valueOf(d).setScale(0, RoundingMode.HALF_UP).toLong()
    fun roundHalfAway(n: DshGoJsonNumber): Long = n.decimal.setScale(0, RoundingMode.HALF_UP).toLong()
    fun wholeInt(n: DshGoJsonNumber, min: Int, max: Int): Int? {
        val scaled = n.decimal.stripTrailingZeros()
        if (scaled.scale() > 0) return null
        return try {
            val v = scaled.intValueExact()
            if (v in min..max) v else null
        } catch (_: ArithmeticException) { null }
    }
}
