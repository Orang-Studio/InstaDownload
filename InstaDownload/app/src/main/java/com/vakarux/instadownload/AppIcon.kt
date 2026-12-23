package com.vakarux.instadownload

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

enum class AppIcon(
    private val alias: String,
    @StringRes val labelRes: Int,
    @DrawableRes val backgroundRes: Int,
    @DrawableRes val foregroundRes: Int,
) {
    DEFAULT("MainActivity", R.string.icon_default_label, R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground),
    OLED("IconOled", R.string.icon_oled_label, R.drawable.ic_launcher_background_oled, R.drawable.ic_launcher_foreground),
    ORANGE("IconOrange", R.string.icon_orange_label, R.drawable.ic_launcher_background_orange, R.drawable.ic_launcher_foreground);

    private fun component(context: Context) = ComponentName(context.packageName, "com.vakarux.instadownload.$alias")

    private fun setEnabled(context: Context, enabled: Boolean) = context.packageManager.setComponentEnabledSetting(
        component(context),
        if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP
    )

    fun apply(context: Context) {
        setEnabled(context, true)
        entries.filter { it != this }.forEach { it.setEnabled(context, false) }
    }

    companion object {
        fun current(context: Context): AppIcon = entries.firstOrNull {
            context.packageManager.getComponentEnabledSetting(it.component(context)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: DEFAULT
    }
}