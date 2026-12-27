package com.dsh.launcher.core

import java.io.ByteArrayOutputStream

/** RFC 6762 最小 mDNS 报文编解码（IPv4 A + _http._tcp 服务记录），纯 Kotlin 可单测。 */
object MdnsPackets {
    const val GROUP = "224.0.0.251"
    const val PORT = 5353
    const val TYPE_A = 1
    const val TYPE_PTR = 12
    const val TYPE_TXT = 16
    const val TYPE_SRV = 33
    const val TYPE_ANY = 255
    const val CLASS_IN = 1
    const val SERVICE_TYPE = "_http._tcp.local"
    const val SERVICES_META = "_services._dns-sd._udp.local"

    data class Config(
        val hostname: String,
        val ipv4: String,
        val port: Int = LanAccessPolicy.LAN_PORT,
        val instance: String = "DshLauncher-" + hostname.removePrefix("dsh-").substringBefore("."),
        val ttlSeconds: Int = 120,
    ) {
        val serviceInstance: String get() = "$instance.$SERVICE_TYPE"
    }

    data class Reply(val bytes: ByteArray, val multicast: Boolean)
    private data class Question(val name: String, val type: Int, val qClass: Int)
    private data class Answer(val name: String, val type: Int, val ttl: Int, val rdata: ByteArray)

    private fun u16(data: ByteArray, off: Int): Int = ((data[off].toInt() and 0xff) shl 8) or (data[off + 1].toInt() and 0xff)

    private fun putU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value shr 8) and 0xff)
        out.write(value and 0xff)
    }

    private fun putU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value shr 24) and 0xff).toInt())
        out.write(((value shr 16) and 0xff).toInt())
        out.write(((value shr 8) and 0xff).toInt())
        out.write((value and 0xff).toInt())
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > 63) continue
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
    }

    private fun skipName(data: ByteArray, start: Int): Int? {
        var pos = start
        var jumps = 0
        var end = -1
        while (pos < data.size) {
            val len = data[pos].toInt() and 0xff
            if (len == 0) {
                if (end < 0) end = pos + 1
                return end
            }
            if (len and 0xc0 == 0xc0) {
                if (pos + 1 >= data.size) return null
                if (end < 0) end = pos + 2
                val ptr = ((len and 0x3f) shl 8) or (data[pos + 1].toInt() and 0xff)
                if (++jumps > 16 || ptr >= data.size) return null
                pos = ptr
                continue
            }
            if (len and 0xc0 != 0) return null
            pos += 1 + len
            if (pos > data.size) return null
        }
        return null
    }

    private fun encodeName(out: ByteArrayOutputStream, name: String) = writeName(out, name)

    private fun buildRecord(out: ByteArrayOutputStream, a: Answer) {
        encodeName(out, a.name)
        putU16(out, a.type)
        putU16(out, CLASS_IN)
        putU32(out, a.ttl.toLong() and 0xffffffffL)
        putU16(out, a.rdata.size)
        out.write(a.rdata)
    }

    private fun nameRdata(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        encodeName(out, name)
        return out.toByteArray()
    }

    private fun srvRdata(config: Config): ByteArray {
        val out = ByteArrayOutputStream()
        putU16(out, 0) // priority
        putU16(out, 0) // weight
        putU16(out, config.port)
        encodeName(out, config.hostname)
        return out.toByteArray()
    }

    private fun txtRdata(): ByteArray {
        val value = "path=/".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(value.size)
        out.write(value)
        return out.toByteArray()
    }

    private fun answersFor(nameRaw: String, type: Int, ttl: Int, config: Config): List<Answer> {
        val name = nameRaw.trimEnd('.').lowercase()
        val host = config.hostname.lowercase()
        val result = ArrayList<Answer>()
        when {
            name == host && (type == TYPE_A || type == TYPE_ANY) -> {
                val ip = LanAccessPolicy.ipv4Bytes(config.ipv4) ?: return emptyList()
                if (ttl > 0 || type == TYPE_A || type == TYPE_ANY) result.add(Answer(config.hostname, TYPE_A, ttl, ip))
            }
            name == SERVICE_TYPE && (type == TYPE_PTR || type == TYPE_ANY) -> {
                result.add(Answer(SERVICE_TYPE, TYPE_PTR, ttl, nameRdata(config.serviceInstance)))
            }
            name == SERVICES_META && (type == TYPE_PTR || type == TYPE_ANY) -> {
                result.add(Answer(SERVICES_META, TYPE_PTR, ttl, nameRdata(SERVICE_TYPE)))
            }
            name == config.serviceInstance.lowercase() && (type == TYPE_SRV || type == TYPE_ANY) -> {
                result.add(Answer(config.serviceInstance, TYPE_SRV, ttl, srvRdata(config)))
            }
            name == config.serviceInstance.lowercase() && (type == TYPE_TXT || type == TYPE_ANY) -> {
                result.add(Answer(config.serviceInstance, TYPE_TXT, ttl, txtRdata()))
            }
        }
        return result
    }

    private fun encodeResponse(id: Int, questions: List<Question>, answers: List<Answer>): ByteArray {
        val out = ByteArrayOutputStream()
        putU16(out, id)
        putU16(out, 0x8400) // QR + AA, opcode 0, NOERROR
        putU16(out, questions.size)
        putU16(out, answers.size)
        putU16(out, 0)
        putU16(out, 0)
        for (q in questions) {
            encodeName(out, q.name)
            putU16(out, q.type)
            putU16(out, q.qClass)
        }
        for (a in answers) buildRecord(out, a)
        return out.toByteArray()
    }

    /** 解析一个 DNS 查询并给出应答；非查询/畸形/无匹配返回 null，不抛出。 */
    fun answerQuery(data: ByteArray, sourcePort: Int, config: Config): Reply? {
        if (data.size < 12) return null
        val flags = u16(data, 2)
        if (flags and 0x8000 != 0) return null
        if ((flags shr 11) and 0x0f != 0) return null
        val qd = u16(data, 4)
        if (qd <= 0 || qd > 32) return null
        val questions = ArrayList<Question>()
        var pos = 12
        repeat(qd) {
            val nameEnd = skipName(data, pos) ?: return null
            // 重新读取名字字符串（支持压缩指针）
            val sb = StringBuilder()
            var p = pos
            var jumps = 0
            var advanced = false
            while (p < data.size) {
                val len = data[p].toInt() and 0xff
                if (len == 0) break
                if (len and 0xc0 == 0xc0) {
                    if (++jumps > 16 || p + 1 >= data.size) return null
                    p = ((len and 0x3f) shl 8) or (data[p + 1].toInt() and 0xff)
                    if (p >= data.size) return null
                    continue
                }
                if (len and 0xc0 != 0 || p + 1 + len > data.size) return null
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(data, p + 1, len, Charsets.UTF_8))
                p += 1 + len
                advanced = true
            }
            if (!advanced && nameEnd <= pos) return null
            pos = nameEnd
            if (pos + 4 > data.size) return null
            val qtype = u16(data, pos)
            val qclass = u16(data, pos + 2) and 0x7fff
            pos += 4
            if (qclass == CLASS_IN || qclass == TYPE_ANY) questions.add(Question(sb.toString(), qtype, CLASS_IN))
        }
        if (questions.isEmpty()) return null
        val answers = ArrayList<Answer>()
        for (q in questions) {
            for (a in answersFor(q.name, q.type, config.ttlSeconds, config)) {
                if (answers.none { it.name.equals(a.name, true) && it.type == a.type && it.rdata.contentEquals(a.rdata) }) answers.add(a)
            }
        }
        if (answers.isEmpty()) return null
        val multicast = sourcePort == PORT
        val id = if (multicast) 0 else u16(data, 0)
        return Reply(encodeResponse(id, questions, answers), multicast)
    }

    /** 主动公告：A + SRV + TXT + PTR；goodbye 时所有 TTL 为 0。 */
    fun announcement(config: Config, goodbye: Boolean = false): ByteArray {
        val ttl = if (goodbye) 0 else config.ttlSeconds
        val answers = listOf(
            Answer(config.hostname, TYPE_A, ttl, LanAccessPolicy.ipv4Bytes(config.ipv4) ?: byteArrayOf(0, 0, 0, 0)),
            Answer(SERVICE_TYPE, TYPE_PTR, ttl, nameRdata(config.serviceInstance)),
            Answer(config.serviceInstance, TYPE_SRV, ttl, srvRdata(config)),
            Answer(config.serviceInstance, TYPE_TXT, ttl, txtRdata()),
        )
        return encodeResponse(0, emptyList(), answers)
    }
}
