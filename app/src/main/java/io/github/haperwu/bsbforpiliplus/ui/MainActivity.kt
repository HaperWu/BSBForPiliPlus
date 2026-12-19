package io.github.haperwu.bsbforpiliplus.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.haperwu.bsbforpiliplus.ui.data.Settings
import io.github.haperwu.bsbforpiliplus.ui.pages.CategoriesPage
import io.github.haperwu.bsbforpiliplus.ui.pages.RulesPage
import io.github.haperwu.bsbforpiliplus.ui.pages.SettingsPage
import io.github.haperwu.bsbforpiliplus.ui.pages.SkipPage
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Blocklist
import top.yukonga.miuix.kmp.icon.extended.Layers
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

private enum class Tab(val title: String, val icon: ImageVector) {
    SKIP("跳过", MiuixIcons.Play),
    CATEGORIES("分类", MiuixIcons.Layers),
    RULES("UP 主规则", MiuixIcons.Blocklist),
    SETTINGS("设置", MiuixIcons.Tune),
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings.get(this)
        settings.makeReadable()
        io.github.haperwu.bsbforpiliplus.LauncherIcon.apply(this, settings.hideIcon)
        // The hook never sees this file (SELinux); it learns the config over a broadcast.
        settings.push()
        setContent {
            // Miuix 的弹出层（下拉候选面板）用 NavigationBackHandler 支持返回键收起，
            // 这要求 composition 里存在 NavigationEventDispatcherOwner；Compose Activity 不会自动提供。
            // 没有上层 Navigation/NavHost，必须显式声明为根 dispatcher（parent = null）。
            val navOwner = rememberNavigationEventDispatcherOwner(parent = null)
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides navOwner) {
                MiuixTheme(controller = ThemeController(ColorSchemeMode.System)) {
                    App(settings)
                }
            }
        }
    }
}

@Composable
private fun App(settings: Settings) {
    var tabIndex by remember { mutableIntStateOf(0) }
    val tab = Tab.entries[tabIndex]

    val activity = LocalContext.current
    LaunchedEffect(Unit) { settings.push() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { SmallTopAppBar(title = "BSBForPiliPlus · ${tab.title}") },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { index, item ->
                    NavigationBarItem(
                        selected = tabIndex == index,
                        onClick = { tabIndex = index },
                        icon = item.icon,
                        label = item.title,
                    )
                }
            }
        },
    ) { innerPadding ->
        when (tab) {
            Tab.SKIP -> SkipPage(settings, innerPadding)
            Tab.CATEGORIES -> CategoriesPage(settings, innerPadding)
            Tab.RULES -> RulesPage(settings, innerPadding)
            Tab.SETTINGS -> SettingsPage(settings, innerPadding)
        }
    }
}
