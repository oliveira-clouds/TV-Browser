package com.tvbrowser

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Atualização direto do app: consulta a release "latest" publicada pelo CI
 * (rolling release da branch main), compara a versão do APK publicado com a
 * instalada, baixa no cache e abre o instalador do sistema. Sem dependências
 * novas: HttpURLConnection + FileProvider (androidx.core já presente).
 */
internal object Updater {
    private const val REPO = "oliveira-clouds/TV-Browser"

    fun currentVersion(activity: Activity): String = runCatching {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun isNewer(remote: String, cur: String): Boolean {
        val r = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val c = cur.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, c.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = c.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Consulta a release "latest"; devolve (mensagem, url do APK ou null). */
    fun check(activity: Activity, onResult: (String, String?) -> Unit) {
        Thread {
            var msg = "Não foi possível verificar atualizações agora"
            var apkUrl: String? = null
            try {
                val conn = URL("https://api.github.com/repos/$REPO/releases/latest")
                    .openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "TV-Browser")
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                val code = conn.responseCode
                if (code in 200..299) {
                    val j = JSONObject(conn.inputStream.bufferedReader().readText())
                    var name = ""
                    val assets: JSONArray = j.optJSONArray("assets") ?: JSONArray()
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val n = a.optString("name", "")
                        if (n.endsWith(".apk")) {
                            name = n
                            apkUrl = a.optString("browser_download_url")
                            break
                        }
                    }
                    val remote = Regex("TV-Browser-([0-9.]+)\\.apk")
                        .find(name)?.groupValues?.get(1).orEmpty()
                    val cur = currentVersion(activity)
                    when {
                        apkUrl == null -> msg = "Nenhum APK disponível na release"
                        remote.isBlank() -> msg = "Não foi possível identificar a versão remota"
                        isNewer(remote, cur) -> msg = "Nova versão: $remote (instalada: $cur)"
                        else -> {
                            msg = "Você já está na versão mais recente ($cur)"
                            apkUrl = null
                        }
                    }
                } else if (code == 404) {
                    msg = "Nenhuma release publicada ainda"
                }
                conn.disconnect()
            } catch (t: Throwable) {
                msg = "Falha ao verificar: ${t.message ?: "erro de rede"}"
            }
            val m = msg
            val u = apkUrl
            activity.runOnUiThread { onResult(m, u) }
        }.start()
    }

    /** Baixa o APK no cache (progresso a cada 10%) e abre o instalador. */
    fun downloadAndInstall(activity: Activity, url: String, onStatus: (String) -> Unit) {
        Thread {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "TV-Browser")
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = true
                val len = conn.contentLengthLong
                val out = File(activity.cacheDir, "tv-browser-update.apk")
                var done = 0L
                var lastPct = -1
                conn.inputStream.use { inp ->
                    FileOutputStream(out).use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            done += n
                            if (len > 0) {
                                val pct = ((done * 100L) / len).toInt()
                                if (pct / 10 != lastPct / 10) {
                                    lastPct = pct
                                    activity.runOnUiThread { onStatus("Baixando atualização: $pct%") }
                                }
                            }
                        }
                    }
                }
                install(activity, out)
            } catch (t: Throwable) {
                val msg = "Falha no download: ${t.message ?: "erro de rede"}"
                activity.runOnUiThread { onStatus(msg) }
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    private fun install(activity: Activity, apk: File) {
        activity.runOnUiThread {
            try {
                val uri = FileProvider.getUriForFile(
                    activity, "${activity.packageName}.fileprovider", apk
                )
                val i = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                Toast.makeText(activity, "Download concluído — abrindo instalador…", Toast.LENGTH_SHORT).show()
                activity.startActivity(i)
            } catch (t: Throwable) {
                Toast.makeText(activity, "Não foi possível abrir o instalador do sistema", Toast.LENGTH_LONG).show()
            }
        }
    }
}
