package io.github.haperwu.bsbforpiliplus.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.haperwu.bsbforpiliplus.ui.InfoCard
import io.github.haperwu.bsbforpiliplus.ui.MiuixPage
import io.github.haperwu.bsbforpiliplus.ui.Section
import io.github.haperwu.bsbforpiliplus.ui.SpacerLine
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import io.github.haperwu.bsbforpiliplus.ui.data.UploaderRule
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Uploader-scoped rules: the Android equivalent of the extension's `uploaderSkipRules`
 * (skip the first N seconds of a channel) and `whitelistedChannels`.
 *
 * <p>The hooked side only sees the uploader *name* (artist field of the media session), not the uid,
 * so matching is by containment on the name.
 */
@Composable
fun RulesPage(settings: Settings, innerPadding: PaddingValues) {
    var whitelist by remember { mutableStateOf(settings.whitelist()) }
    var rules by remember { mutableStateOf(settings.uploaderRules()) }
    var error by remember { mutableStateOf("") }
    val ruleName = rememberTextFieldState()
    val ruleSeconds = rememberTextFieldState()
    val whitelistName = rememberTextFieldState()
    val currentArtist = settings.currentVideo().artist

    fun addRule() {
        val name = ruleName.text.toString().trim()
        val seconds = ruleSeconds.text.toString().trim().toIntOrNull()
        if (name.isEmpty()) {
            error = "请填写 UP 主名称"
        } else if (seconds == null || seconds <= 0) {
            error = "请填写正整数秒数"
        } else {
            error = ""
            rules = rules + UploaderRule(name, seconds, true)
            settings.setUploaderRules(rules)
            ruleName.setTextAndPlaceCursorAtEnd("")
            ruleSeconds.setTextAndPlaceCursorAtEnd("")
        }
    }

    MiuixPage(innerPadding) {
        item {
            Section("UP 主开头跳过") {
                InfoCard {
                    Text(
                        text = "匹配到该 UP 主时，开播后直接跳到第 N 秒（对应插件的 uploaderSkipRules）。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                TextField(
                    state = ruleName,
                    label = "UP 主名称",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                TextField(
                    state = ruleSeconds,
                    label = "跳过到第几秒",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = { addRule() }) { Text("添加规则") }
                    if (currentArtist.isNotEmpty()) {
                        Button(
                            onClick = { ruleName.setTextAndPlaceCursorAtEnd(currentArtist) },
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text("填入当前 UP 主") }
                    }
                }
            }
        }
        if (rules.isNotEmpty()) {
            item {
                Section("已添加的规则") {
                    rules.forEach { rule ->
                        SwitchPreference(
                            title = rule.name,
                            summary = "播放到第 ${rule.seconds} 秒",
                            checked = rule.enabled,
                            onCheckedChange = { checked ->
                                rules = rules.map {
                                    if (it.name == rule.name) it.copy(enabled = checked) else it
                                }
                                settings.setUploaderRules(rules)
                            },
                        )
                        TextButton(
                            text = "删除",
                            onClick = {
                                rules = rules.filterNot { it.name == rule.name }
                                settings.setUploaderRules(rules)
                            },
                            colors = ButtonDefaults.textButtonColors(),
                            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                        )
                    }
                }
            }
        }
        item {
            Section("白名单") {
                InfoCard {
                    Text(
                        text = "白名单里的 UP 主不做任何跳过与提示（对应插件的 whitelistedChannels）。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextField(
                        state = whitelistName,
                        label = "UP 主名称",
                        useLabelAsPlaceholder = true,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val name = whitelistName.text.toString().trim()
                            if (name.isNotEmpty() && name !in whitelist) {
                                whitelist = whitelist + name
                                settings.setWhitelist(whitelist)
                                whitelistName.setTextAndPlaceCursorAtEnd("")
                            }
                        },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("加入") }
                }
                if (currentArtist.isNotEmpty()) {
                    TextButton(
                        text = "把当前 UP 主（$currentArtist）加入白名单",
                        onClick = {
                            if (currentArtist !in whitelist) {
                                whitelist = whitelist + currentArtist
                                settings.setWhitelist(whitelist)
                            }
                        },
                        modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                    )
                }
                whitelist.forEach { name ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(name, style = MiuixTheme.textStyles.body1)
                        TextButton(
                            text = "移除",
                            onClick = {
                                whitelist = whitelist - name
                                settings.setWhitelist(whitelist)
                            },
                            colors = ButtonDefaults.textButtonColors(),
                        )
                    }
                }
            }
        }
        item { SpacerLine(4) }
    }
}
