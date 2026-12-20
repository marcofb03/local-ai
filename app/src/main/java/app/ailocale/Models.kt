package app.ailocale

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** A downloadable package: a "brain" (GGUF) or a voice model. */
data class Pack(
    val id: String,
    val title: String,
    val subtitle: String,
    val url: String,
    val sizeGb: Double,
    val isBrain: Boolean,
    val canThink: Boolean = false,
    /** for .tar.bz2 archives: keep only the files matching this filter */
    val keep: (String) -> Boolean = { true },
)

object Catalog {
    private const val GH = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
    private const val HF = "https://huggingface.co"

    val brains = listOf(
        Pack("lfm3", "LFM3 1.7B", "Liquid AI · fastest · best for voice",
            "$HF/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-QAD-Q4_0.gguf", 1.05, true, canThink = true),
        Pack("lfm3u", "LFM3 1.7B Uncensored", "AtomicChat · abliterated LFM3 · no refusals",
            "$HF/AtomicChat/LFM3-1.7B-Uncensored-GGUF/resolve/main/LFM3-1.7B-Uncensored-AD-Q4_K_M.gguf", 1.13, true, canThink = true),
        Pack("k2", "K2 Horizon 3.7B", "IFM · smartest · slow when thinking",
            "$HF/IFM/K2-Horizon-3.7B-GGUF/resolve/main/K2-Horizon-4B-Q4_K_M.gguf", 3.16, true, canThink = true),
        Pack("k2u", "K2 Horizon Uncensored", "Heretic (abliterated) K2 · fewer refusals · needs ~3.5 GB free RAM",
            "$HF/mradermacher/K2-Horizon-3.7B-heretic-i1-GGUF/resolve/main/K2-Horizon-3.7B-heretic.i1-IQ4_XS.gguf", 2.9, true, canThink = true),
        Pack("k2lite", "K2 Horizon Lite", "IFM · smaller version (3-bit) · fits when other apps are open",
            "$HF/bartowski/K2-Horizon-3.7B-GGUF/resolve/main/K2-Horizon-3.7B-Q3_K_M.gguf", 2.51, true, canThink = true),
    )

    val voice = listOf(
        Pack("vad", "Voice detector", "Knows when you start and stop talking",
            "$GH/asr-models/silero_vad.onnx", 0.001, false),
        Pack("whisper", "Whisper small", "Listens to you · Italian and English",
            "$GH/asr-models/sherpa-onnx-whisper-small.tar.bz2", 0.64, false,
            keep = { it.endsWith(".int8.onnx") || it.endsWith("tokens.txt") }),
    )

    /** Speaking voices: each is its own small download. */
    val voices = listOf(
        // Only "medium" Piper models: measured ~13x faster than realtime on a Pixel 8a.
        // ("high" models were ~1.7x, too slow to avoid gaps between sentences.)
        piper("piper-jenny", "Jenny (British female)", "en_GB-jenny_dioco-medium", 0.07),
        piper("piper-alba", "Alba (Scottish female)", "en_GB-alba-medium", 0.07),
        piper("piper-alan", "Alan (British male)", "en_GB-alan-medium", 0.07),
        piper("piper-lessac", "Lessac (American female)", "en_US-lessac-medium", 0.07),
        piper("piper-ryan", "Ryan (American male)", "en_US-ryan-medium", 0.07),
        piper("piper-paola", "Paola (Italian female)", "it_IT-paola-medium", 0.07),
        Pack("kokoro-hq", "Kokoro voices", "More natural, slower: pauses between sentences",
            "$GH/tts-models/kokoro-multi-lang-v1_0.tar.bz2", 0.35, false),
    )

    private fun piper(id: String, title: String, name: String, gb: Double) =
        Pack(id, title, "Fast voice · no gaps", "$GH/tts-models/vits-piper-$name.tar.bz2", gb, false)

    val all get() = brains + voice + voices
    fun findPack(id: String) = all.firstOrNull { it.id == id }
}

class ModelStore(ctx: Context) {
    private val cancelled = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    fun cancel(p: Pack) { cancelled.add(p.id) }

    val root: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "models").apply { mkdirs() }

    fun dir(p: Pack) = File(root, p.id)
    private fun doneMarker(p: Pack) = File(dir(p), ".ok")
    fun isReady(p: Pack) = doneMarker(p).exists()

    /** Main file of a brain (the .gguf). */
    fun ggufOf(p: Pack): File? = dir(p).listFiles()?.firstOrNull { it.name.endsWith(".gguf") }

    fun find(p: Pack, pred: (File) -> Boolean): File? =
        dir(p).walkTopDown().firstOrNull { it.isFile && pred(it) }

    fun findDir(p: Pack, name: String): File? =
        dir(p).walkTopDown().firstOrNull { it.isDirectory && it.name == name }

    fun delete(p: Pack) { dir(p).deleteRecursively() }

    /** Downloads (with resume) and extracts if needed. onProgress(0..1, label). */
    fun download(p: Pack, onProgress: (Float, String) -> Unit) {
        val d = dir(p).apply { mkdirs() }
        val name = p.url.substringAfterLast('/')
        val part = File(d, "$name.part")
        cancelled.remove(p.id)
        val total = fetch(p.url, part, { p.id in cancelled }) { done, tot ->
            onProgress(if (tot > 0) done.toFloat() / tot else 0f, "Downloading…")
        }
        val final = File(d, name)
        part.renameTo(final)
        if (name.endsWith(".tar.bz2")) {
            onProgress(0f, "Extracting…")
            extract(final, d, p.keep) { f -> onProgress(f, "Extracting…") }
            final.delete()
        }
        doneMarker(p).writeText(total.toString())
        onProgress(1f, "Ready")
    }

    private fun fetch(url: String, out: File, isCancelled: () -> Boolean, onProgress: (Long, Long) -> Unit): Long {
        var have = if (out.exists()) out.length() else 0L
        var conn = open(url, have)
        if (have > 0 && conn.responseCode == 200) { have = 0; out.delete() } // server without resume support
        if (conn.responseCode == 416) { conn.disconnect(); return have }
        if (conn.responseCode !in 200..299) error("Download failed: HTTP ${conn.responseCode}")
        val total = have + conn.contentLengthLong
        RandomAccessFile(out, "rw").use { raf ->
            raf.seek(have)
            conn.inputStream.use { input ->
                val buf = ByteArray(1 shl 16)
                var done = have
                var last = 0L
                while (true) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                    val n = input.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    done += n
                    val now = System.currentTimeMillis()
                    if (now - last > 300) { onProgress(done, total); last = now }
                }
            }
        }
        conn.disconnect()
        return total
    }

    private fun open(url: String, from: Long): HttpURLConnection {
        var u = url
        repeat(8) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("User-Agent", "AILocale/0.1")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            if (code in 300..399) {
                u = URL(URL(u), c.getHeaderField("Location")).toString()
                c.disconnect()
            } else return c
        }
        error("Too many redirects")
    }

    private fun extract(archive: File, into: File, keep: (String) -> Boolean, onProgress: (Float) -> Unit) {
        val size = archive.length().toFloat()
        val counting = FileInputStream(archive)
        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(counting, 1 shl 16))).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                if (e.isDirectory || !keep(e.name)) continue
                val f = File(into, e.name)
                if (!f.canonicalPath.startsWith(into.canonicalPath)) continue
                f.parentFile?.mkdirs()
                FileOutputStream(f).use { tar.copyTo(it, 1 shl 16) }
                onProgress((counting.channel.position() / size).coerceIn(0f, 1f))
            }
        }
    }
}
