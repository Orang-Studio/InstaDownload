package com.vakarux.instadownload

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import androidx.annotation.StringRes

enum class DownloadQuality(@StringRes val labelRes: Int, @StringRes val descriptionRes: Int) {
    AUTO(R.string.quality_auto_label, R.string.quality_auto_description),
    DATA_SAVER(R.string.quality_data_saver_label, R.string.quality_data_saver_description),
    BEST(R.string.quality_best_label, R.string.quality_best_description),
    CUSTOM(R.string.quality_custom_label, R.string.quality_custom_description)
}

enum class AppTheme(@StringRes val labelRes: Int) {
    SYSTEM(R.string.theme_system_label),
    LIGHT(R.string.theme_light_label),
    DARK(R.string.theme_dark_label)
}

class AppSettings(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    var downloadTreeUri: String?
        get() = prefs.getString("download_tree_uri", null)
        set(value) = prefs.edit().putString("download_tree_uri", value).apply()

    var downloadFolderName: String
        get() = prefs.getString("download_folder_name", null) ?: DEFAULT_FOLDER_NAME
        set(value) = prefs.edit().putString("download_folder_name", value).apply()

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) = prefs.edit().putBoolean("haptics", value).apply()

    var openLibraryAfterDownload: Boolean
        get() = prefs.getBoolean("open_library_after_download", true)
        set(value) = prefs.edit().putBoolean("open_library_after_download", value).apply()

    var reverseCarouselOrder: Boolean
        get() = prefs.getBoolean("reverse_carousel_order", false)
        set(value) = prefs.edit().putBoolean("reverse_carousel_order", value).apply()

    var theme: AppTheme
        get() = enumValue(prefs.getString("theme", null), AppTheme.SYSTEM)
        set(value) = prefs.edit().putString("theme", value.name).apply()

    var quality: DownloadQuality
        get() = enumValue(prefs.getString("quality", null), DownloadQuality.BEST)
        set(value) = prefs.edit().putString("quality", value.name).apply()

    var customWidth: Int
        get() = prefs.getInt("custom_width", 720)
        set(value) = prefs.edit().putInt("custom_width", value).apply()

    var profileQuery: String?
        get() = prefs.getString("profile_query", null)
        set(value) = prefs.edit().putString("profile_query", value).apply()

    var highlightsQuery: String?
        get() = prefs.getString("highlights_query", null)
        set(value) = prefs.edit().putString("highlights_query", value).apply()

    var profileTreeUri: String?
        get() = prefs.getString("profile_tree_uri", null)
        set(value) = prefs.edit().putString("profile_tree_uri", value).apply()

    var profileFolderName: String?
        get() = prefs.getString("profile_folder_name", null)
        set(value) = prefs.edit().putString("profile_folder_name", value).apply()

    fun needsSetup(): Boolean {
        val info = packageInfo()
        return info.firstInstallTime >= info.lastUpdateTime &&
            prefs.getLong("setup_install_time", 0) != info.firstInstallTime
    }

    fun finishSetup() = prefs.edit().putLong("setup_install_time", packageInfo().firstInstallTime).apply()

    fun forgetInaccessibleFolders() {
        if (appContext.contentResolver.persistedUriPermissions.isNotEmpty()) return
        prefs.edit()
            .remove("download_tree_uri")
            .remove("download_folder_name")
            .remove("profile_tree_uri")
            .remove("profile_folder_name")
            .apply()
    }

    private fun packageInfo() = appContext.packageManager.getPackageInfo(appContext.packageName, 0)

    fun targetWidth(): Int = when (effectiveQuality()) {
        DownloadQuality.DATA_SAVER -> 0
        DownloadQuality.CUSTOM -> customWidth
        else -> Int.MAX_VALUE
    }

    fun effectiveQuality(): DownloadQuality {
        if (quality != DownloadQuality.AUTO) return quality
        val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val dataSaverOn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            connectivity.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        return if (dataSaverOn) DownloadQuality.DATA_SAVER else DownloadQuality.BEST
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String?, fallback: T): T =
        runCatching { enumValueOf<T>(value ?: "") }.getOrDefault(fallback)

    companion object {
        const val DEFAULT_FOLDER_NAME = "Downloads/InstaDownload (default)"
    }
}
