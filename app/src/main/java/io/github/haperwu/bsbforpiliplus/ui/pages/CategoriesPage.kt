package io.github.haperwu.bsbforpiliplus.ui.pages

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import io.github.haperwu.bsbforpiliplus.ui.MiuixPage
import io.github.haperwu.bsbforpiliplus.ui.Section
import io.github.haperwu.bsbforpiliplus.ui.SpacerLine
import io.github.haperwu.bsbforpiliplus.ui.data.Categories
import io.github.haperwu.bsbforpiliplus.ui.data.CategoryAction
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * One row per SponsorBlock category, with the four policies the browser extension exposes
 * (`CategorySkipOption`: Disabled / ShowOverlay / ManualSkip / AutoSkip).
 *
 * <p>Categories whose server payload can only be `mute` / `full` / `poi` still get a row: the engine
 * ignores policies that do not apply to the action type, and the summary spells out the action types.
 */
@Composable
fun CategoriesPage(settings: Settings, innerPadding: PaddingValues) {
    val state = remember { mutableStateMapOf<String, CategoryAction>().apply { putAll(settings.categoryOptions()) } }

    MiuixPage(innerPadding) {
        item {
            Section("分类策略") {
                Text(
                    text = "关闭：忽略该类片段；只提示：只弹提示不跳；手动跳过：弹通知由你点；自动跳过：直接跳。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Categories.all.forEach { meta ->
            item(key = meta.id) {
                Section(meta.label) {
                    OverlayDropdownPreference(
                        title = "处理方式",
                        summary = "服务端动作类型：" + meta.actions.joinToString(" / "),
                        items = CategoryAction.entries.map { it.label },
                        selectedIndex = (state[meta.id] ?: meta.default).let { action ->
                            CategoryAction.entries.indexOfFirst { it == action }.coerceAtLeast(0)
                        },
                        onSelectedIndexChange = { index ->
                            val action = CategoryAction.entries[index]
                            state[meta.id] = action
                            settings.setCategoryOption(meta.id, action)
                        },
                    )
                }
            }
        }
        item { SpacerLine(4) }
    }
}
