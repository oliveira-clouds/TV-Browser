package com.tvbrowser

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.io.File

/** Limpa o cache quando o navegador é encerrado; cookies e logins permanecem. */
class App : Application() {

    private var liveActivities = 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                liveActivities++
            }

            override fun onActivityStopped(activity: Activity) {
                liveActivities--
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (activity is MainActivity && liveActivities <= 0 &&
                    !activity.isChangingConfigurations
                ) {
                    clearCache()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }

    /** Remove cache do WebView e temporários; não toca em cookies nem dados de sites. */
    private fun clearCache() {
        runCatching {
            cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            val profile = File(applicationInfo.dataDir, "app_webview/Default")
            val raiz = File(applicationInfo.dataDir, "app_webview")
            listOf(
                "Cache", "Code Cache", "GPUCache", "Media Cache",
                "DawnCache", "DawnWebGPUCache", "GraphiteDawnCache"
            ).forEach { nome ->
                File(profile, nome).deleteRecursively()
                File(raiz, nome).deleteRecursively()
            }
        }
    }
}
