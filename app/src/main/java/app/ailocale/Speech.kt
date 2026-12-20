package app.ailocale

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

enum class Lang(val code: String, val label: String) { IT("it", "🇮🇹 Italian"), EN("en", "🇬🇧 English") }

/**
 * A speaking voice. Piper voices are fast (no gaps between sentences);
 * Kokoro voices sound more natural but are slower on a phone CPU.
 */
data class Voice(val id: String, val label: String, val lang: Lang, val packId: String, val sid: Int = 0) {
    val isKokoro get() = packId == "kokoro-hq"
    val british get() = isKokoro && sid in 20..27
}
val VOICES = listOf(
    Voice("jenny", "Jenny · British female", Lang.EN, "piper-jenny"),
    Voice("alba", "Alba · Scottish female", Lang.EN, "piper-alba"),
    Voice("alan", "Alan · British male", Lang.EN, "piper-alan"),
    Voice("lessac", "Lessac · American female", Lang.EN, "piper-lessac"),
    Voice("ryan", "Ryan · American male", Lang.EN, "piper-ryan"),
    Voice("k-emma", "Emma · British female (Kokoro, slower)", Lang.EN, "kokoro-hq", 21),
    Voice("k-george", "George · British male (Kokoro, slower)", Lang.EN, "kokoro-hq", 26),
    Voice("k-heart", "Heart · American female (Kokoro, slower)", Lang.EN, "kokoro-hq", 3),
    Voice("paola", "Paola · Italian female", Lang.IT, "piper-paola"),
    Voice("k-sara", "Sara · Italian female (Kokoro, slower)", Lang.IT, "kokoro-hq", 35),
    Voice("k-nicola", "Nicola · Italian male (Kokoro, slower)", Lang.IT, "kokoro-hq", 36),
)
fun voiceById(id: String) = VOICES.firstOrNull { it.id == id }

/** Ears: microphone → voice detector → Whisper → text. */
class Ears(private val store: ModelStore) {
    private var vad: Vad? = null
    private var asr: OfflineRecognizer? = null
    private var asrLang: Lang? = null
    @Volatile private var running = false
    @Volatile var paused = false
    private var rec: AudioRecord? = null

    private var vadSilence = 0f

    /** silenceSec = how long you must stay silent before it decides you finished talking. */
    fun prepare(lang: Lang, silenceSec: Float = 1.5f) {
        if (vad != null && vadSilence != silenceSec) { vad?.release(); vad = null }
        val vadPack = Catalog.voice.first { it.id == "vad" }
        val wPack = Catalog.voice.first { it.id == "whisper" }
        if (vad == null) {
            val model = store.find(vadPack) { it.name.endsWith(".onnx") }!!.absolutePath
            vad = Vad(null, VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = model, threshold = 0.5f, minSilenceDuration = silenceSec,
                    minSpeechDuration = 0.25f, windowSize = 512, maxSpeechDuration = 60f),
                sampleRate = 16000, numThreads = 1))
            vadSilence = silenceSec
        }
        if (asr == null || asrLang != lang) {
            asr?.release()
            val enc = store.find(wPack) { it.name.endsWith("encoder.int8.onnx") }!!.absolutePath
            val dec = store.find(wPack) { it.name.endsWith("decoder.int8.onnx") }!!.absolutePath
            val tok = store.find(wPack) { it.name.endsWith("tokens.txt") }!!.absolutePath
            asr = OfflineRecognizer(null, OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(encoder = enc, decoder = dec, language = lang.code, task = "transcribe"),
                    tokens = tok, numThreads = 4, modelType = "whisper")))
            asrLang = lang
        }
    }

    fun transcribe(samples: FloatArray): String {
        val r = asr ?: return ""
        val s = r.createStream()
        s.acceptWaveform(samples, 16000)
        r.decode(s)
        val text = r.getResult(s).text.trim()
        s.release()
        return text
    }

    /** Listens continuously; when you finish a sentence it calls onSpeech(audio). */
    @SuppressLint("MissingPermission")
    fun start(onLevel: (Float) -> Unit, onSpeech: (FloatArray) -> Unit) {
        if (running) return
        running = true
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16000))
        rec = r
        r.startRecording()
        thread(name = "ears") {
            val buf = ShortArray(512)
            val v = vad!!
            while (running) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (paused) { v.reset(); continue }
                val f = FloatArray(n) { buf[it] / 32768f }
                var peak = 0f; for (x in f) peak = maxOf(peak, kotlin.math.abs(x)); onLevel(peak)
                v.acceptWaveform(f)
                while (!v.empty()) {
                    val seg = v.front().samples
                    v.pop()
                    if (seg.size > 16000 * 0.4) onSpeech(seg)
                }
            }
            r.stop(); r.release()
        }
    }

    fun stop() { running = false; rec = null; vad?.reset() }
}

/**
 * Mouth: text → Kokoro → speaker (media stream: controlled by the volume keys).
 * Two threads: one synthesizes the next sentence while the other plays the current one,
 * so there is no pause between sentences.
 */
class Mouth(private val store: ModelStore) {
    private var tts: OfflineTts? = null
    private var ttsKey = ""
    private var track: AudioTrack? = null
    private var trackRate = 0
    private val texts = LinkedBlockingQueue<Pair<Int, String>>()
    private val audios = LinkedBlockingQueue<Triple<Int, FloatArray, Int>>()
    private val pending = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var generation = 0
    @Volatile private var alive = false
    var voice: Voice = VOICES[0]
    var speed = 1.0f
    var onIdle: () -> Unit = {}
    var onError: (String) -> Unit = {}

    @Synchronized
    fun prepare(lang: Lang) {
        val key = "${voice.packId}-${voice.british}-$lang"
        if (tts != null && ttsKey == key) return
        shutUp()
        val p = Catalog.findPack(voice.packId) ?: error("Unknown voice")
        if (!store.isReady(p)) error("Download the voice \"${voice.label}\" first (Settings ⚙️).")
        val tokens = store.find(p) { it.name == "tokens.txt" }!!.absolutePath
        val espeak = store.findDir(p, "espeak-ng-data")!!.absolutePath
        val cfg = if (voice.isKokoro) {
            val model = store.find(p) { it.name.endsWith(".onnx") }!!.absolutePath
            val voices = store.find(p) { it.name == "voices.bin" }!!.absolutePath
            val dict = store.findDir(p, "dict")?.absolutePath ?: ""
            // English: Kokoro's own pronunciation dictionary (British or American, to match the voice).
            // Italian: phonemized by espeak-ng.
            val gb = store.find(p) { it.name == "lexicon-gb-en.txt" }
            val us = store.find(p) { it.name == "lexicon-us-en.txt" }
            val lexicon = if (lang == Lang.EN) ((if (voice.british) gb else us) ?: gb ?: us)?.absolutePath ?: "" else ""
            OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(
                model = model, voices = voices, tokens = tokens, dataDir = espeak,
                lexicon = lexicon, lang = if (lang == Lang.IT) "it" else "", dictDir = dict), numThreads = 4)
        } else {
            val model = store.find(p) { it.name.endsWith(".onnx") }!!.absolutePath
            OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(
                model = model, lexicon = "", tokens = tokens, dataDir = espeak), numThreads = 4)   // 4 = fastest in the benchmark
        }
        val old = tts
        tts = OfflineTts(null, OfflineTtsConfig(model = cfg, silenceScale = 0.05f))  // short pause at full stops
        old?.release()
        ttsKey = key
        if (!alive) start()
    }

    /** Times the current voice with different thread counts (brain idle). Returns a readable report. */
    fun benchmark(lang: Lang): String {
        val p = Catalog.findPack(voice.packId) ?: return "no voice"
        val text = if (lang == Lang.IT) "Questa è una frase di prova per misurare quanto è veloce la voce sul telefono."
                   else "This is a test sentence to measure how fast the voice runs on this phone."
        val sb = StringBuilder("Voice: ${voice.label}\n")
        for (threads in listOf(1, 2, 4, 6)) {
            val tokens = store.find(p) { it.name == "tokens.txt" }!!.absolutePath
            val espeak = store.findDir(p, "espeak-ng-data")!!.absolutePath
            val model = store.find(p) { it.name.endsWith(".onnx") }!!.absolutePath
            val cfg = if (voice.isKokoro) OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(
                    model = model, voices = store.find(p) { it.name == "voices.bin" }!!.absolutePath, tokens = tokens,
                    dataDir = espeak, lexicon = store.find(p) { it.name == "lexicon-us-en.txt" }?.absolutePath ?: "",
                    lang = if (lang == Lang.IT) "it" else ""), numThreads = threads)
                else OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(model = model, lexicon = "", tokens = tokens, dataDir = espeak), numThreads = threads)
            val t = OfflineTts(null, OfflineTtsConfig(model = cfg))
            t.generate(text, voice.sid, 1f)               // warm-up
            val t0 = System.currentTimeMillis()
            val a = t.generate(text, voice.sid, 1f)
            val ms = System.currentTimeMillis() - t0
            val audioMs = a.samples.size * 1000L / a.sampleRate
            sb.append("$threads threads: ${ms} ms to make ${audioMs} ms of audio (x${"%.1f".format(audioMs.toFloat() / ms)} realtime)\n")
            android.util.Log.i("LocalAI", "bench threads=$threads synthMs=$ms audioMs=$audioMs")
            t.release()
        }
        return sb.toString()
    }

    private fun trackFor(sr: Int): AudioTrack {
        track?.let { if (trackRate == sr) return it; it.release() }
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play(); track = t; trackRate = sr
        return t
    }

    private fun start() {
        alive = true
        thread(name = "mouth-synth", isDaemon = true) {
            while (alive) {
                val (gen, text) = texts.take()
                if (gen != generation) { done(); continue }
                try {
                    val t0 = System.currentTimeMillis()
                    val audio = tts?.generate(text, voice.sid, speed)
                    if (audio == null || audio.samples.isEmpty()) { onError("The voice could not read: \"${text.take(60)}\""); done() }
                    else {
                        android.util.Log.i("LocalAI", "tts chars=${text.length} synthMs=${System.currentTimeMillis() - t0} audioMs=${audio.samples.size * 1000L / audio.sampleRate}")
                        audios.put(Triple(gen, trimSilence(audio.samples, audio.sampleRate), audio.sampleRate))
                    }
                } catch (e: Exception) { onError("Voice error: ${e.message}"); done() }
            }
        }
        thread(name = "mouth-play", isDaemon = true) {
            while (alive) {
                val (gen, samples, sr) = audios.take()
                if (gen == generation) {
                    val t = trackFor(sr)
                    // write in small pieces so Stop reacts immediately
                    var i = 0
                    while (i < samples.size && gen == generation) {
                        val n = minOf(2048, samples.size - i)
                        t.write(samples, i, n, AudioTrack.WRITE_BLOCKING); i += n
                    }
                }
                done()
            }
        }
    }

    private fun done() { if (pending.decrementAndGet() <= 0) { pending.set(0); onIdle() } }

    fun say(chunk: String) {
        val clean = cleanForSpeech(chunk)
        if (clean.isBlank()) return
        pending.incrementAndGet()
        texts.put(generation to clean)
    }

    fun isSpeaking() = pending.get() > 0

    fun shutUp() {
        generation++
        texts.clear(); audios.clear(); pending.set(0)
        track?.let { runCatching { it.pause(); it.flush(); it.play() } }
    }

    fun release() { alive = false; shutUp(); track?.release(); tts?.release() }

    companion object {
        /** Removes the silence Kokoro adds before and after each sentence (keeps a short natural gap). */
        fun trimSilence(x: FloatArray, sr: Int): FloatArray {
            val th = 0.01f
            var a = 0; while (a < x.size && kotlin.math.abs(x[a]) < th) a++
            var b = x.size - 1; while (b > a && kotlin.math.abs(x[b]) < th) b--
            if (a >= b) return x
            val pad = sr / 25   // 40 ms
            return x.copyOfRange(maxOf(0, a - pad / 2), minOf(x.size, b + pad))
        }

        fun cleanForSpeech(s: String) = s
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[*_#`>|]+"), "")
            .replace(Regex("[\\p{So}\\p{Cn}]"), "")
            .replace(Regex("\\s+"), " ").trim()
    }
}
