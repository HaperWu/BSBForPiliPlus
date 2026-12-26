package io.github.haperwu.bsbforpiliplus.ui.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.haperwu.bsbforpiliplus.ui.InfoCard
import io.github.haperwu.bsbforpiliplus.ui.InfoLine
import io.github.haperwu.bsbforpiliplus.ui.MiuixPage
import io.github.haperwu.bsbforpiliplus.ui.Section
import io.github.haperwu.bsbforpiliplus.ui.SpacerLine
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Composable
fun SettingsPage(settings: Settings, innerPadding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val serversState = rememberTextFieldState(settings.serversRaw)
    var testResult by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var verbose by remember { mutableStateOf(settings.verbose) }
    var hideIcon by remember { mutableStateOf(settings.hideIcon) }
    val userIdState = rememberTextFieldState(settings.userId)
    val bindingsState = rememberTextFieldState(settings.bindingsRaw)
    var stats by remember { mutableStateOf(statsSnapshot(settings)) }
    var overlayEnabled by remember { mutableStateOf(settings.overlayEnabled) }
    var playhead by remember { mutableStateOf(settings.overlayPlayhead) }
    var overlayHeight by remember { mutableStateOf(settings.overlayHeightDp) }
    var overlayBottom by remember { mutableStateOf(settings.overlayBottomDp) }
    var overlayOpacity by remember { mutableStateOf(settings.overlayOpacity) }
    var calibrating by remember { mutableStateOf(settings.overlayCalibrating) }
    var overlayMode by remember { mutableStateOf(settings.overlayMode) }
    val bottomPinned = overlayMode == "bottom"
    val effectiveBottom = if (bottomPinned) 0 else overlayBottom
    val exportState = rememberTextFieldState("")
    var importMessage by remember { mutableStateOf("") }

    MiuixPage(innerPadding) {
        item {
            Section("服务器") {
                InfoCard {
                    Text(
                        text = "按顺序回退，逗号或换行分隔。查询走 /api/skipSegments/<bvid 的 sha256 前 4 位>，" +
                            "失败时回退到 ?videoID=&cid=；cid → bvid 解析需要访问 api.bilibili.com。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                TextField(
                    state = serversState,
                    label = "服务器地址",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            settings.serversRaw = serversState.text.toString()
                            testResult = "已保存"
                        },
                    ) { Text("保存") }
                    Button(
                        onClick = {
                            if (testing) return@Button
                            settings.serversRaw = serversState.text.toString()
                            testing = true
                            testResult = "测试中…"
                            scope.launch {
                                val report = withContext(Dispatchers.IO) {
                                    probeServers(settings.servers())
                                }
                                testResult = report
                                testing = false
                            }
                        },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text(if (testing) "测试中…" else "测试连通性") }
                }
                if (testResult.isNotEmpty()) {
                    Text(
                        text = testResult,
                        style = MiuixTheme.textStyles.footnote2,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    )
                }
            }
        }
        item {
            Section("统计") {
                InfoCard {
                    InfoLine("累计跳过", "${stats.first} 段", emphasize = true)
                    InfoLine("节省时间", stats.second)
                    InfoLine("静音片段", "${stats.third} 段")
                    InfoLine("贡献", "${settings.contributed} 次")
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        text = "清零统计",
                        onClick = {
                            settings.resetStats()
                            stats = statsSnapshot(settings)
                        },
                        colors = ButtonDefaults.textButtonColors(),
                    )
                    TextButton(
                        text = "刷新",
                        onClick = { stats = statsSnapshot(settings) },
                        colors = ButtonDefaults.textButtonColors(),
                    )
                }
            }
        }
        item {
            Section("进度条标记") {
                InfoCard {
                    Text(
                        text = "在 PiliPlus 播放页的进度条上画出片段：赞助推广绿色、自我推广琥珀色、付费内容紫色、片头片尾蓝灰。\n" +
                            "色带直接加在 PiliPlus 的 DecorView 里，不需要无障碍，也不需要悬浮窗权限。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                SwitchPreference(
                    title = "启用进度条标记",
                    summary = "关闭后不显示色带",
                    checked = overlayEnabled,
                    onCheckedChange = {
                        overlayEnabled = it
                        settings.overlayEnabled = it
                    },
                )
                SwitchPreference(
                    title = "显示播放头",
                    summary = "在标记条上画一条白色游标表示当前播放位置",
                    checked = playhead,
                    onCheckedChange = {
                        playhead = it
                        settings.overlayPlayhead = it
                    },
                )
                OverlayDropdownPreference(
                    title = "标记高度",
                    summary = "进度条上的色带粗细",
                    items = listOf("2 dp", "4 dp", "6 dp", "8 dp"),
                    selectedIndex = listOf(2, 4, 6, 8).indexOf(overlayHeight).coerceAtLeast(0),
                    onSelectedIndexChange = { index ->
                        val value = listOf(2, 4, 6, 8)[index]
                        overlayHeight = value
                        settings.overlayHeightDp = value
                    },
                )
                val bottomOptions = remember(effectiveBottom, bottomPinned) {
                    if (bottomPinned) listOf(0)
                    else (listOf(60, 80, 96, 120, 160, 200, 240, 280) + effectiveBottom).distinct().sorted()
                }
                OverlayDropdownPreference(
                    title = "位置档位",
                    summary = "给每一档各存一套偏移；自动识别靠状态栏是否隐藏。「始终置底」固定贴在窗口最下沿，偏移恒为 0 dp",
                    items = listOf("自动识别", "始终播放页", "始终全屏", "始终置底"),
                    selectedIndex = when (overlayMode) {
                        "page" -> 1
                        "full" -> 2
                        "bottom" -> 3
                        else -> 0
                    },
                    onSelectedIndexChange = { index ->
                        overlayMode = when (index) {
                            1 -> "page"
                            2 -> "full"
                            3 -> "bottom"
                            else -> "auto"
                        }
                        settings.overlayMode = overlayMode
                        if (overlayMode == "bottom" && calibrating) {
                            calibrating = false
                            settings.overlayCalibrating = false
                        }
                    },
                )
                OverlayDropdownPreference(
                    title = "距底部距离",
                    summary = if (bottomPinned) "始终置底档固定为 0 dp（不参与校准，切到其它档位后再调整）"
                    else "当前 $effectiveBottom dp；用下面的校准模式可以 2 dp 一步微调",
                    items = bottomOptions.map { "$it dp" },
                    selectedIndex = bottomOptions.indexOf(effectiveBottom).coerceAtLeast(0),
                    enabled = !bottomPinned,
                    onSelectedIndexChange = { index ->
                        val value = bottomOptions[index]
                        overlayBottom = value
                        settings.overlayBottomDp = value
                    },
                )
                SwitchPreference(
                    title = "校准模式（音量键移动色带）",
                    summary = if (bottomPinned) "「始终置底」档固定贴底、偏移 0 dp，不需要校准"
                    else "打开后到 PiliPlus 播放页按音量上/下键（每次 2 dp），把色带压到进度条上；" +
                        "改动会立即回写并保存，关掉本开关即可退出。当前 $effectiveBottom dp",
                    checked = calibrating,
                    enabled = !bottomPinned,
                    onCheckedChange = {
                        calibrating = it
                        settings.overlayCalibrating = it
                    },
                )
                OverlayDropdownPreference(
                    title = "不透明度",
                    summary = "只影响标记色带",
                    items = listOf("40%", "60%", "85%", "100%"),
                    selectedIndex = listOf(40, 60, 85, 100).indexOf(overlayOpacity).coerceAtLeast(2),
                    onSelectedIndexChange = { index ->
                        val value = listOf(40, 60, 85, 100)[index]
                        overlayOpacity = value
                        settings.overlayOpacity = value
                    },
                )
                Text(
                    text = "不需要无障碍服务，也不需要悬浮窗权限：色带是直接加在 PiliPlus 播放页 " +
                        "DecorView 里的一个子 View，跟着页面一起显示/销毁。",
                    style = MiuixTheme.textStyles.footnote2,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                )
            }
        }
        item {
            Section("导入 / 导出") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            exportState.setTextAndPlaceCursorAtEnd(settings.exportJson())
                            importMessage = "已生成配置 JSON，可复制"
                        },
                    ) { Text("导出到下方") }
                    Button(
                        onClick = {
                            clipboard(context)?.setPrimaryClip(
                                ClipData.newPlainText("bsb-config", settings.exportJson()),
                            )
                            importMessage = "已复制到剪贴板"
                        },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("复制") }
                }
                TextField(
                    state = exportState,
                    label = "配置 JSON",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 8),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            val text = clipboard(context)
                                ?.primaryClip
                                ?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)
                                ?.coerceToText(context)
                                ?.toString()
                                .orEmpty()
                            if (text.isBlank()) {
                                importMessage = "剪贴板为空"
                            } else {
                                exportState.setTextAndPlaceCursorAtEnd(text)
                                settings.importJson(text)
                                    .onSuccess { importMessage = "已从剪贴板导入并应用" }
                                    .onFailure { importMessage = "导入失败：${it.message}" }
                            }
                        },
                    ) { Text("从剪贴板导入") }
                    Button(
                        onClick = {
                            settings.importJson(exportState.text.toString())
                                .onSuccess { importMessage = "已应用下方 JSON" }
                                .onFailure { importMessage = "导入失败：${it.message}" }
                        },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("应用下方 JSON") }
                }
                if (importMessage.isNotEmpty()) {
                    Text(
                        text = importMessage,
                        style = MiuixTheme.textStyles.footnote2,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    )
                }
            }
        }
        item {
            Section("高级") {
                SwitchPreference(
                    title = "隐藏桌面图标",
                    summary = "隐藏后桌面不再显示应用图标，仍可在 LSPosed 的模块列表里启动本模块；" +
                        "也可用 adb shell am start -n io.github.haperwu.bsbforpiliplus/.ui.MainActivity ，" +
                        "或清除本应用数据恢复默认图标",
                    checked = hideIcon,
                    onCheckedChange = { hidden ->
                        hideIcon = hidden
                        settings.hideIcon = hidden
                        io.github.haperwu.bsbforpiliplus.LauncherIcon.apply(context, hidden)
                        android.widget.Toast.makeText(
                            context,
                            if (hidden) "已隐藏桌面图标" else "已显示桌面图标",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    },
                )
                SwitchPreference(
                    title = "详细日志",
                    summary = "开启后把每次 resolve / seek 写进 LSPosed 日志（tag: BSBForPiliPlus）",
                    checked = verbose,
                    onCheckedChange = {
                        verbose = it
                        settings.verbose = it
                    },
                )
                TextField(
                    state = userIdState,
                    label = "投稿 userID（仅用于提交片段）",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = { settings.userId = userIdState.text.toString() }) { Text("保存 userID") }
                }
                TextField(
                    state = bindingsState,
                    label = "手动绑定 cid=bvid（每行一条，优先于自动识别）",
                    useLabelAsPlaceholder = true,
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = { settings.bindingsRaw = bindingsState.text.toString() },
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("保存绑定") }
                }
            }
        }
        item {
            Section("说明") {
                InfoCard {
                    InfoLine("工作原理", "hook 平台 android.media.session.MediaSession，读取 cid/标题/位置，用 MediaController.seekTo 跳过")
                    InfoLine("依赖", "PiliPlus 保持「后台播放」开启（默认开启），否则媒体会话不更新状态")
                    InfoLine("与内置 SponsorBlock", "建议二选一，避免双方重复请求与重复跳过")
                    InfoLine("已验证", "OnePlus PKR110 / Android 16 / LSPosed 2.2.2，PiliPlus 2.2.1")
                    InfoLine("版本", remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?" })
                }
            }
        }
        item { SpacerLine(4) }
    }
}

private fun statsSnapshot(settings: Settings): Triple<Int, String, Int> {
    val savedMs = settings.savedMs
    val minutes = savedMs / 60000
    val seconds = (savedMs % 60000) / 1000
    val human = if (minutes > 0) "${minutes} 分 ${seconds} 秒" else "${seconds} 秒"
    return Triple(settings.skipCount, human, settings.muteCount)
}

private fun clipboard(context: Context): ClipboardManager? =
    context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

/** Probes every configured server with the hash endpoint and reports code + payload size. */
private fun probeServers(servers: List<String>): String {
    val hash = sha256Hex("BV1GJ411x7h7").substring(0, 4)
    val builder = StringBuilder()
    for (server in servers) {
        val line = try {
            val connection = (URL("$server/api/skipSegments/$hash").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "BSBForPiliPlus/2.0 (Android)")
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            "$server → $code (${body.length} 字节)"
        } catch (t: Throwable) {
            "$server → 失败：${t.javaClass.simpleName} ${t.message ?: ""}"
        }
        builder.appendLine(line)
    }
    return builder.toString().trim()
}

private fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    val out = StringBuilder(digest.size * 2)
    for (byte in digest) {
        out.append("%02x".format(byte))
    }
    return out.toString()
}
