package com.dsh.launcher.core

import java.util.Locale

/**
 * 从用户粘贴/导入的 frpc 配置中提取受控子集并填入引导表单。
 * 不直接执行原始配置：只接受本机 DSH:3080 的一个 tcp 与/或一个 https2http 入口；
 * 证书/私钥的宿主路径不搬到手机，HTTPS 仍需用户在手机上单独导入 PEM。
 */
object FrpConfigImport {
    data class Result(
        val ok: Boolean,
        val settings: FrpConfig.Settings? = null,
        val summary: List<String> = emptyList(),
        val errors: List<String> = emptyList(),
    )

    private class Bad(override val message: String) : Exception(message)
    private data class Tok(val kind: Char, val text: String, val line: Int)

    fun parse(raw: String): Result {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        if (text.isBlank()) return Result(false, errors = listOf("配置内容为空"))
        if (text.length > 256 * 1024) return Result(false, errors = listOf("配置内容超过 256 KiB，已拒绝解析"))
        return try {
            val trimmed = text.trimStart()
            val isIni = trimmed.startsWith("[common]", ignoreCase = true)
            val settings = if (isIni) parseIni(text) else parseTomlSettings(text)
            val check = FrpConfig.validate(settings.copy(enabled = true), certPairPresent = true)
            if (!check.ok) throw Bad(check.errors.joinToString("；"))
            Result(true, settings.copy(enabled = false), summaryOf(settings), emptyList())
        } catch (e: Bad) {
            Result(false, errors = listOf(e.message ?: "配置格式不正确"))
        } catch (t: Throwable) {
            Result(false, errors = listOf("配置格式不正确：" + (t.message ?: t.javaClass.simpleName).take(140)))
        }
    }

    /** 导入文件的有界严格 UTF-8 解码；拒绝超限、非法字节与非 UTF-8 文本。 */
    fun decodeUtf8(bytes: ByteArray): String {
        if (bytes.size > 256 * 1024) throw IllegalArgumentException("配置文件超过 256 KiB，已拒绝导入")
        return try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("文件不是有效的 UTF-8 文本")
        }
    }

    private fun summaryOf(s: FrpConfig.Settings): List<String> {
        val out = ArrayList<String>()
        out.add("frps：" + s.serverAddr + ":" + s.serverPort + " · TLS 到 frps：" + (if (s.tlsEnabled) "开启" else "关闭"))
        if (s.tcpEnabled) out.add("TCP：remotePort=" + s.remotePort + " → 127.0.0.1:3080（公网入口为明文 HTTP）")
        if (s.httpsEnabled) out.add("HTTPS：" + s.domain + " → 127.0.0.1:3080；证书/私钥仍需在手机上单独导入")
        out.add("已填入引导表单；不会自动启用或覆盖已保存配置，请核对后点击保存并应用。")
        return out
    }

    // ---------------- TOML subset parser ----------------
    private fun parseTomlSettings(text: String): FrpConfig.Settings {
        val parser = TomlParser(lexToml(text))
        val root = parser.parseDocument()
        val allowedRoot = setOf("serverAddr", "serverPort", "dnsServer", "auth", "transport", "proxies", "loginFailExit", "user", "clientID", "log", "webServer", "metricsServer")
        val unknownRoot = root.keys.firstOrNull { it !in allowedRoot }
        if (unknownRoot != null) throw Bad("不支持顶层配置项：" + unknownRoot)
        val serverAddr = root["serverAddr"] as? String ?: throw Bad("缺少 serverAddr")
        val serverPort = intVal(root["serverPort"] ?: 7000, "serverPort", 7000)
        root["dnsServer"]?.let { if (it !is String) throw Bad("dnsServer 应为字符串") }
        val auth = mapVal(root["auth"], "auth")
        val unknownAuth = auth.keys.firstOrNull { it != "method" && it != "token" }
        if (unknownAuth != null) throw Bad("不支持 auth." + unknownAuth + "（仅支持 token 认证）")
        val method = (auth["method"] as? String ?: "token").lowercase(Locale.US)
        if (method != "token") throw Bad("仅支持 auth.method = token，不支持：" + method)
        val token = auth["token"] as? String ?: throw Bad("缺少 auth.token（或 token 位于 auth 表外）")
        val transport = mapVal(root["transport"], "transport")
        val unknownTransport = transport.keys.firstOrNull { it != "tls" }
        if (unknownTransport != null) throw Bad("不支持 transport." + unknownTransport + "（仅支持 TLS 开关）")
        val tls = mapVal(transport["tls"], "transport.tls")
        val unknownTls = tls.keys.firstOrNull { it != "enable" }
        if (unknownTls != null) throw Bad("不支持 transport.tls." + unknownTls)
        val tlsEnabled = boolVal(tls["enable"] ?: true, "transport.tls.enable")
        val proxies = (root["proxies"] as? List<*>)?.mapIndexed { i, v -> mapVal(v, "proxies[" + i + "]") } ?: throw Bad("缺少 [[proxies]] 入口")
        if (proxies.isEmpty()) throw Bad("[[proxies]] 中没有任何入口")
        return mapProxies(serverAddr, serverPort, token, tlsEnabled, proxies, toml = true)
    }

    private class TomlParser(private val toks: List<Tok>) {
        private var pos = 0
        private var current: MutableMap<String, Any?> = LinkedHashMap()
        private val root: MutableMap<String, Any?> = LinkedHashMap()

        fun parseDocument(): Map<String, Any?> {
            current = root
            while (pos < toks.size) {
                val t = toks[pos]
                if (t.kind == 'p' && t.text == "[") { parseHeader() } else { parseAssignment() }
            }
            return root
        }

        private fun peek(): Tok? = toks.getOrNull(pos)
        private fun next(): Tok = toks.getOrNull(pos++) ?: throw Bad("配置在行尾意外结束")
        private fun expectSym(sym: String) {
            val t = next()
            if (t.kind != 'p' || t.text != sym) throw Bad("第 " + t.line + " 行需要 '" + sym + "'，实际为 " + t.text)
        }
        private fun parseKeyPath(): List<String> {
            val path = ArrayList<String>()
            while (true) {
                val t = next()
                if (t.kind != 'k') throw Bad("第 " + t.line + " 行需要键名，实际为 " + t.text)
                path.add(t.text)
                val n = peek()
                if (n != null && n.kind == 'p' && n.text == ".") { pos++; continue }
                break
            }
            return path
        }
        private fun parseHeader() {
            expectSym("[")
            val array = peek()?.let { it.kind == 'p' && it.text == "[" } == true
            if (array) expectSym("[")
            val path = parseKeyPath()
            expectSym("]")
            if (array) expectSym("]")
            if (array) {
                if (path.size != 1 || path[0] != "proxies") throw Bad("仅支持 [[proxies]] 数组表")
                val list = root.getOrPut("proxies") { ArrayList<MutableMap<String, Any?>>() } as? MutableList<MutableMap<String, Any?>> ?: throw Bad("proxies 类型不一致")
                val m = LinkedHashMap<String, Any?>(); list.add(m); current = m
            } else {
                if (path.firstOrNull() == "proxies") {
                    val list = root["proxies"] as? List<*> ?: throw Bad("[proxies.*] 必须出现在 [[proxies]] 之后")
                    val last = list.lastOrNull() as? MutableMap<String, Any?> ?: throw Bad("[proxies.*] 缺少所属入口")
                    var obj: Any? = last; current = resolved(obj, path.drop(1))
                } else {
                    current = resolved(root, path)
                }
            }
        }
        private fun resolved(start: Any?, rest: List<String>): MutableMap<String, Any?> {
            var obj: Any? = start
            for (seg in rest) {
                obj = when (val c = obj) {
                    is MutableMap<*, *> -> {
                        val m = c as MutableMap<String, Any?>
                        val existing = m[seg]
                        if (existing == null) { val n = LinkedHashMap<String, Any?>(); m[seg] = n; n }
                        else existing as? MutableMap<String, Any?> ?: throw Bad("键 " + seg + " 不是表")
                    }
                    is List<*> -> {
                        val last = c.lastOrNull() as? MutableMap<String, Any?> ?: throw Bad("数组表缺少元素")
                        val existing = last[seg]
                        if (existing == null) { val n = LinkedHashMap<String, Any?>(); last[seg] = n; n }
                        else existing as? MutableMap<String, Any?> ?: throw Bad("键 " + seg + " 不是表")
                    }
                    else -> throw Bad("表路径错误：" + seg)
                }
            }
            return obj as? MutableMap<String, Any?> ?: throw Bad("表路径无效")
        }
        private fun parseAssignment() {
            val path = parseKeyPath()
            expectSym("=")
            val value = parseValue()
            var m: MutableMap<String, Any?> = current
            for (seg in path.dropLast(1)) {
                val existing = m[seg]
                if (existing == null) { val n = LinkedHashMap<String, Any?>(); m[seg] = n; m = n }
                else m = existing as? MutableMap<String, Any?> ?: throw Bad("键路径冲突：" + seg)
            }
            val leaf = path.last()
            if (m.containsKey(leaf)) throw Bad("配置键重复：" + leaf)
            m[leaf] = value
        }
        private fun parseValue(): Any? {
            val t = next()
            return when {
                t.kind == 's' -> t.text
                t.kind == 'p' && t.text == "[" -> {
                    val arr = ArrayList<Any?>()
                    while (true) {
                        val n = peek() ?: throw Bad("数组未闭合")
                        if (n.kind == 'p' && n.text == "]") { pos++; break }
                        arr.add(parseValue())
                        val sep = next()
                        if (sep.kind == 'p' && sep.text == "]") break
                        if (sep.kind != 'p' || sep.text != ",") throw Bad("第 " + sep.line + " 行数组需要逗号或 ]")
                    }
                    arr
                }
                t.kind == 'p' && t.text == "{" -> parseInlineTable()
                t.kind == 'k' -> parseBareValue(t)
                else -> throw Bad("第 " + t.line + " 行值格式不支持：" + t.text)
            }
        }
        private fun parseInlineTable(): MutableMap<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            while (true) {
                val n = peek() ?: throw Bad("内联表未闭合")
                if (n.kind == 'p' && n.text == "}") { pos++; break }
                val path = parseKeyPath()
                expectSym("=")
                val value = parseValue()
                var target: MutableMap<String, Any?> = m
                for (seg in path.dropLast(1)) {
                    val existing = target[seg]
                    if (existing == null) { val nn = LinkedHashMap<String, Any?>(); target[seg] = nn; target = nn }
                    else target = existing as? MutableMap<String, Any?> ?: throw Bad("内联表键冲突：" + seg)
                }
                val leaf = path.last()
                if (target.containsKey(leaf)) throw Bad("内联表键重复：" + leaf)
                target[leaf] = value
                val sep = next()
                if (sep.kind == 'p' && sep.text == "}") break
                if (sep.kind != 'p' || sep.text != ",") throw Bad("第 " + sep.line + " 行内联表需要逗号或 }")
            }
            return m
        }
        private fun parseBareValue(t: Tok): Any {
            val raw = t.text
            if (raw == "true") return true
            if (raw == "false") return false
            val cleaned = raw.replace("_", "")
            if (Regex("^[+-]?[0-9]+$").matches(cleaned)) return cleaned.toIntOrNull() ?: throw Bad("第 " + t.line + " 行整数超出范围：" + raw)
            throw Bad("第 " + t.line + " 行不支持的裸值：" + raw)
        }
    }

    private fun lexToml(src: String): List<Tok> {
        val out = ArrayList<Tok>(); var i = 0; var line = 1
        fun bad(msg: String): Nothing = throw Bad("第 " + line + " 行 " + msg)
        while (i < src.length) {
            val c = src[i]
            when {
                c == '\n' -> { line++; i++ }
                c == ' ' || c == '\t' -> i++
                c == '#' -> { while (i < src.length && src[i] != '\n') i++ }
                c == '"' || c == '\'' -> {
                    val quote = c; val startLine = line; i++
                    if (i + 1 < src.length && src[i] == quote && src[i + 1] == quote) bad("暂不支持多行三引号字符串")
                    val sb = StringBuilder(); var closed = false
                    while (i < src.length) {
                        val ch = src[i++]
                        if (ch == quote) { closed = true; break }
                        if (ch == '\n' || ch == '\r') bad("字符串未闭合")
                        if (quote == '"') {
                            if (ch == '\\') {
                                if (i >= src.length) bad("转义不完整")
                                when (val e = src[i++]) {
                                    'b' -> sb.append('\b'); 't' -> sb.append('\t'); 'n' -> sb.append('\n'); 'f' -> sb.append('\u000c'); 'r' -> sb.append('\r')
                                    '"' -> sb.append('"'); '\\' -> sb.append('\\')
                                    'u', 'U' -> {
                                        val n = if (e == 'u') 4 else 8
                                        if (i + n > src.length) bad("Unicode 转义不完整")
                                        val hex = src.substring(i, i + n); i += n
                                        val cp = hex.toIntOrNull(16) ?: bad("Unicode 转义无效")
                                        sb.appendCodePoint(cp)
                                    }
                                    else -> bad("不支持的转义字符：" + e)
                                }
                            } else sb.append(ch)
                        } else sb.append(ch)
                    }
                    if (!closed) bad("字符串未闭合")
                    out.add(Tok('s', sb.toString(), startLine))
                }
                c in ".,=[]{}" -> { out.add(Tok('p', c.toString(), line)); i++ }
                else -> {
                    val start = i
                    while (i < src.length && !src[i].isWhitespace() && src[i] !in "#.,=[]{}") i++
                    if (i == start) bad("非法字符：" + src[i])
                    out.add(Tok('k', src.substring(start, i), line))
                }
            }
        }
        return out
    }

    // ---------------- legacy INI subset parser ----------------
    private fun parseIni(text: String): FrpConfig.Settings {
        val sections = LinkedHashMap<String, LinkedHashMap<String, String>>()
        var cur: LinkedHashMap<String, String>? = null
        for ((index, rawLine) in text.lines().withIndex()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                val name = line.substring(1, line.length - 1).trim().lowercase(Locale.US)
                if (name.isEmpty() || name.startsWith("[")) throw Bad("第 " + (index + 1) + " 行 INI 节名无效")
                if (sections[name]?.isNotEmpty() == true) throw Bad("INI 节重复：" + name)
                cur = sections.getOrPut(name) { LinkedHashMap() }
                continue
            }
            val map = cur ?: throw Bad("第 " + (index + 1) + " 行位于 [common] 之外")
            val eq = line.indexOf('=')
            if (eq <= 0) throw Bad("第 " + (index + 1) + " 行需要 key = value")
            val key = line.substring(0, eq).trim().lowercase(Locale.US)
            var value = line.substring(eq + 1).trim()
            if (value.length >= 2 && ((value.first() == '"' && value.last() == '"') || (value.first() == '\'' && value.last() == '\''))) value = value.substring(1, value.length - 1)
            if (map.containsKey(key)) throw Bad("INI 键重复：" + key)
            map[key] = value
        }
        val common = sections.remove("common") ?: throw Bad("旧版 INI 缺少 [common]")
        val protocol = common["protocol"]?.lowercase(Locale.US)
        if (protocol != null && protocol != "tcp") throw Bad("仅支持 protocol = tcp，不支持：" + protocol)
        val method = common["authentication_method"]?.lowercase(Locale.US) ?: "token"
        if (method != "token") throw Bad("仅支持 token 认证")
        val token = common["token"] ?: common["privilege_token"] ?: throw Bad("缺少 [common] token")
        val serverAddr = common["server_addr"] ?: throw Bad("缺少 [common] server_addr")
        val serverPort = iniInt(common["server_port"] ?: "7000", "server_port")
        val tls = iniBool(common["tls_enable"] ?: "false", "tls_enable")
        val proxies = ArrayList<Map<String, Any?>>()
        for ((name, m) in sections) {
            val type = (m["type"] ?: "").lowercase(Locale.US)
            val p = LinkedHashMap<String, Any?>()
            p["name"] = name; p["type"] = type
            when (type) {
                "tcp" -> {
                    val allowed = setOf("type", "local_ip", "local_port", "remote_port", "use_encryption", "use_compression")
                    val bad = m.keys.firstOrNull { it !in allowed }
                    if (bad != null) throw Bad("TCP 节 " + name + " 包含暂不支持/未保留的配置项：" + bad)
                    for (omit in listOf("use_encryption", "use_compression")) if (m[omit] != null && iniBool(m[omit]!!, omit)) throw Bad("TCP 节 " + name + " 的 " + omit + " 尚未支持")
                    p["localIP"] = m["local_ip"] ?: "127.0.0.1"
                    p["localPort"] = iniInt(m["local_port"] ?: throw Bad("TCP 节缺少 local_port"), "local_port")
                    p["remotePort"] = iniInt(m["remote_port"] ?: throw Bad("TCP 节缺少 remote_port"), "remote_port")
                }
                "https" -> {
                    val allowed = setOf("type", "local_ip", "local_port", "custom_domains", "plugin", "plugin_local_addr", "plugin_crt_path", "plugin_key_path", "plugin_host_header_rewrite")
                    val bad = m.keys.firstOrNull { it !in allowed }
                    if (bad != null) throw Bad("HTTPS 节 " + name + " 包含暂不支持/未保留的配置项：" + bad)
                    val plug = (m["plugin"] ?: throw Bad("旧版 INI HTTPS 节需要 plugin = https2http")).lowercase(Locale.US)
                    if (plug != "https2http") throw Bad("HTTPS 插件仅支持 https2http")
                    val plugin = LinkedHashMap<String, Any?>()
                    plugin["type"] = plug
                    val addr = m["plugin_local_addr"] ?: ((m["local_ip"] ?: "127.0.0.1") + ":" + (m["local_port"] ?: throw Bad("HTTPS 节缺少 plugin_local_addr 或 local_port")))
                    plugin["localAddr"] = addr
                    m["plugin_crt_path"]?.let { plugin["crtPath"] = it }
                    m["plugin_key_path"]?.let { plugin["keyPath"] = it }
                    m["plugin_host_header_rewrite"]?.let { plugin["hostHeaderRewrite"] = it }
                    val domains = (m["custom_domains"] ?: throw Bad("HTTPS 节缺少 custom_domains")).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    p["customDomains"] = domains; p["plugin"] = plugin
                }
                else -> throw Bad("不支持代理类型：" + type.ifEmpty { "缺失" } + "（仅支持 tcp、https + https2http）")
            }
            proxies.add(p)
        }
        if (proxies.isEmpty()) throw Bad("INI 没有代理节")
        return mapProxies(serverAddr, serverPort, token, tls, proxies, toml = false)
    }
    private fun iniInt(raw: String, label: String): Int = raw.replace("_", "").toIntOrNull() ?: throw Bad("INI " + label + " 应为整数")
    private fun iniBool(raw: String, label: String): Boolean = when (raw.trim().lowercase(Locale.US)) {
        "true", "yes", "on", "1" -> true
        "false", "no", "off", "0" -> false
        else -> throw Bad("INI " + label + " 应为 true/false")
    }

    private fun mapVal(v: Any?, label: String): Map<String, Any?> = when (v) {
        is Map<*, *> -> @Suppress("UNCHECKED_CAST") (v as Map<String, Any?>)
        null -> emptyMap()
        else -> throw Bad(label + " 应为表")
    }
    private fun intVal(v: Any?, label: String, default: Int? = null): Int = when {
        v == null && default != null -> default
        v is Int -> v
        else -> throw Bad(label + " 应为整数")
    }
    private fun boolVal(v: Any?, label: String): Boolean = when (v) {
        is Boolean -> v
        else -> throw Bad(label + " 应为 true/false")
    }
    private fun strVal(m: Map<String, Any?>, key: String, label: String = key): String = m[key] as? String ?: throw Bad(label + " 应为字符串")

    private fun mapProxies(serverAddr: String, serverPort: Int, token: String, tlsEnabled: Boolean, proxies: List<Map<String, Any?>>, toml: Boolean): FrpConfig.Settings {
        var tcp: Int? = null; var domain: String? = null
        for ((idx, raw) in proxies.withIndex()) {
            val enabled = raw["enabled"]?.let { boolVal(it, "proxies.enabled") } ?: true
            if (!enabled) continue
            val type = (raw["type"] as? String ?: throw Bad("第 " + (idx + 1) + " 个代理缺少 type")).lowercase(Locale.US)
            when (type) {
                "tcp" -> {
                    val allowed = setOf("name", "type", "enabled", "localIP", "localPort", "remotePort")
                    val badKey = raw.keys.firstOrNull { it !in allowed }
                    if (badKey != null) throw Bad("TCP 入口包含暂不支持/未保留的配置项：" + badKey)
                    if (tcp != null) throw Bad("当前仅支持一个指向本机 DSH 的 TCP 入口")
                    val ip = raw["localIP"]?.let { it as? String ?: throw Bad("localIP 应为字符串") }?.trim()?.lowercase(Locale.US) ?: FrpConfig.DSH_HOST
                    if (ip !in setOf("127.0.0.1", "localhost")) throw Bad("TCP localIP 必须是 127.0.0.1，不能转发其他主机：" + ip)
                    val lp = intVal(raw["localPort"] ?: throw Bad("TCP 入口缺少 localPort"), "localPort")
                    if (lp != FrpConfig.DSH_PORT) throw Bad("TCP localPort 必须为 " + FrpConfig.DSH_PORT + "（本机 DSH），实际为 " + lp)
                    val rp = intVal(raw["remotePort"] ?: throw Bad("TCP 入口缺少 remotePort"), "remotePort")
                    if (rp !in 1..65535) throw Bad("TCP remotePort 需在 1..65535")
                    tcp = rp
                }
                "https" -> {
                    if (domain != null) throw Bad("当前仅支持一个指向本机 DSH 的 HTTPS 入口")
                    val plugin = mapVal(raw["plugin"], "https 代理缺少 [proxies.plugin] https2http")
                    val pType = (plugin["type"] as? String ?: "").lowercase(Locale.US)
                    if (pType != "https2http") throw Bad("HTTPS 插件仅支持 type = https2http，实际为 " + (pType.ifEmpty { "缺失" }))
                    val allowedPlugin = setOf("type", "localAddr", "crtPath", "keyPath", "hostHeaderRewrite")
                    val badP = plugin.keys.firstOrNull { it !in allowedPlugin }
                    if (badP != null) throw Bad("https2http 插件包含暂不支持/未保留的配置项：" + badP)
                    val allowed = setOf("name", "type", "enabled", "customDomains", "plugin")
                    val badKey = raw.keys.firstOrNull { it !in allowed }
                    if (badKey != null) throw Bad("HTTPS 入口包含暂不支持/未保留的配置项：" + badKey)
                    val local = plugin["localAddr"] as? String ?: throw Bad("https2http 缺少 plugin.localAddr")
                    val normalized = local.trim().lowercase(Locale.US).removePrefix("http://")
                    if (normalized !in setOf("127.0.0.1:" + FrpConfig.DSH_PORT, "localhost:" + FrpConfig.DSH_PORT)) throw Bad("https2http localAddr 必须为 127.0.0.1:3080（本机 DSH），实际为 " + local)
                    plugin["crtPath"]?.let { if (it !is String) throw Bad("crtPath 应为字符串路径") }
                    plugin["keyPath"]?.let { if (it !is String) throw Bad("keyPath 应为字符串路径") }
                    val domains = raw["customDomains"] as? List<*> ?: throw Bad("HTTPS 入口缺少 customDomains = [\"域名\"]")
                    if (domains.size != 1 || domains[0] !is String) throw Bad("HTTPS 入口需且仅需一个 customDomains 域名")
                    val d = FrpConfig.normalizeDomain(domains[0] as String) ?: throw Bad("customDomains 不是有效精确 DNS 域名")
                    domain = d
                }
                else -> throw Bad("不支持代理类型：" + type + "（仅支持 tcp、https + https2http）")
            }
        }
        if (tcp == null && domain == null) throw Bad("没有启用的受支持入口（tcp 或 https）")
        return FrpConfig.Settings(enabled = false, serverAddr = serverAddr.trim(), serverPort = serverPort, token = token, tlsEnabled = tlsEnabled, tcpEnabled = tcp != null, remotePort = tcp ?: 0, publicHost = "", httpsEnabled = domain != null, domain = domain ?: "")
    }
}
