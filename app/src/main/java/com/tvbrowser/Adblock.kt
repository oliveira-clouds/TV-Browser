package com.tvbrowser

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Ponte JNI para o núcleo Rust (librustcore.so). As listas vivem em filesDir:
 * a CI já embute cópias nos assets, e aqui são atualizadas a cada 24 h.
 */
object Adblock {
    private const val DAY = 24 * 60 * 60 * 1000L

    private val sources = linkedMapOf(
        "easylist.txt" to "https://easylist.to/easylist/easylist.txt",
        "easyprivacy.txt" to "https://easylist.to/easylist/easyprivacy.txt",
        "easylistbrasil.txt" to "https://raw.githubusercontent.com/easylistbrasil/easylistbrasil/filtro/easylistbrasil.txt",
        "ublock.txt" to "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
        "adguard-pt.txt" to "https://filters.adtidy.org/extension/ublock/filters/9.txt"
    )

    init { System.loadLibrary("rustcore") }

    private external fun jniInit(snapshot: String, filters: Array<String>, resources: String): Boolean
    private external fun jniCheck(url: String, source: String, type: String): Boolean
    private external fun jniCosmetic(url: String): String?
    private external fun jniGeneric(url: String, classes: String, ids: String): String?
    private external fun jniStats(): String?

    /** Atualização diária fora do momento crítico (estudo P3): a fila roda
     *  num executor próprio, agendada 20 s depois da abertura — quando a
     *  primeira navegação já não disputa banda com o download das listas.
     *  Usa applicationContext para não segurar a Activity no agendamento. */
    private val refreshPool = Executors.newSingleThreadScheduledExecutor()

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        Thread { runCatching { initLists(app) } }.start()
        runCatching {
            refreshPool.schedule({ runCatching { refresh(app) } }, 20, TimeUnit.SECONDS)
        }
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "lists")

    private fun initLists(ctx: Context) {
        val d = dir(ctx); d.mkdirs()
        val res = File(ctx.filesDir, "scriptlets.js")
        runCatching {
            // Copia sempre: atualizacoes do APK trazem scriptlets novos
            ctx.assets.open("scriptlets.js").use { i -> res.outputStream().use { i.copyTo(it) } }
        }
        val files = sources.keys.map { n ->
            val f = File(d, n)
            if (!f.exists() || f.length() == 0L) runCatching {
                ctx.assets.open("lists/$n").use { i -> f.outputStream().use { i.copyTo(it) } }
            }
            f
        }
        runCatching { jniInit(File(ctx.filesDir, "engine.bin").path, files.map { it.path }.toTypedArray(), res.path) }
    }

    /** Re-baixa as listas uma vez por dia; se algo mudou, reconstrói o motor.
     *  Com ETag (estudo P3): manda If-None-Match com a tag guardada e, em dia
     *  sem mudança, o servidor responde 304 — alguns bytes em vez dos ~6–8 MB
     *  integrais. A comparação passa a ser por ETag (conteúdo), e não só por
     *  tamanho, que deixava passar mudança com mesmo tamanho em bytes. */
    private fun refresh(ctx: Context) {
        val stamp = File(ctx.filesDir, "lists.stamp")
        if (stamp.exists() && System.currentTimeMillis() - stamp.lastModified() < DAY) return
        var changed = false
        sources.forEach { (n, u) -> runCatching {
            val d = dir(ctx)
            val f = File(d, n); val tmp = File(d, "$n.new"); val et = File(d, "$n.etag")
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("User-Agent", "TVBrowser/1.0")
            val oldEtag = runCatching { if (et.exists()) et.readText().trim() else "" }.getOrDefault("")
            if (f.exists() && oldEtag.isNotEmpty()) {
                runCatching { c.setRequestProperty("If-None-Match", oldEtag) }
            }
            val code = runCatching { c.responseCode }.getOrDefault(0)
            if (code != 200) { runCatching { c.disconnect() }; return@runCatching } // 304/erro: fica como está
            c.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            val newEtag = runCatching { c.getHeaderField("ETag")?.trim().orEmpty() }.getOrDefault("")
            runCatching { c.disconnect() }
            val same = f.exists() && (
                if (oldEtag.isNotEmpty() && newEtag.isNotEmpty()) newEtag == oldEtag
                else tmp.length() == f.length()
            )
            if (tmp.length() > 1024 && !same) {
                tmp.renameTo(f); changed = true
                if (newEtag.isNotEmpty()) runCatching { et.writeText(newEtag) }
            } else tmp.delete()
        } }
        if (changed) { File(ctx.filesDir, "engine.bin").delete(); initLists(ctx) }
        runCatching { stamp.writeText("ok") }
    }

    /** Corpo JS do bloco ===yt-player-ads.js do asset, para injecao no document start. */
    fun ytDocStartJs(ctx: Context): String {
        val t = runCatching {
            ctx.assets.open("scriptlets.js").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        val i = t.indexOf("===yt-player-ads.js")
        if (i < 0) return ""
        val start = t.indexOf('\n', i) + 1
        if (start <= 0) return ""
        val j = t.indexOf("\n===", start)
        val end = if (j < 0) t.length else j + 1
        return t.substring(start, end).trim()
    }

    fun check(url: String, source: String, type: String) =
        try { jniCheck(url, source, type) } catch (t: Throwable) { false }

    fun cosmetic(url: String): String =
        try { jniCosmetic(url) ?: "{}" } catch (t: Throwable) { "{}" }

    fun generic(url: String, classes: String, ids: String): String =
        try { jniGeneric(url, classes, ids) ?: "[]" } catch (t: Throwable) { "[]" }

    /** Estado do motor em JSON: {"ok":bool,"rules":n}. */
    fun stats(): String = try { jniStats() ?: "{}" } catch (t: Throwable) { "{}" }

    /** Tipo do recurso inferido da URL (ajuda nas regras $script/$image/etc.). */
    fun typeOf(u: String): String {
        val p = u.substringBefore('?').substringBefore('#').lowercase()
        return when {
            p.endsWith(".js") || p.endsWith(".mjs") -> "script"
            p.endsWith(".css") -> "stylesheet"
            p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".gif") ||
                p.endsWith(".webp") || p.endsWith(".svg") || p.endsWith(".ico") -> "image"
            p.endsWith(".woff") || p.endsWith(".woff2") || p.endsWith(".ttf") || p.endsWith(".otf") -> "font"
            p.endsWith(".mp4") || p.endsWith(".m3u8") || p.endsWith(".webm") ||
                p.endsWith(".mpd") || p.endsWith(".mkv") -> "media"
            p.endsWith(".html") || p.endsWith(".htm") || p.endsWith(".php") || p.endsWith(".xhtml") -> "document"
            else -> "other"
        }
    }
}
