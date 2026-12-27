package com.dsh.launcher.ui.miuix.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dsh.launcher.core.FrpCertStore
import com.dsh.launcher.core.FrpConfig
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

data class FrpSettingsUiState(
    val draft: FrpConfig.Settings = FrpConfig.Settings(),
    val tokenInput: String = "",
    val tokenSaved: Boolean = false,
    val importSummary: List<String> = emptyList(),
    val installedVersion: String? = null,
    val installedShaPrefix: String? = null,
    val downloading: Boolean = false,
    val downloadDone: Long = 0L,
    val downloadTotal: Long = 0L,
    val certStatus: FrpCertStore.CertStatus = FrpCertStore.CertStatus(),
    val draftValidation: List<String> = emptyList(),
    val dshUp: Boolean = false,
    val processAlive: Boolean = false,
    val connected: Boolean = false,
    val retryPending: Boolean = false,
    val dnsServer: String? = null,
    val lastError: String? = null,
    val logs: List<String> = emptyList(),
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    val showEnableConfirm: Boolean = false,
    val showClearConfirm: Boolean = false,
)

@Composable
fun FrpSettingsScreen(
    state: FrpSettingsUiState,
    onBack: () -> Unit,
    onDraftChange: (FrpConfig.Settings) -> Unit,
    onTokenInput: (String) -> Unit,
    onPasteConfig: () -> Unit,
    onImportConfigFile: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onPickCert: () -> Unit,
    onPickKey: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onConfirmEnable: () -> Unit,
    onSave: () -> Unit,
    onCopy: (String) -> Unit,
    onRequestClear: () -> Unit,
    onCancelClear: () -> Unit,
    onConfirmClear: () -> Unit,
) {
    val s = state.draft
    var showLogs by remember { mutableStateOf(false) }
    MiuixPage(title = "FRP 远程访问", onBack = onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 28.dp)) {
            PageIntro("FRP REMOTE ACCESS", "公网固定入口，只转发本机 DSH", "frpc 主动连接你已有的公网 frps；只暴露 127.0.0.1:3080 的 DSH。现有局域网访问保持不变。配对仍由 DSH 官方远程连接负责，启动器不保存 DSH token 或配对凭据。")
            SectionTitle("粘贴 / 导入已有配置")
            GroupCard {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("直接粘贴剪贴板配置", onClick = onPasteConfig, enabled = !state.busy && !state.downloading)
                    SecondaryButton("导入 frpc 配置文件…", onClick = onImportConfigFile, enabled = !state.busy && !state.downloading)
                    StatusLine("支持 frpc TOML（v0.52+ 常见写法）及旧版 INI 的 token、TCP、HTTPS+https2http 子集：只接受指向 127.0.0.1:3080 的一个 TCP 和/或一个 HTTPS 入口，拒绝其它代理类型、任意转发目标及未保留选项。导入只解析并填入下方表单，不保存、不自动启用、不覆盖已保存配置；原配置中的证书/私钥路径不会搬到手机，HTTPS 仍需在下方单独导入 PEM。配置文本不会写入日志。")
                    if (state.importSummary.isNotEmpty()) {
                        HorizontalDivider()
                        for (line in state.importSummary) Text("• " + line, style = MiuixTheme.textStyles.body2, color = if (line.startsWith("已填入")) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface)
                    }
                }
            }
            SectionTitle("frpc 程序")
            GroupCard {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pct = if (state.downloading && state.downloadTotal > 0L) ((state.downloadDone * 100L) / state.downloadTotal).toInt() else 0
                    Text(
                        when {
                            state.downloading -> "正在从官方 GitHub Release 下载并校验… " + pct + "% (" + state.downloadDone + " / " + state.downloadTotal + ")"
                            state.installedVersion == FrpConfig.VERSION -> "已安装官方 frpc v" + state.installedVersion + " · SHA-256 " + (state.installedShaPrefix ?: "") + "…"
                            state.installedVersion != null -> "已安装旧版本 v" + state.installedVersion + "；建议重新下载 v" + FrpConfig.VERSION
                            else -> "尚未安装。首次使用需在线下载；不内置到 APK。"
                        },
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    StatusLine("来源：github.com/fatedier/frp 官方 v" + FrpConfig.VERSION + " Linux arm64；归档 SHA-256 固定校验。许可证 Apache-2.0（安装后保存官方 LICENSE）。")
                    if (state.downloading) {
                        SecondaryButton("取消下载", onClick = onCancelDownload, enabled = !state.busy)
                    } else {
                        PrimaryButton(if (state.installedVersion == null) "下载并校验 frpc v" + FrpConfig.VERSION else "重新校验 / 下载 frpc", onClick = onDownload, enabled = !state.busy)
                    }
                }
            }
            state.notice?.let { Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary) }
            state.error?.let { Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error) }
            SectionTitle("总开关")
            GroupCard {
                ToggleRow(
                    title = "FRP 远程访问",
                    subtitle = if (s.enabled) "已保存为开启；关闭后立即终止 frpc 并撤下公网入口" else "默认关闭。开启会把本机 DSH 暴露到公网 frps，请先阅读下方风险",
                    checked = s.enabled,
                    enabled = !state.busy && !state.downloading,
                    onCheckedChange = onToggle,
                )
                HorizontalDivider()
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val phase = when {
                        state.downloading -> "正在下载 frpc…"
                        state.busy -> "正在应用设置…"
                        !s.enabled -> "未开启"
                        state.lastError != null && !state.processAlive -> "frpc 异常 · " + state.lastError
                        state.processAlive && state.connected -> "运行中 · frpc 已连接 frps，公网隧道可用"
                        state.processAlive -> "frpc 已启动，等待登录 frps / 创建代理…"
                        state.retryPending -> "连接已退出，等待自动重试"
                        state.draftValidation.isNotEmpty() -> "配置不完整 · 请修正后保存"
                        !state.dshUp -> "已开启 · 等待 DSH 启动"
                        else -> "已开启 · 正在准备 frpc…"
                    }
                    Text(phase, style = MiuixTheme.textStyles.title2, fontWeight = FontWeight.Bold, color = if (state.lastError != null && s.enabled) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurface)
                    StatusLine("DSH 本机回环：" + (if (state.dshUp) "运行中" else "未运行") + " · frpc：" + (if (state.processAlive) "进程存活" else "未运行") + " · 登录状态：" + (if (state.connected) "已连接" else "未连接"))
                    if (s.enabled && state.dnsServer != null) StatusLine("当前网络系统 DNS：" + state.dnsServer + "（已写入 frpc 配置用于解析 frps 域名）")
                    if (s.enabled && state.lastError != null && state.processAlive) {
                        Spacer(Modifier.height(4.dp))
                        Text("最近错误：" + state.lastError, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    }
                    if (state.logs.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        SecondaryButton(if (showLogs) "收起 frpc 日志" else "展开 frpc 最近日志", onClick = { showLogs = !showLogs })
                        if (showLogs) {
                            Spacer(Modifier.height(4.dp))
                            Text(state.logs.takeLast(24).joinToString("\n"), style = MiuixTheme.textStyles.footnote2, fontFamily = FontFamily.Monospace, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                }
            }
            SectionTitle("服务器与认证（公共）")
            GroupCard {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiuixInputField(s.serverAddr, { onDraftChange(s.copy(serverAddr = it.trim())) }, "frps 地址（IPv4 / 域名）", enabled = !state.busy && !state.downloading)
                    StatusLine("只填地址，不含 http://、路径或端口；frps 端口请填下一项。")
                    MiuixInputField(s.serverPort.toString(), { v -> v.filter { it.isDigit() }.toIntOrNull()?.let { onDraftChange(s.copy(serverPort = it)) } }, "frps bindPort（默认 7000）", enabled = !state.busy && !state.downloading, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    StatusLine(if (state.tokenSaved) "Token 已保存但不在界面回显；留空保留原值，输入新内容可替换。" else "Token 必填，输入时以圆点遮挡，不会回显明文。")
                    MiuixPasswordField(state.tokenInput, onTokenInput, if (state.tokenSaved) "Token（已保存，留空保留）" else "frps auth.token（必填）", enabled = !state.busy && !state.downloading)
                    HorizontalDivider()
                    ToggleRow(title = "TLS 加密 frpc↔frps 连接", subtitle = "默认开启；只保护手机到 frps 的隧道，不会把 TCP 公网入口变成 HTTPS", checked = s.tlsEnabled, enabled = !state.busy && !state.downloading, onCheckedChange = { onDraftChange(s.copy(tlsEnabled = it)) })
                }
            }
            SectionTitle("公网入口（至少一种）")
            GroupCard {
                ToggleRow(title = "TCP 公网端口入口", subtitle = "简单但为明文 HTTP：不要用于长期公网访问", checked = s.tcpEnabled, enabled = !state.busy && !state.downloading, onCheckedChange = { onDraftChange(s.copy(tcpEnabled = it)) })
                if (s.tcpEnabled) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiuixInputField(s.remotePort.toString(), { v -> val n = v.filter { it.isDigit() }.toIntOrNull() ?: 0; onDraftChange(s.copy(remotePort = n)) }, "remotePort", enabled = !state.busy && !state.downloading, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        StatusLine("frps 上的公网 TCP 端口，范围 1..65535。")
                        MiuixInputField(s.publicHost, { onDraftChange(s.copy(publicHost = it.trim())) }, "公网主机（可空）", enabled = !state.busy && !state.downloading)
                        StatusLine("留空默认同 frps 地址；仅公网访问主机与 frps 地址不同时填写。")
                    }
                }
                HorizontalDivider()
                ToggleRow(title = "HTTPS 自定义域名入口（推荐）", subtitle = "需要域名 DNS 指向 frps、frps vhostHTTPSPort=443，并在此导入匹配证书/私钥", checked = s.httpsEnabled, enabled = !state.busy && !state.downloading, onCheckedChange = { onDraftChange(s.copy(httpsEnabled = it)) })
                if (s.httpsEnabled) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiuixInputField(s.domain, { onDraftChange(s.copy(domain = it.trim())) }, "HTTPS 精确域名", enabled = !state.busy && !state.downloading)
                        StatusLine("只填域名本身，例如 dsh.example.com；不要带 https:// 或端口。")
                        SecondaryButton(if (state.certStatus.certPresent) "更换证书链 PEM" else "导入证书链 PEM", onClick = onPickCert, enabled = !state.busy && !state.downloading)
                        state.certStatus.certSummary?.let { StatusLine("证书：" + it) }
                        SecondaryButton(if (state.certStatus.keyPresent) "更换私钥 PEM" else "选择未加密私钥 PEM", onClick = onPickKey, enabled = !state.busy && !state.downloading)
                        StatusLine("私钥：" + (state.certStatus.keySummary ?: "未导入"))
                        StatusLine("证书/私钥只保存在应用私有目录；frpc 的 https2http 在手机侧终止 TLS 后转发到 127.0.0.1:3080。")
                    }
                }
            }
            SectionTitle("DSH 公网地址")
            GroupCard {
                val ep = FrpConfig.endpoints(s)
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ep.httpsUrl != null) {
                        Text("推荐 HTTPS 主入口", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text(ep.httpsUrl, style = MiuixTheme.textStyles.title2, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        SecondaryButton("复制 HTTPS 地址", onClick = { onCopy(ep.httpsUrl) }, enabled = !state.busy)
                    }
                    if (ep.tcpUrl != null) {
                        Text("TCP 明文入口（frpc↔frps 的 TLS 不保护浏览器到 frps 这一段）", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                        Text(ep.tcpUrl, style = MiuixTheme.textStyles.title2, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        SecondaryButton("复制 TCP 地址", onClick = { onCopy(ep.tcpUrl) }, enabled = !state.busy)
                    }
                    if (ep.tcpUrl == null && ep.httpsUrl == null) StatusLine("完成入口字段后将在这里显示固定公网地址。")
                    StatusLine("同时启用时 DSH 的 public-url（远程连接页复制链接/二维码）优先使用 HTTPS；TCP、HTTPS 与局域网 .local 是不同 authority，各自独立配对与持久登录。")
                }
            }
            if (state.draftValidation.isNotEmpty()) {
                SectionTitle("需要修正")
                GroupCard { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { for (e in state.draftValidation) Text("• " + e, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error) } }
            }
            SectionTitle("应用设置")
            GroupCard {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(if (state.busy) "正在应用…" else "保存并应用", onClick = onSave, enabled = !state.busy && !state.downloading)
                    SecondaryButton("清除 FRP 配置与证书", onClick = onRequestClear, enabled = !state.busy && !state.downloading)
                    StatusLine("改动公网 host/domain/端口后需要重启本机回环 DSH 以更新官方 trusted-host/public-url；正在进行的网页会话会短暂中断。")
                }
            }
            SectionTitle("frps 前置与安全边界")
            GroupCard {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("• 你需要在公网服务器部署兼容 frp v" + FrpConfig.VERSION + " 的 frps，设置 auth.method=token 与高强度 auth.token、绑定端口；TCP 模式还要放行 remotePort（以及 frps allowPorts），HTTPS 模式还须配置 vhostHTTPSPort=443 并让域名 DNS 指向该服务器。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text("• TCP 入口是明文 HTTP：公网链路上的登录链接、配对码、cookie 与内容可能被窃听；仅建议临时测试，长期公网使用请选 HTTPS。HTTPS 证书与私钥由你负责申请、匹配及续期；frps 只转发 TLS，终止在手机 frpc。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text("• frp token 泄露会让攻击者连接你的 frps；私钥泄露会危及域名 HTTPS。配置与 token 存应用私有空间；日志不打印 token/私钥，但为了协议运行它们会以明文写入 frpc 可读的私有配置/证书文件。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text("• 启动器只允许转发 127.0.0.1:3080，拒绝任意本地服务/完整 TOML；公网访问仍必须通过 DSH 官方登录与配对，关闭 FRP 只断开隧道，不撤销 DSH 中已配对设备。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            MiuixConfirmDialog(
                show = state.showEnableConfirm,
                title = "开启 FRP 公网访问？",
                message = "启用后，手机会主动连接你配置的 frps，把本机 DSH 暴露到公网入口。请确认 frps token、账号与服务器归你控制并已加固。\n\n若使用 TCP 入口：访客到 frps 是明文 HTTP，登录/配对/会话内容有窃听风险；长期公网使用推荐 HTTPS 域名。\n\n配置或更改入口可能短暂重启本机 DSH；官方配对和本机访问不会被绕过。",
                confirmText = "我了解风险，开启 FRP",
                dismissText = "取消",
                danger = true,
                onDismiss = { onToggle(false) },
                onConfirm = onConfirmEnable,
            )
            MiuixConfirmDialog(
                show = state.showClearConfirm,
                title = "清除 FRP 配置与证书？",
                message = "将停止 frpc、删除已保存的 frps Token、证书、私钥与日志，并移除 DSH 的公网 trusted-host/public-url。已下载的 frpc 程序保留；现有局域网设置不变。DSH 中已批准的远程设备仍需在官方远程连接页撤销。",
                confirmText = "清除配置与证书",
                dismissText = "取消",
                danger = true,
                onDismiss = onCancelClear,
                onConfirm = onConfirmClear,
            )
        }
    }
}
