package app.ailocale

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Msg(val role: String, val text: String, val thinking: String = "", val note: String = "")

enum class Phase(val label: String) {
    Idle(""), Loading("Loading the model…"), Listening("Listening…"),
    Transcribing("Understanding what you said…"), Thinking("Thinking…"), Speaking("Speaking…")
}

const val DIRECT_ANSWER = "Reply directly to the user, as in a spoken conversation. Never describe, plan or narrate your reasoning."

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("ailocale", Context.MODE_PRIVATE)
    val store = ModelStore(app)
    val files = FileTools(app)
    private val engine = Brain(app)
    private val ears = Ears(store)
    private val mouth = Mouth(store)

    val messages = mutableStateListOf<Msg>()
    private var history = JSONArray()
    private val chats = ChatStore(app)
    private var chatId = chats.newId()
    val chatList = mutableStateListOf<ChatSummary>().apply { addAll(chats.list()) }

    var phase by mutableStateOf(Phase.Idle)
    var error by mutableStateOf<String?>(null)
    var memoryWarning by mutableStateOf<String?>(null)
    @Volatile private var loadAnyway = false
    private class MemoryCheck : Exception()
    private var pendingText: String? = null

    /** User chose "Load anyway" in the memory warning: retry the last message. */
    fun confirmLoadAnyway() {
        memoryWarning = null; loadAnyway = true
        val t = pendingText ?: return
        if (messages.lastOrNull()?.role == "assistant" && messages.last().text.isBlank()) messages.removeAt(messages.lastIndex)
        if (messages.lastOrNull()?.role == "user" && messages.last().text == t) messages.removeAt(messages.lastIndex)
        sendText(t)
    }
    var micLevel by mutableFloatStateOf(0f)
    var conversation by mutableStateOf(false)      // hands-free mode

    var brainId by mutableStateOf(prefs.getString("brain", "lfm3")!!)
    var lang by mutableStateOf(Lang.valueOf(prefs.getString("lang", "EN")!!))
    var speakReplies by mutableStateOf(prefs.getBoolean("speak", true))
    var think by mutableStateOf(prefs.getBoolean("think", false))
    var useFiles by mutableStateOf(prefs.getBoolean("files2", false))   // off by default: small models misuse it
    var useWeb by mutableStateOf(prefs.getBoolean("web", true))
    var googleKey by mutableStateOf(prefs.getString("gkey", "")!!)
    var googleCx by mutableStateOf(prefs.getString("gcx", "")!!)
    val web = WebTools()
    var instructions by mutableStateOf(prefs.getString("instructions", "")!!)
    var directAnswers by mutableStateOf(prefs.getBoolean("direct", true))
    var voiceId by mutableStateOf(prefs.getString("voiceId", "jenny")!!)
    @Volatile private var answering = false   // the model is still writing the answer
    var speed by mutableFloatStateOf(prefs.getFloat("speed", 1.0f))
    var silenceSec by mutableFloatStateOf(prefs.getFloat("silence", 1.5f))
    var contextSize by mutableStateOf(prefs.getInt("ctx", 8192))

    // downloads
    val progress = mutableStateMapOf<String, Pair<Float, String>>()
    var readyTick by mutableStateOf(0)

    val brain get() = Catalog.brains.firstOrNull { it.id == brainId } ?: Catalog.brains[0]
    fun ready(p: Pack): Boolean { readyTick; return store.isReady(p) }
    val voice get() = voiceById(voiceId) ?: VOICES.first { it.lang == lang }
    val voiceReady get() = Catalog.voice.all { ready(it) } && Catalog.findPack(voice.packId)?.let { ready(it) } == true

    init {
        // Reopen the mic only when the answer is complete AND fully spoken —
        // not in the short gap between two sentences while the model is still writing.
        mouth.onIdle = {
            if (!answering) {
                if (phase == Phase.Speaking) phase = if (conversation) Phase.Listening else Phase.Idle
                ears.paused = false
            }
        }
        mouth.onError = { if (error == null) error = it }
        VoiceService.onStopRequested = { endConversation() }   // "Stop" in the notification
    }

    private fun save() = prefs.edit()
        .putString("brain", brainId).putString("lang", lang.name).putBoolean("speak", speakReplies)
        .putBoolean("think", think).putBoolean("files2", useFiles).putBoolean("web", useWeb).putString("gkey", googleKey).putString("gcx", googleCx).putString("instructions", instructions).putBoolean("direct", directAnswers)
        .putString("voiceId", voiceId).putFloat("speed", speed).putFloat("silence", silenceSec).putInt("ctx", contextSize).apply()

    fun setBrainChoice(id: String) { brainId = id; save() }
    fun setLanguage(l: Lang) {
        lang = l
        if (voice.lang != l) VOICES.firstOrNull { it.lang == l }?.let { voiceId = it.id }
        save()
    }
    fun toggleSpeak() { speakReplies = !speakReplies; if (!speakReplies) mouth.shutUp(); save() }
    fun toggleThink() { think = !think; save() }
    fun toggleDirect() { directAnswers = !directAnswers; save() }
    fun toggleFiles() { useFiles = !useFiles; save() }
    fun toggleWeb() { useWeb = !useWeb; save() }
    fun setGoogle(key: String, cx: String) { googleKey = key.trim(); googleCx = cx.trim(); save() }

    private fun toolSchema(): JSONArray? {
        val all = JSONArray()
        if (useFiles) for (i in 0 until files.schema.length()) all.put(files.schema.get(i))
        if (useWeb) for (i in 0 until web.schema.length()) all.put(web.schema.get(i))
        return if (all.length() > 0) all else null
    }
    fun updateInstructions(s: String) { instructions = s; save() }
    fun pickVoice(id: String) { voiceId = id; save() }
    fun pickSpeed(s: Float) { speed = s; save() }
    fun pickSilence(s: Float) { silenceSec = s; save() }
    /** Changing the conversation memory reloads the brain on the next message. */
    fun pickContext(c: Int) { if (c != contextSize) { contextSize = c; save(); engine.stop() } }

    fun newChat() { stopAll(); messages.clear(); history = JSONArray(); chatId = chats.newId() }

    fun openChat(id: String) {
        val (msgs, h) = chats.load(id) ?: return
        stopAll(); messages.clear(); messages.addAll(msgs); history = h; chatId = id
    }

    fun deleteChat(id: String) {
        chats.delete(id); refreshChats()
        if (id == chatId) newChat()
    }

    private fun refreshChats() { chatList.clear(); chatList.addAll(chats.list()) }

    private suspend fun saveChat() = withContext(Dispatchers.Main) {
        chats.save(chatId, messages.toList(), history); refreshChats()
    }

    // ---------- download ----------
    fun download(p: Pack) {
        if (progress.containsKey(p.id)) return
        progress[p.id] = 0f to "Starting…"
        viewModelScope.launch(Dispatchers.IO) {
            try {
                store.download(p) { f, s -> progress[p.id] = f to s }
            } catch (_: java.util.concurrent.CancellationException) {
            } catch (e: Exception) {
                error = "Download of ${p.title} failed: ${e.message}. Try again: it resumes where it stopped."
            }
            progress.remove(p.id)
            readyTick++
        }
    }
    var benchResult by mutableStateOf("")
    fun runVoiceBenchmark() {
        if (!voiceReady) { error = "Download a speaking voice first."; return }
        benchResult = "Testing… (about 20 seconds)"
        viewModelScope.launch(Dispatchers.IO) {
            benchResult = try { mouth.voice = voice; mouth.benchmark(lang) } catch (e: Exception) { "Test failed: ${e.message}" }
        }
    }

    fun cancelDownload(p: Pack) = store.cancel(p)
    fun delete(p: Pack) { if (engine.loadedModel?.parentFile == store.dir(p)) engine.stop(); store.delete(p); readyTick++ }

    // ---------- conversation ----------
    fun sendText(text: String) {
        if (text.isBlank() || phase == Phase.Thinking || phase == Phase.Loading) return
        viewModelScope.launch(Dispatchers.IO) { respond(text.trim()) }
    }

    fun toggleConversation() {
        if (conversation) { endConversation(); return }
        if (!voiceReady) { error = "First download the voice models and a speaking voice (Settings ⚙️)."; return }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                phase = Phase.Loading
                mouth.voice = voice
                ears.prepare(lang, silenceSec); mouth.prepare(lang)
                mouth.speed = speed
                ensureBrain()
                conversation = true
                VoiceService.start(getApplication())   // keeps listening with the screen locked
                phase = Phase.Listening
                ears.start(onLevel = { micLevel = it }) { audio ->
                    ears.paused = true
                    viewModelScope.launch(Dispatchers.IO) {
                        phase = Phase.Transcribing
                        val text = try { ears.transcribe(audio) } catch (e: Exception) { "" }
                        if (text.length < 2 || isNoise(text)) {
                            phase = if (conversation) Phase.Listening else Phase.Idle
                            ears.paused = false
                        } else respond(text)
                    }
                }
            } catch (e: Exception) {
                error = e.message; endConversation()
            }
        }
    }

    /** Stop button: ends listening, stops the voice and the answer, and unloads the brain to free memory. */
    fun stopEverything() { endConversation(); engine.stop() }

    private fun endConversation() {
        conversation = false; ears.stop(); mouth.shutUp(); engine.cancel()
        phase = Phase.Idle
        VoiceService.stop(getApplication())
    }

    private fun isNoise(t: String) = t.trim('.', ' ', '!', '?').lowercase() in
        setOf("", "grazie", "sottotitoli", "thank you", "thanks for watching", "you", "sottotitoli creati dalla comunità amara.org")

    fun stopAll() {
        engine.cancel(); mouth.shutUp()
        if (!conversation) phase = Phase.Idle else { phase = Phase.Listening; ears.paused = false }
    }

    private fun ensureBrain() {
        val p = brain
        if (!store.isReady(p)) error("Download the ${p.title} model first (Settings ⚙️).")
        val gguf = store.ggufOf(p) ?: error("Model file missing")
        if (engine.loadedModel != gguf || engine.loadedCtx != contextSize || !engine.alive()) {
            val prev = phase
            phase = Phase.Loading
            val ctx = contextSize   // the user's choice in Settings (same for every model)
            engine.stop()   // free the previous brain before measuring
            Thread.sleep(800)   // give Android a moment to reclaim its memory
            val need = Brain.neededRam(gguf, ctx); val free = Brain.availableRam()
            if (free < need && !loadAnyway) {
                phase = prev
                memoryWarning = "${p.title} needs about ${"%.1f".format(need / 1e9)} GB, and ${"%.1f".format(free / 1e9)} GB is free right now.\n\n" +
                    "Android can usually make room by closing apps you're not using (like YouTube or Chrome in the background). " +
                    "Apps that are actively running, like a recording, are not closed.\n\n" +
                    "If it really doesn't fit, Android may close Local AI instead."
                throw MemoryCheck()
            }
            loadAnyway = false
            engine.start(gguf, ctxSize = ctx)
            phase = prev
        }
    }

    private suspend fun respond(userText: String) {
        pendingText = userText
        try {
            ensureBrain()
            if (speakReplies && voiceReady) {
                mouth.voice = voice
                mouth.prepare(lang)
                mouth.speed = speed
            }
            withContext(Dispatchers.Main) { messages.add(Msg("user", userText)) }
            history.put(JSONObject().put("role", "user").put("content", userText))
            phase = Phase.Thinking
            answering = true

            val idx = withContext(Dispatchers.Main) { messages.add(Msg("assistant", "")); messages.lastIndex }
            var shown = ""
            var thinking = ""
            val sentence = StringBuilder()
            var notes = ""
            var spokenChunks = 0

            var finalRound = false
            for (round in 0 until 4) {
                finalRound = round == 3   // last round: no tools, so the model must answer
                val msgs = JSONArray()
                val sys = listOfNotNull(
                    if (directAnswers && !think) DIRECT_ANSWER else null,
                    instructions.takeIf { it.isNotBlank() }).joinToString("\n\n")
                if (sys.isNotEmpty()) msgs.put(JSONObject().put("role", "system").put("content", sys))
                val start = maxOf(0, history.length() - 40)
                for (i in start until history.length()) {
                    val m = history.getJSONObject(i)
                    // keep old tool results (web pages, files) short so the small context doesn't overflow
                    if (m.optString("role") == "tool" && i < history.length() - 6 && m.optString("content").length > 600)
                        msgs.put(JSONObject(m.toString()).put("content", m.getString("content").take(600) + " …"))
                    else msgs.put(m)
                }

                val canThink = brain.canThink
                if (finalRound) msgs.put(JSONObject().put("role", "system").put("content",
                    "Tools are no longer available. Answer the user's last message now, directly, in plain text."))
                val reply = engine.chat(msgs, if (finalRound) null else toolSchema(), canThink && think,
                    onThinking = { t ->
                        thinking += t
                        messages[idx] = messages[idx].copy(thinking = thinking)
                    },
                    onText = { t ->
                        shown += t
                        messages[idx] = messages[idx].copy(text = shown)
                        if (speakReplies && voiceReady) {
                            sentence.append(t)
                            while (sentence.isNotEmpty() && sentence[0].isWhitespace()) sentence.deleteCharAt(0)
            // First piece: the first sentence, so the voice starts at once.
                            // Then: whole sentences (short ones merged), synthesized while the previous one plays.
                            val re = if (spokenChunks == 0) Regex("""(?s)^(.{8,}?[.!?…\n])\s""") else Regex("""(?s)^(.{40,}?[.!?…\n])\s""")
                            val m = re.find(sentence)
                            if (m != null) {
                                phase = Phase.Speaking; ears.paused = true
                                mouth.say(m.groupValues[1]); sentence.delete(0, m.range.last + 1); spokenChunks++
                            }
                        }
                    },
                    onReset = { visible ->
                        mouth.shutUp(); sentence.clear(); spokenChunks = 0
                        shown = visible
                        messages[idx] = messages[idx].copy(text = shown, thinking = thinking)
                    })

                val am = JSONObject().put("role", "assistant").put("content", reply.content)
                if (reply.toolCalls.length() > 0) am.put("tool_calls", reply.toolCalls)
                history.put(am)
                if (reply.stopped || reply.toolCalls.length() == 0) break

                for (i in 0 until reply.toolCalls.length()) {
                    val tc = reply.toolCalls.getJSONObject(i)
                    val f = tc.getJSONObject("function")
                    val name = f.getString("name"); val args = f.optString("arguments", "{}")
                    val result: String
                    if (name in web.names && !useWeb) {
                        result = "Web search is turned off by the user. Answer from your own knowledge, and say you could not check online."
                        notes += "🌐 search is off: answered without the web\n"
                        messages[idx] = messages[idx].copy(note = notes.trim())
                    } else if (name !in web.names && !useFiles) {
                        result = "File access is turned off by the user."
                    } else if (name in web.names) {
                        web.googleKey = googleKey; web.googleCx = googleCx
                        val what = runCatching { JSONObject(args).let { it.optString("query").ifEmpty { it.optString("url") } } }.getOrDefault("")
                        notes += (if (name == "web_search") "🌐 searched: $what" else "🌐 read: $what") + "\n"
                        messages[idx] = messages[idx].copy(note = notes.trim())
                        result = "Today is ${java.time.LocalDate.now()}.\n" + web.run(name, args)
                    } else {
                        result = files.run(name, args)
                        // show only which file, never its content
                        val file = runCatching { JSONObject(args).optString("name") }.getOrDefault("")
                        notes += "📁 ${name.replace('_', ' ')}${if (file.isNotEmpty()) ": $file" else ""}\n"
                    }
                    messages[idx] = messages[idx].copy(note = notes.trim())
                    history.put(JSONObject().put("role", "tool").put("tool_call_id", tc.getString("id")).put("content", result))
                }
                if (shown.isNotEmpty()) { shown += "\n"; sentence.append("\n") }
            }

            if (shown.isBlank()) {
                shown = "I couldn't produce an answer this time (the model kept trying to use tools). " +
                    (if (!useWeb) "Web search is off; turn it on in Settings if you need fresh information. " else "") +
                    "Try asking again in a simpler way, or switch brain."
                messages[idx] = messages[idx].copy(text = shown)
            }
            if (speakReplies && voiceReady && sentence.isNotBlank()) {
                phase = Phase.Speaking; ears.paused = true
                mouth.say(sentence.toString()); sentence.clear()
            }
            answering = false
            saveChat()
            if (!(speakReplies && voiceReady) || !mouth.isSpeaking()) {
                phase = if (conversation) Phase.Listening else Phase.Idle
                ears.paused = false
            }
        } catch (e: MemoryCheck) {
            answering = false
        } catch (e: Exception) {
            answering = false
            error = e.message ?: e.toString()
            phase = if (conversation) Phase.Listening else Phase.Idle
            ears.paused = false
        }
    }

    override fun onCleared() { VoiceService.stop(getApplication()); ears.stop(); mouth.release(); engine.stop() }
}
