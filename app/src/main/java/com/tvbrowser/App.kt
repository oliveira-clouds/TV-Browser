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

    /**
     * Remove cache do WebView e temporários; não toca em cookies nem dados de
     * sites (login permanece). Pode ser desligado em Configurações →
     * "Limpar Cache ao Sair do App" (mesmas chaves do BrowserPrefs, que é
     * privado do pacote de telas — lidas aqui por literal para não acoplar).
     */
    private fun clearCache() {
        runCatching {
            val prefs = getSharedPreferences("tvb_prefs", MODE_PRIVATE)
            if (!prefs.getBoolean("clear_cache_on_exit", true)) return
            // Desempenho (saída e reabertura): eram milhares de arquivos de
            // cache apagados na main thread durante o encerramento — travava
            // o launcher e a reabertura imediata do app. Agora em 2º plano.
            Thread {
                runCatching {
                    cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    val profile = File(applicationInfo.dataDir, "app_webview/Default")
                    val raiz = File(applicationInfo.dataDir, "app_webview")
                    // "Code Cache" (JS já compilado) fica de fora do apagão
                    // automático: é pequeno e é o que faz as páginas — o
                    // YouTube incluso — abrirem rápido na próxima abertura.
                    // A limpeza manual pelo menu continua removendo tudo.
                    listOf(
                        "Cache", "GPUCache", "Media Cache",
                        "DawnCache", "DawnWebGPUCache", "GraphiteDawnCache"
                    ).forEach { nome ->
                        File(profile, nome).deleteRecursively()
                        File(raiz, nome).deleteRecursively()
                    }
                }
            }.start()
        }
    }
}
