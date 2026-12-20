package app.ailocale

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC   // the volume keys control the voice
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFD97757), background = Color(0xFF1F1E1D),
                surface = Color(0xFF2A2927), surfaceVariant = Color(0xFF393836))) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { App() }
            }
        }
    }

    fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

@Composable
fun App(vm: ChatViewModel = viewModel()) {
    var settings by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    val needsSetup = !vm.ready(vm.brain) || !vm.voiceReady
    LaunchedEffect(Unit) { if (needsSetup) settings = true }

    when {
        settings -> { BackHandler { settings = false }; SettingsScreen(vm) { settings = false } }
        historyOpen -> { BackHandler { historyOpen = false }; HistoryScreen(vm) { historyOpen = false } }
        else -> ChatScreen(vm, openSettings = { settings = true }, openHistory = { historyOpen = true })
    }

    vm.memoryWarning?.let { msg ->
        AlertDialog(onDismissRequest = { vm.memoryWarning = null },
            title = { Text("Memory is tight") }, text = { Text(msg) },
            confirmButton = { TextButton({ vm.confirmLoadAnyway() }) { Text("Load anyway") } },
            dismissButton = { TextButton({ vm.memoryWarning = null }) { Text("Cancel") } })
    }
    vm.error?.let { msg ->
        AlertDialog(onDismissRequest = { vm.error = null },
            confirmButton = { TextButton({ vm.error = null }) { Text("OK") } },
            title = { Text("Heads up") }, text = { Text(msg) })
    }
}

@Composable
fun ChatScreen(vm: ChatViewModel, openSettings: () -> Unit, openHistory: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Mic is required; notifications are optional (needed only to see the background "listening" notification).
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) vm.toggleConversation()
        else vm.error = "Without the microphone I can only chat by text."
    }
    LaunchedEffect(vm.messages.size, vm.messages.lastOrNull()?.text?.length) {
        if (vm.messages.isNotEmpty()) list.animateScrollToItem(vm.messages.lastIndex)
    }
    LaunchedEffect(vm.conversation) { (ctx as? MainActivity)?.keepScreenOn(vm.conversation) }

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        // --- top bar ---
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(openHistory) { Icon(Icons.Filled.History, "Conversations") }
            Box(Modifier.weight(1f)) { BrainPicker(vm) }   // takes only the space left, so the icons always fit
            TextButton({ vm.setLanguage(if (vm.lang == Lang.IT) Lang.EN else Lang.IT) }) {
                Text(if (vm.lang == Lang.IT) "🇮🇹" else "🇬🇧", fontSize = 22.sp)
            }
            IconButton({ vm.toggleSpeak() }) {
                Icon(if (vm.speakReplies) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    "Voice", tint = if (vm.speakReplies) MaterialTheme.colorScheme.primary else Color.Gray)
            }
            IconButton({ vm.newChat() }) { Icon(Icons.Filled.Add, "New chat") }
            IconButton(openSettings) { Icon(Icons.Filled.Settings, "Settings") }
        }
        if (vm.conversation) {
            Surface(color = Color(0xFF3B1F1D), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🎙 Listening — also with the screen locked", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Button({ vm.stopEverything() }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E))) {
                        Icon(Icons.Filled.Stop, null); Text(" Stop")
                    }
                }
            }
        }
        if (vm.brain.canThink) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = vm.think, onClick = { vm.toggleThink() },
                    label = { Text(if (vm.think) "🧠 Think (slower)" else "⚡ Fast") })
            }
        }

        // --- messages ---
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), state = list) {
            if (vm.messages.isEmpty()) item {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Type, or tap the mic to talk.",
                        color = Color.Gray)
                }
            }
            itemsIndexed(vm.messages) { _, m -> Bubble(m) }
        }

        // --- status ---
        if (vm.phase != Phase.Idle) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (vm.phase == Phase.Listening) {
                    Box(Modifier.size(10.dp).scale(1f + vm.micLevel * 4).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                } else CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(vm.phase.label, color = Color.LightGray, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                if (vm.phase == Phase.Thinking || vm.phase == Phase.Speaking) {
                    OutlinedButton({ vm.stopAll() }) { Icon(Icons.Filled.Stop, null); Text(" Stop") }
                }
            }
        }

        // --- input ---
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f),
                placeholder = { Text("Message…") },
                shape = RoundedCornerShape(24.dp), maxLines = 5)
            Spacer(Modifier.width(6.dp))
            if (input.isNotBlank()) {
                FilledIconButton({ vm.sendText(input); input = "" }, Modifier.size(52.dp)) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            } else {
                FilledIconButton(
                    onClick = {
                        if (vm.conversation) vm.toggleConversation()
                        else micPerm.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
                    },
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (vm.conversation) Color(0xFFB3261E) else MaterialTheme.colorScheme.primary)
                ) { Icon(if (vm.conversation) Icons.Filled.MicOff else Icons.Filled.Mic, "Talk") }
            }
        }
    }
}

@Composable
fun BrainPicker(vm: ChatViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) {
            Text(vm.brain.title, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            Catalog.brains.forEach { p ->
                DropdownMenuItem(
                    text = { Column { Text(p.title); Text(if (vm.ready(p)) p.subtitle else "Not downloaded (${p.sizeGb} GB)", fontSize = 12.sp, color = Color.Gray) } },
                    onClick = { vm.setBrainChoice(p.id); open = false })
            }
        }
    }
}

@Composable
fun Bubble(m: Msg) {
    val mine = m.role == "user"
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        if (m.thinking.isNotBlank()) {
            var open by remember { mutableStateOf(false) }
            Text(if (open) "🧠 " + m.thinking else "🧠 Reasoning (tap to show)",
                Modifier.clickable { open = !open }.padding(4.dp), color = Color.Gray, fontSize = 12.sp, fontStyle = FontStyle.Italic)
        }
        if (m.note.isNotBlank()) Text(m.note, color = Color(0xFF8AB4F8), fontSize = 12.sp, modifier = Modifier.padding(4.dp))
        if (m.text.isNotBlank() || (!mine && m.thinking.isBlank())) {
            Surface(shape = RoundedCornerShape(18.dp),
                color = if (mine) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent) {
                Text(m.text.ifBlank { "…" }, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), fontSize = 16.sp, color = Color.White)
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: ChatViewModel, close: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text("Everything runs on the phone. Internet is only used once, to download the models.", color = Color.Gray, fontSize = 13.sp)

        Section("🧠 Brains (pick at least one)")
        Catalog.brains.forEach { PackRow(vm, it) }

        Section("🎙️ Listening (both are needed)")
        Catalog.voice.forEach { PackRow(vm, it) }

        Section("🔊 Speaking voice")
        Text("Pick a voice for ${vm.lang.label}. Fast voices have no gaps; Kokoro sounds more natural but pauses between sentences.",
            color = Color.Gray, fontSize = 12.sp)
        VOICES.filter { it.lang == vm.lang }.forEach { v ->
            val pack = Catalog.findPack(v.packId)!!
            val prog = vm.progress[pack.id]
            Row(Modifier.fillMaxWidth().clickable { vm.pickVoice(v.id) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(vm.voiceId == v.id, { vm.pickVoice(v.id) })
                Column(Modifier.weight(1f)) {
                    Text(v.label)
                    if (prog != null) LinearProgressIndicator({ prog.first }, Modifier.fillMaxWidth())
                }
                when {
                    prog != null -> TextButton({ vm.cancelDownload(pack) }) { Text("Cancel") }
                    !vm.ready(pack) -> TextButton({ vm.download(pack) }) { Text("Get ${(pack.sizeGb * 1000).toInt()} MB") }
                }
            }
        }
        Section("🧠 Conversation memory")
        Text("How much of the conversation the brain can keep in mind at once. More memory = longer chats, but more RAM.",
            color = Color.Gray, fontSize = 12.sp)
        listOf(4096 to "4,096 tokens · about 3,000 words · least RAM",
               8192 to "8,192 tokens · about 6,000 words (default)",
               16384 to "16,384 tokens · about 12,000 words · K2 may not fit").forEach { (c, label) ->
            Row(Modifier.fillMaxWidth().clickable { vm.pickContext(c) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(vm.contextSize == c, { vm.pickContext(c) }); Text(label, fontSize = 14.sp)
            }
        }

        Section("👂 Listening")
        Text("Wait before answering: ${"%.1f".format(vm.silenceSec)} s of silence")
        Slider(vm.silenceSec, { vm.pickSilence((it * 10).toInt() / 10f) }, valueRange = 0.5f..3f)
        Text("How long you must stay quiet before it decides you finished. Longer = you can pause to think. " +
            "Applies the next time you turn on the mic.", color = Color.Gray, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedButton({ vm.runVoiceBenchmark() }) { Text("Voice speed test") }
        if (vm.benchResult.isNotEmpty()) Text(vm.benchResult, fontSize = 12.sp, color = Color.LightGray)
        Text("Speed: ${"%.1f".format(vm.speed)}x")
        Slider(vm.speed, { vm.pickSpeed((it * 10).toInt() / 10f) }, valueRange = 0.7f..1.5f)
        Text("Use the phone's volume keys to change the volume.", color = Color.Gray, fontSize = 13.sp)

        Section("🌐 Web search")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(vm.useWeb, { vm.toggleWeb() }); Spacer(Modifier.width(8.dp))
            Text("Let the AI search the web and read pages")
        }
        Text("Only the search words and page addresses go online. Conversations and the model stay on the phone. " +
            "Uses DuckDuckGo, or Google if you add your own key below (100 free searches a day).", color = Color.Gray, fontSize = 12.sp)
        var gk by remember { mutableStateOf(vm.googleKey) }
        var gc by remember { mutableStateOf(vm.googleCx) }
        OutlinedTextField(gk, { gk = it; vm.setGoogle(gk, gc) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Google API key (optional)") })
        OutlinedTextField(gc, { gc = it; vm.setGoogle(gk, gc) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Google search engine ID (optional)") })
        Text(if (vm.googleKey.isNotBlank() && vm.googleCx.isNotBlank()) "Using Google (falls back to DuckDuckGo if it fails)" else "Using DuckDuckGo",
            color = Color(0xFF81C995), fontSize = 12.sp)

        Section("📁 Files")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(vm.useFiles, { vm.toggleFiles() }); Spacer(Modifier.width(8.dp))
            Text("Let the AI create and read files")
        }
        Text("Folder: ${vm.files.folder.path}", color = Color.Gray, fontSize = 12.sp)
        if (!Environment.isExternalStorageManager()) {
            TextButton({
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }) { Text("Use an AI folder you can see in the Files app (needs permission)") }
        }

        Section("⚡ Fast mode")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(vm.directAnswers, { vm.toggleDirect() }); Spacer(Modifier.width(8.dp))
            Text("Stop the model from saying its reasoning out loud")
        }
        Text("Adds one hidden line in Fast mode: \"$DIRECT_ANSWER\"", color = Color.Gray, fontSize = 12.sp)

        Section("✍️ Custom instructions (optional)")
        OutlinedTextField(vm.instructions, { vm.updateInstructions(it) }, Modifier.fillMaxWidth().heightIn(min = 100.dp),
            placeholder = { Text("Empty = no instructions. E.g. \"Correct my English mistakes\"") })
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
fun Section(t: String) {
    Spacer(Modifier.height(20.dp)); Text(t, fontSize = 17.sp, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(6.dp))
}

@Composable
fun PackRow(vm: ChatViewModel, p: Pack) {
    val prog = vm.progress[p.id]
    val ready = vm.ready(p)
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.title, fontWeight = FontWeight.SemiBold)
                    Text(p.subtitle, fontSize = 12.sp, color = Color.Gray)
                    Text(if (p.sizeGb >= 0.01) "${p.sizeGb} GB" else "< 10 MB", fontSize = 12.sp, color = Color.Gray)
                }
                when {
                    prog != null -> TextButton({ vm.cancelDownload(p) }) { Text("Cancel") }
                    ready -> TextButton({ vm.delete(p) }) { Text("Delete", color = Color(0xFFF28B82)) }
                    else -> Button({ vm.download(p) }) { Text("Download") }
                }
            }
            if (prog != null) {
                LinearProgressIndicator({ prog.first }, Modifier.fillMaxWidth().padding(top = 8.dp))
                Text("${prog.second} ${(prog.first * 100).toInt()}%", fontSize = 12.sp, color = Color.Gray)
            } else if (ready) Text("✓ Ready", color = Color(0xFF81C995), fontSize = 12.sp)
        }
    }
}

@Composable
fun HistoryScreen(vm: ChatViewModel, close: () -> Unit) {
    val fmt = remember { java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.ENGLISH) }
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Conversations", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            TextButton({ vm.newChat(); close() }) { Icon(Icons.Filled.Add, null); Text(" New") }
        }
        if (vm.chatList.isEmpty()) Text("No saved conversations yet.", color = Color.Gray, modifier = Modifier.padding(16.dp))
        LazyColumn {
            itemsIndexed(vm.chatList) { _, c ->
                Row(Modifier.fillMaxWidth().clickable { vm.openChat(c.id); close() }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.title, maxLines = 1, color = Color.White)
                        Text(fmt.format(java.util.Date(c.updated)), fontSize = 12.sp, color = Color.Gray)
                    }
                    IconButton({ vm.deleteChat(c.id) }) { Icon(Icons.Filled.Delete, "Delete", tint = Color.Gray) }
                }
                HorizontalDivider(color = Color(0xFF393836))
            }
        }
    }
}
