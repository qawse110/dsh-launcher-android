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
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 局域网访问页面的只读呈现状态；业务与网络生命周期由 Activity/LanAccessRuntime 持有。 */
data class LanAccessUiState(
    val enabled: Boolean = false,
    val fixedUrl: String = "",
    val fallbackUrl: String? = null,
    val authority: String = "",
    val ready: Boolean = false,
    val waitingForLan: Boolean = false,
    val dshRunning: Boolean = false,
    val relayRunning: Boolean = false,
    val mdnsRunning: Boolean = false,
    val activeConnections: Int = 0,
    val tailscaleIp: String? = null,
    val tailscaleInterface: String? = null,
    val tailscaleUrl: String? = null,
    val tailscaleRelayRunning: Boolean = false,
    val tailscaleError: String? = null,
    val tailscaleActiveConnections: Int = 0,
    val error: String? = null,
    val mdnsError: String? = null,
    val busy: Boolean = false,
    val notice: String? = null,
    val showEnableConfirm: Boolean = false,
)

@Composable
fun LanAccessScreen(
    state: LanAccessUiState,
    onBack: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onConfirmEnable: () -> Unit,
    onCopyFixed: () -> Unit,
    onCopyTailscale: () -> Unit,
) {
    MiuixPage(title = "局域网访问", onBack = onBack) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 28.dp)
        ) {
            PageIntro(
                kicker = "LOCAL NETWORK + TAILSCALE",
                title = "Wi-Fi 与 Tailscale，稳定访问",
                body = "让同一私有局域网内的设备通过固定 .local 地址访问手机上的 DSH；开启时若检测到在线 Tailscale，还会额外发布手机 Tailnet IP:3090。各入口独立配对，认证与撤销沿用 DSH 官方远程连接，启动器不保存 cookie、配对码或密码。"
            )
            SectionTitle("总开关")
            GroupCard {
                ToggleRow(
                    title = "局域网访问",
                    subtitle = if (state.enabled) "已开启；关闭后远端立即断开，本机访问保持可用" else "默认关闭。仅在可信家庭/私有 Wi-Fi 下开启",
                    checked = state.enabled,
                    enabled = !state.busy,
                    onCheckedChange = onToggle,
                )
                HorizontalDivider()
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    val tailscaleReady = state.enabled && state.dshRunning && state.tailscaleIp != null && state.tailscaleRelayRunning
                    val channels = listOfNotNull(if (state.ready) "Wi-Fi 固定地址" else null, if (tailscaleReady) "Tailscale" else null)
                    val tone = when {
                        state.dshRunning && state.enabled && channels.isNotEmpty() -> "运行中 · " + channels.joinToString(" + ") + " 可用"
                        !state.enabled -> "未开启"
                        state.busy -> "正在应用设置…"
                        !state.dshRunning -> "已开启 · 等待 DSH 启动"
                        state.error != null -> "Wi-Fi 入口监听失败"
                        state.tailscaleIp != null && state.tailscaleError != null -> "Tailscale 入口监听失败"
                        state.mdnsError != null -> "Wi-Fi 中继可用，固定域名发布失败"
                        state.tailscaleIp != null -> "Tailscale 在线 · 正在准备安全入口…"
                        state.waitingForLan -> "等待连接可用的 Wi-Fi / Tailscale"
                        else -> "正在准备安全入口…"
                    }
                    Text(tone, style = MiuixTheme.textStyles.title1, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                    if (state.enabled) {
                        Spacer(Modifier.height(4.dp))
                        StatusLine("DSH 本机回环：${if (state.dshRunning) "运行中" else "未运行"} · Wi-Fi 中继：${if (state.relayRunning) "监听中" else "未监听"} · mDNS：${if (state.mdnsRunning) "已发布" else "未发布"} · 活动连接 ${state.activeConnections}")
                        StatusLine("Tailscale 中继：${if (state.tailscaleIp == null) "未检测到在线 Tailscale" else if (state.tailscaleRelayRunning) "监听中 ${state.tailscaleIp}:3090" else "已检测到 ${state.tailscaleIp}，尚未监听"} · 活动连接 ${state.tailscaleActiveConnections}")
                    }
                    state.notice?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary)
                    }
                    state.error?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    }
                    state.mdnsError?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(it, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.error)
                    }
                }
            }
            if (state.enabled) {
                SectionTitle("固定地址")
                GroupCard {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
                        Text("请让已配对设备始终打开这个地址：", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Spacer(Modifier.height(6.dp))
                        Text(state.fixedUrl, style = MiuixTheme.textStyles.title2, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(10.dp))
                        SecondaryButton("复制固定地址", onClick = onCopyFixed, enabled = !state.busy)
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(10.dp))
                        StatusLine("当前局域网 IP：${state.fallbackUrl ?: "尚未获取到可用的私网 IPv4"}")
                        if (state.fallbackUrl != null) {
                            StatusLine("备用地址（仅临时诊断）：${state.fallbackUrl}")
                        }
                        Spacer(Modifier.height(4.dp))
                        StatusLine("固定地址由启动器通过 mDNS 发布并自动跟随 Wi-Fi IP 变化；登录 cookie 绑定固定主机名:端口。备用 IP 变化会改变 authority，不能代替固定地址用于长期配对。")
                    }
                }
                SectionTitle("Tailscale 访问")
                GroupCard {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.tailscaleIp != null && state.tailscaleUrl != null) {
                            Text("检测到在线 ${state.tailscaleInterface ?: "tailscale"} · ${state.tailscaleIp}", style = MiuixTheme.textStyles.title2, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.onSurface)
                            Text(state.tailscaleUrl, style = MiuixTheme.textStyles.title2, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.primary)
                            SecondaryButton("复制 Tailscale 地址", onClick = onCopyTailscale, enabled = !state.busy)
                            val relayText = if (!state.enabled) "总开关未开启，尚未监听 Tailscale 入口。" else if (state.tailscaleRelayRunning) "仅监听 ${state.tailscaleIp}:3090 · 活动连接 ${state.tailscaleActiveConnections}" else state.tailscaleError ?: "已检测到地址，尚未监听；等待 DSH 就绪或稍后重试。"
                            Text(relayText, style = MiuixTheme.textStyles.body2, color = if (state.tailscaleError != null && state.tailscaleError !in relayText) MiuixTheme.colorScheme.onSurfaceVariantSummary else if (state.tailscaleRelayRunning) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.error)
                        } else {
                            Text("未检测到在线的 Tailscale 专用接口（tailscale0，100.64.0.0/10 IPv4）。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            StatusLine(if (state.enabled) "这不影响 Wi-Fi 局域网。请先登录 Tailscale 并启用 VPN；连接后会自动出现并发布入口。" else "开启局域网访问后，才会随在线 Tailscale 自动发布入口。")
                        }
                        StatusLine("仅同一 tailnet 且 ACL 允许访问手机此端口的对端可达；仍需 DSH 官方登录与配对审批，启动器不绕过认证。")
                        StatusLine("此数值 IP:3090 是独立 authority：与 .local、FRP 的 cookie 不通用，需要分别配对；设备重新注册 Tailscale 导致 IP 改变后要用新地址重新配对。不提供 MagicDNS 名称或跨隧道 mDNS。")
                        StatusLine("Tailscale 段由 WireGuard 加密，但访问入口仍是 HTTP，依靠 Tailnet ACL 与 DSH 认证保护；只应在受信 tailnet 上开启。")
                    }
                }
                SectionTitle("安全边界（请先阅读）")
                GroupCard {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("• 传输为明文 HTTP：局域网内的其他设备可能窃听或篡改登录、配对码与会话内容。仅用于你信任的家庭/私有 Wi-Fi；不要在公共 Wi-Fi、共享办公/校园网络或不可信设备旁开启。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("• 启动器只监听 Wi-Fi/热点/以太网选出的一个 RFC1918 私网 IPv4:3090，并在总开关开启且检测到在线 tailscale0 时额外只监听其 100.64.0.0/10 IPv4:3090；不绑定 0.0.0.0、蜂窝或其他 VPN/公网地址。不提供公网转发，请勿在路由器映射端口。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("• 其他设备仍必须通过 DSH 官方认证与配对审批；启动器只转发原始 TCP 字节，不绕过认证，不展示/保存 token 或 cookie。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("• 路由器开启 AP 隔离、屏蔽组播或设备间互通会令固定域名不可达；Windows DNS Client 可用 Resolve-DnsName 解析，但 Edge/Chrome 与 Android Chrome 等浏览器未必使用 mDNS，可能仍需备用 IP 或使用 FRP 远程访问。当前备用 IP 尚未加入 DSH trusted-host，仅作诊断显示。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
                SectionTitle("使用官方远程连接配对")
                GroupCard {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        StepLine("1", "让对方设备连接同一 Wi-Fi，用浏览器打开上面的固定地址（不要用备用 IP 做长期配对）。")
                        StepLine("2", "对方登录页点“Pair this device / 配对”，记录页面显示的一次性配对码与倒计时。")
                        StepLine("3", "在这台手机已登录的 DSH Web 打开“设置 → Remote connection / 远程连接”，核对配对码并批准。")
                        StepLine("4", "对方会自动登录；以后直接打开固定地址即可。配对有效期、设备列表和撤销都在 DSH 的远程连接页面管理。")
                        StatusLine("如果手机当前不在已登录的 DSH Web，请先返回本机 DSH 正常进入；启动器不代替 DSH 确认配对码。")
                    }
                }
            } else {
                SectionTitle("开启后会发生什么")
                GroupCard {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("• 启动器会按需重启本机回环的 DSH web 以加载官方局域网入口参数（活动会话可能短暂中断），但 DSH 仍只监听 127.0.0.1:3080。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("• 固定地址由启动器生成并永久保存，例如 http://dsh-xxxx.local:3090/；其他设备需在同一局域网并支持 mDNS。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("• 关闭开关会立即停止 LAN 监听与 mDNS 公告，不影响本机访问；DSH 中已有的配对记录由官方远程连接页面管理。", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
            MiuixConfirmDialog(
                show = state.showEnableConfirm,
                title = "开启局域网访问？",
                message = "开启后，同一 Wi-Fi 的其他设备可访问固定地址 http://<固定主机名>.local:3090/；若检测到在线 Tailscale，还会自动向同一 tailnet 发布 http://<Tailscale IP>:3090/。各入口仍需 DSH 官方登录与配对（cookie 不通用）。\n\n请注意：Wi-Fi 段传输为明文 HTTP，登录/配对/会话内容可能被局域网内其他设备窃听；Tailscale 段由 WireGuard 加密但仍受 tailnet ACL 与 DSH 认证保护。仅用于你信任的家庭 Wi-Fi 与 tailnet，不要在公共或不可信网络开启。\n\n若 DSH 正在运行，本机 web 会短暂重启以加载官方局域网/Tailscale 参数。",
                confirmText = "我了解风险，开启",
                dismissText = "取消",
                danger = true,
                onDismiss = { onToggle(false) },
                onConfirm = onConfirmEnable,
            )
        }
    }
}

@Composable
private fun StepLine(number: String, text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(number, style = MiuixTheme.textStyles.title2, fontWeight = FontWeight.Bold, color = MiuixTheme.colorScheme.primary)
        Text(text, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
    }
}
