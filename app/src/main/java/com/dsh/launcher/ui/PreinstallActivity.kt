package com.dsh.launcher.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dsh.launcher.core.PreinstallCatalog
import com.dsh.launcher.core.PreinstallPlugin
import com.dsh.launcher.core.PreinstallSource
import com.dsh.launcher.core.PreinstallStore
import com.dsh.launcher.ui.miuix.components.*
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 首装前的可选在线内容选择页：仅 DSH 第三方插件。 */
class PreinstallActivity : AppCompatActivity() {
    private val selected = mutableStateListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected.addAll(PreinstallStore.pending(this))
        setMiuixContent {
            PreinstallScreen(
                selected = selected,
                onToggle = { id -> if (id in selected) selected.remove(id) else selected.add(id) },
                onBack = { finish() },
                onContinue = {
                    // 唯一写入点：未知 id 由 Store/Codec 统一丢弃；空集合明确表示跳过。
                    PreinstallStore.setPending(this, selected.toSet())
                    setResult(RESULT_OK)
                    finish()
                },
            )
        }
    }
}

@Composable
private fun PreinstallScreen(
    selected: List<String>,
    onToggle: (String) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    val count = selected.size
    MiuixPage(
        title = "预装内容",
        onBack = onBack,
        bottomBar = {
            Column(
                Modifier.fillMaxWidth()
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                Text(
                    if (count == 0) "未选择预装项 · 仅安装 5 个内置组件"
                    else "已选 $count 个插件 · 安装时在线获取（npm / GitHub）",
                    style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(8.dp))
                PrimaryButton(
                    text = if (count == 0) "跳过预装并安装" else "安装并启动（已选 $count 项）",
                    onClick = onContinue,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
        ) {
            item {
                Box(Modifier.padding(horizontal = 12.dp)) {
                    PageIntro(
                        kicker = "首次安装 · 可选",
                        title = "按需选择第三方扩展",
                        body = "5 个平台内置组件始终随包安装。下面可按需勾选运行中的 DSH " +
                            PreinstallCatalog.SOURCE_DSH_VERSION +
                            " 的第三方扩展，选中后仅在安装阶段在线获取（npm / GitHub），不打入 APK。npm 项在安装时解析 registry 的 latest 稳定版，GitHub 项解析默认分支最新提交；为获取刚发布的版本，本次安装仅放开 pnpm 的发布冷却期，依赖构建脚本审批与 DSH 版本兼容检查仍然生效，因此最新版可能仍被拒绝安装。默认全部未选，不选也可继续；本次未选或安装失败的项目，之后可在「插件与扩展」页随时安装。标注实验/开发版的插件可能有桌面依赖，请按需选择；Magpie 已移至启动器「设置」按需安装。",
                    )
                }
            }
            item { SectionTitle("第三方 DSH 插件") }
            items(items = PreinstallCatalog.plugins, key = { it.packageName }) { item ->
                PreinstallPluginCard(item, item.packageName in selected) { onToggle(item.packageName) }
            }
        }
    }
}

@Composable
private fun PreinstallPluginCard(item: PreinstallPlugin, checked: Boolean, onToggle: () -> Unit) {
    val target = if (item.source == PreinstallSource.GITHUB)
        "GitHub · " + (item.githubRepo ?: item.packageName) + " · 默认分支最新提交（安装时解析）"
    else "npm · " + item.packageName + "@latest（安装时解析）"
    Card(
        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
    ) {
        CheckboxPreference(
            title = item.title,
            summary = "${item.summary}\n$target\n仅放开 pnpm 发布冷却期；构建脚本审批与 DSH 兼容检查仍生效。",
            checked = checked,
            onCheckedChange = { onToggle() },
            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}
