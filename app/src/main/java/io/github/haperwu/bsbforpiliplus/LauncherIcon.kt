package io.github.haperwu.bsbforpiliplus

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Shows or hides the desktop icon by toggling the LauncherAlias activity-alias.
 * MainActivity itself stays enabled, so explicit launches keep working while the icon is hidden.
 */
object LauncherIcon {
    private const val ALIAS = "io.github.haperwu.bsbforpiliplus.LauncherAlias"

    fun apply(context: Context, hidden: Boolean) {
        val pm = context.packageManager
        val component = ComponentName(context.packageName, ALIAS)
        val wanted = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        runCatching {
            if (pm.getComponentEnabledSetting(component) != wanted) {
                pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
            }
        }
    }
}
