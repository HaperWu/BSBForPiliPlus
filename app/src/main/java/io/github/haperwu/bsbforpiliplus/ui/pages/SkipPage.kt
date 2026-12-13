package io.github.haperwu.bsbforpiliplus.ui.pages

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.haperwu.bsbforpiliplus.ui.InfoCard
import io.github.haperwu.bsbforpiliplus.ui.InfoLine
import io.github.haperwu.bsbforpiliplus.ui.MiuixPage
import io.github.haperwu.bsbforpiliplus.ui.Section
import io.github.haperwu.bsbforpiliplus.ui.SpacerLine
import io.github.haperwu.bsbforpiliplus.ui.data.Categories
import io.github.haperwu.bsbforpiliplus.ui.data.CurrentVideo
import io.github.haperwu.bsbforpiliplus.ui.data.NoticeStyle
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import io.github.haperwu.bsbforpiliplus.ui.data.SkipMode
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference

private val NOTICE_DURATIONS = listOf(2000, 3000, 5000, 8000)
private val NOTICE_DURATION_LABELS = listOf("2 秒", "3 秒", "5 秒", "8 秒")
private val ADVANCE_OPTIONS = listOf(0, 3000, 5000, 10000)
private val ADVANCE_LABELS = listOf("不提前", "提前 3 秒", "提前 5 秒", "提前 10 秒")
private val MIN_DURATIONS = listOf(0, 3000, 5000, 10000, 20000)
private val MIN_DURATION_LABELS = listOf("不限制", "3 秒", "5 秒", "10 秒", "20 秒")

@Composable
fun SkipPage(settings: Settings, innerPadding: PaddingValues) {
    var enable by remember { mutableStateOf(settings.enable) }
    var mode by remember { mutableStateOf(settings.mode) }
    var minDuration by remember { mutableIntStateOf(settings.minDurationMs) }
    var noticeEnabled by remember { mutableStateOf(settings.noticeEnabled) }
    var noticeDuration by remember { mutableIntStateOf(settings.noticeDurationMs) }
    var advance by remember { mutableIntStateOf(settings.advanceNoticeMs) }
    var noticeStyle by remember { mutableStateOf(settings.noticeStyle) }
    var soundEnabled by remember { mutableStateOf(settings.soundEnabled) }
    var muteSegments by remember { mutableStateOf(settings.muteSegments) }
    var fullVideo by remember { mutableStateOf(settings.fullVideo) }
    var manualFull by remember { mutableStateOf(settings.manualSkipOnFull) }
    var trackView by remember { mutableStateOf(settings.trackView) }

    var current by remember { mutableStateOf(settings.currentVideo()) }
    LaunchedEffect(Unit) {
        while (true) {
            current = settings.currentVideo()
            delay(1500)
        }
    }

    MiuixPage(innerPadding) {
        item {
            Section("总开关") {
                SwitchPreference(
                    title = "启用模块",
                    summary = "关闭后 hook 仍在，但不再读取片段、不再跳过",
                    checked = enable,
                    onCheckedChange = {
                        enable = it
                        settings.enable = it
                    },
                )
            }
        }
        item {
            Section("跳过方式") {
                OverlayDropdownPreference(
                    title = "默认行为",
                    summary = "分类里“自动跳过”的片段按此执行；手动确认会弹通知让你点跳过",
                    items = SkipMode.entries.map { it.label },
                    selectedIndex = mode.ordinal,
                    onSelectedIndexChange = {
                        mode = SkipMode.entries[it]
                        settings.mode = mode
                    },
                )
                OverlayDropdownPreference(
                    title = "最短片段时长",
                    summary = "短于该时长的片段不跳过，避免频繁微跳",
                    items = MIN_DURATION_LABELS,
                    selectedIndex = MIN_DURATIONS.indexOf(minDuration).coerceAtLeast(0),
                    onSelectedIndexChange = {
                        minDuration = MIN_DURATIONS[it]
                        settings.minDurationMs = minDuration
                    },
                )
                SwitchPreference(
                    title = "记录观看次数",
                    summary = "统计里计一次观看，对应插件的 trackViewCount",
                    checked = trackView,
                    onCheckedChange = {
                        trackView = it
                        settings.trackView = it
                    },
                )
            }
        }
        item {
            Section("提示") {
                SwitchPreference(
                    title = "显示跳过提示",
                    summary = "通过补全 PiliPlus 进程内的悬浮提示展示",
                    checked = noticeEnabled,
                    onCheckedChange = {
                        noticeEnabled = it
                        settings.noticeEnabled = it
                    },
                )
                OverlayDropdownPreference(
                    title = "提示停留时长",
                    items = NOTICE_DURATION_LABELS,
                    selectedIndex = NOTICE_DURATIONS.indexOf(noticeDuration).coerceAtLeast(0),
                    onSelectedIndexChange = {
                        noticeDuration = NOTICE_DURATIONS[it]
                        settings.noticeDurationMs = noticeDuration
                    },
                )
                OverlayDropdownPreference(
                    title = "提前提示",
                    summary = "片段开始前先提醒，对应插件的 advanceSkipNotice",
                    items = ADVANCE_LABELS,
                    selectedIndex = ADVANCE_OPTIONS.indexOf(advance).coerceAtLeast(0),
                    onSelectedIndexChange = {
                        advance = ADVANCE_OPTIONS[it]
                        settings.advanceNoticeMs = advance
                    },
                )
                OverlayDropdownPreference(
                    title = "提示样式",
                    summary = "完整显示分类与时长，或只显示秒数（对应 noticeVisibilityMode 的两种典型取值）",
                    items = NoticeStyle.entries.map { it.label },
                    selectedIndex = noticeStyle.ordinal,
                    onSelectedIndexChange = {
                        noticeStyle = NoticeStyle.entries[it]
                        settings.noticeStyle = noticeStyle
                    },
                )
                SwitchPreference(
                    title = "跳过时播放提示音",
                    summary = "对应插件 audioNotificationOnSkip",
                    checked = soundEnabled,
                    onCheckedChange = {
                        soundEnabled = it
                        settings.soundEnabled = it
                    },
                )
            }
        }
        item {
            Section("片段类型") {
                SwitchPreference(
                    title = "静音片段按跳过处理",
                    summary = "服务端的 mute 片段：Java 层拿不到播放器音量，因此按跳过处理",
                    checked = muteSegments,
                    onCheckedChange = {
                        muteSegments = it
                        settings.muteSegments = it
                    },
                )
                SwitchPreference(
                    title = "识别整片标记",
                    summary = "对应 fullVideoSegments：作者把整段视频标成赞助时给出提示",
                    checked = fullVideo,
                    onCheckedChange = {
                        fullVideo = it
                        settings.fullVideo = it
                    },
                )
                SwitchPreference(
                    title = "整片标记可手动跳过",
                    summary = "对应 manualSkipOnFullVideo：点通知直接跳到片尾",
                    checked = manualFull,
                    onCheckedChange = {
                        manualFull = it
                        settings.manualSkipOnFull = it
                    },
                )
            }
        }
        item {
            Section("当前播放") {
                CurrentCard(current)
            }
        }
        item { SpacerLine(4) }
    }
}

@Composable
private fun CurrentCard(current: CurrentVideo) {
    val context = LocalContext.current
    InfoCard {
        if (current.cid == 0L) {
            InfoLine("状态", "尚未收到 PiliPlus 的播放会话")
            InfoLine(
                "排查",
                "确认 LSPosed 里已启用本模块并勾选 PiliPlus；PiliPlus 设置保持「后台播放」开启；然后播放一个视频",
            )
        } else {
            InfoLine("标题", current.title.ifEmpty { "(未知)" }, emphasize = true)
            InfoLine("UP 主", current.artist.ifEmpty { "(未知)" })
            InfoLine(
                "cid / bvid",
                "${current.cid} / ${current.bvid.ifEmpty { "未解析" }}",
            )
            InfoLine("片段", if (current.segments.isEmpty()) "无" else "点一下跳到片段起点", emphasize = false)
            current.segments.forEach { segment ->
                TextButton(
                    text = "${Categories.label(segment.category)} ${segment.startMs / 1000}s - ${segment.endMs / 1000}s",
                    onClick = {
                        val intent = Intent(Settings.ACTION_SKIP_TO)
                            .setPackage(context.packageName)
                            .putExtra("positionMs", (segment.startMs - 400L).coerceAtLeast(0L))
                        runCatching { context.sendBroadcast(intent) }
                    },
                    colors = ButtonDefaults.textButtonColors(),
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 2.dp),
                )
            }
            val dur = current.durationMs
            if (dur > 0) {
                InfoLine("进度", "${current.positionMs / 1000}s / ${dur / 1000}s")
            }
        }
    }
}
