package com.redminav.headunit.nativeapps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import com.redminav.headunit.utils.AppLog

/**
 * [NativeAppLauncher] runs navigation apps (Waze, Google Maps, etc.) directly on the Redmi
 * head unit instead of projecting them from the Poco.
 *
 * This fixes the "Waze should be running on the Redmi, not the Poco" issue. When Waze runs
 * natively on the Redmi:
 *
 * 1. No video encoding/decoding pipeline — Waze renders directly to the Redmi's display,
 *    eliminating all stutter.
 *
 * 2. No Wi-Fi Direct bandwidth used for video — the connection only carries touch events
 *    and status, making it much faster and more stable.
 *
 * 3. GPS comes directly from the Redmi's own chip — no location confusion at all.
 *
 * 4. The Poco is only used as a remote touch controller via Android Auto, or can be
 *    disconnected entirely if the Redmi has its own touchscreen.
 */
class NativeAppLauncher private constructor(private val context: Context) {

    /** Known navigation app package names. */
    val navigationApps = listOf(
        "com.waze",           // Waze
        "com.google.android.apps.maps",  // Google Maps
        "com.sygic.aura",     // Sygic
        "com.here.app.maps",  // HERE WeGo
        "com.navmit.gpsnavigator" // Navmit
    )

    private val installedApps = mutableMapOf<String, ResolvedApp>()

    fun scanInstalledApps(): List<ResolvedApp> {
        installedApps.clear()
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS)
        val apps = pm.queryIntentActivities(intent, 0)

        // Also check known packages directly
        for (pkg in navigationApps) {
            try {
                pm.getPackageInfo(pkg, 0)
                val launchIntent = pm.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    val info = ResolvedApp(
                        packageName = pkg,
                        label = try {
                            pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
                        } catch (e: Exception) { pkg },
                        launchIntent = launchIntent
                    )
                    installedApps[pkg] = info
                }
            } catch (e: Exception) {
                // Not installed
            }
        }

        // Add any apps found via intent query
        for (info in apps) {
            val pkg = info.activityInfo.packageName
            if (!installedApps.containsKey(pkg)) {
                installedApps[pkg] = ResolvedApp(
                    packageName = pkg,
                    label = info.loadLabel(context.packageManager).toString(),
                    launchIntent = Intent().apply {
                        setClassName(pkg, info.activityInfo.name)
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    }
                )
            }
        }

        return installedApps.values.toList()
    }

    /**
     * Launch a navigation app natively on the Redmi.
     * Returns true if the app was found and launched.
     */
    fun launchApp(packageName: String): Boolean {
        val app = installedApps[packageName] ?: scanInstalledApps().firstOrNull { it.packageName == packageName }
        if (app == null) {
            AppLog.w("NativeAppLauncher: app $packageName not installed")
            return false
        }

        AppLog.i("NativeAppLauncher: launching $packageName natively on Redmi")
        val intent = app.launchIntent
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        context.startActivity(intent)
        return true
    }

    /** Launch Waze specifically. */
    fun launchWaze(): Boolean = launchApp("com.waze")

    /** Launch Google Maps specifically. */
    fun launchGoogleMaps(): Boolean = launchApp("com.google.android.apps.maps")

    /** Is Waze installed? */
    fun isWazeInstalled(): Boolean = isInstalled("com.waze")

    /** Is Google Maps installed? */
    fun isGoogleMapsInstalled(): Boolean = isInstalled("com.google.android.apps.maps")

    private fun isInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        private var instance: NativeAppLauncher? = null

        fun get(context: Context): NativeAppLauncher {
            return instance ?: NativeAppLauncher(context.applicationContext).also { instance = it }
        }
    }
}

/**
 * A resolved navigation app available on the Redmi.
 */
data class ResolvedApp(
    val packageName: String,
    val label: String,
    val launchIntent: Intent
)
