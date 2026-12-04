package app.omni.lingo

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val BgC = Color(0xFF0E1224)
private val CardC = Color(0xFF1A1F3A)
private val AccC = Color(0xFF7C9CFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { App() }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var shared by remember { mutableStateOf("") }
    var ttsLang by remember { mutableStateOf(LANGS[0]) }
    var ready by remember { mutableStateOf(false) }
    val tts = remember { TextToSpeech(ctx) { ready = it == TextToSpeech.SUCCESS } }
    DisposableEffect(Unit) { onDispose { tts.shutdown() } }

    val speak: (String, Lang) -> String = { text, l ->
        if (!ready) "محرك الصوت لسه بيجهز"
        else {
            val r = tts.setLanguage(Locale.forLanguageTag(l.code))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                "صوت ${l.name} مش متاح، اضغط تثبيت الأصوات"
            else { tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u"); "" }
        }
    }
    val stop: () -> Unit = { tts.stop() }

    MaterialTheme(colorScheme = darkColorScheme(primary = AccC, onPrimary = Color.Black, background = BgC, surface = CardC)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Scaffold(
                containerColor = BgC,
                bottomBar = {
                    NavigationBar(containerColor = CardC) {
                        val items = listOf(
                            "مسح OCR" to Icons.Rounded.DocumentScanner, "ترجمة" to Icons.Rounded.Translate,
                            "صوت" to Icons.Rounded.RecordVoiceOver, "النماذج" to Icons.Rounded.CloudDownload,
                        )
                        items.forEachIndexed { i, (label, icon) ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Icon(icon, null) }, label = { Text(label) })
                        }
                    }
                },
            ) { pad ->
                Column(Modifier.padding(pad).fillMaxSize()) {
                    Header(tab)
                    when (tab) {
                        0 -> OcrScreen(
                            onTranslate = { shared = it; tab = 1 },
                            onSpeak = { t, l -> shared = t; ttsLang = l; tab = 2 })
                        1 -> TranslateScreen(shared, { shared = it },
                            onSpeak = { t, l -> shared = t; ttsLang = l; tab = 2 })
                        2 -> TtsScreen(shared, { shared = it }, ttsLang, { ttsLang = it }, speak, stop)
                        else -> ModelsScreen()
                    }
                }
            }
        }
    }
}

@Composable
fun Header(tab: Int) {
    val ctx = LocalContext.current
    val on = remember(tab) { Engine.online(ctx) }
    val titles = listOf("قارئ النصوص", "المترجم", "تحويل النص لصوت", "إدارة النماذج")
    Row(
        Modifier.fillMaxWidth()
            .background(Brush.horizontalGradient(listOf(Color(0xFF3B4CCA), Color(0xFF7C4DFF))))
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(titles[tab], fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
        AssistChip(onClick = {}, label = { Text(if (on) "أونلاين" else "أوفلاين") },
            leadingIcon = { Icon(if (on) Icons.Rounded.Cloud else Icons.Rounded.CloudOff, null) })
    }
}

@Composable
fun LangPicker(label: String, value: Lang?, auto: Boolean = false, onPick: (Lang?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label: ${value?.name ?: "تلقائي"}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (auto) DropdownMenuItem(text = { Text("تلقائي") }, onClick = { onPick(null); open = false })
            LANGS.forEach { l -> DropdownMenuItem(text = { Text(l.name) }, onClick = { onPick(l); open = false }) }
        }
    }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardC), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun OcrScreen(onTranslate: (String) -> Unit, onSpeak: (String, Lang) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var lang by remember { mutableStateOf(LANGS[0]) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var text by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true; status = "جاري القراءة..."
            try {
                val b = Engine.load(ctx, uri)
                bmp = b
                val (t, mode) = Engine.ocr(ctx, b, lang)
                text = t; status = "تم ($mode)"
            } catch (e: Exception) { status = "فشل: ${e.message}" } finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            LangPicker("لغة النص", lang) { lang = it ?: lang }
            Button(onClick = { pick.launch("image/*") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Image, null); Spacer(Modifier.width(8.dp)); Text("اختار صورة")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(12.dp))) }
            if (status.isNotEmpty()) Text(status, color = AccC)
        }
        Panel {
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 140.dp), label = { Text("النص المستخرج") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clip.setText(AnnotatedString(text)) }) { Icon(Icons.Rounded.ContentCopy, null) }
                Button(onClick = { onTranslate(text) }, enabled = text.isNotBlank()) { Text("ترجمة") }
                Button(onClick = { onSpeak(text, lang) }, enabled = text.isNotBlank()) { Text("نطق") }
            }
        }
    }
}

@Composable
fun TranslateScreen(input: String, onInput: (String) -> Unit, onSpeak: (String, Lang) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var src by remember { mutableStateOf<Lang?>(null) }
    var tgt by remember { mutableStateOf(LANGS[1]) }
    var out by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LangPicker("من", src, auto = true) { src = it }
                LangPicker("إلى", tgt) { tgt = it ?: tgt }
            }
            OutlinedTextField(input, onInput, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("النص") })
            Button(
                onClick = {
                    scope.launch {
                        busy = true; status = "جاري الترجمة..."
                        try { val (t, m) = Engine.translate(ctx, input, src, tgt); out = t; status = "تم ($m)" }
                        catch (e: Exception) { status = "فشل: ${e.message}" } finally { busy = false }
                    }
                },
                enabled = input.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth(),
            ) { Icon(Icons.Rounded.Translate, null); Spacer(Modifier.width(8.dp)); Text("ترجم") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotEmpty()) Text(status, color = AccC)
        }
        Panel {
            OutlinedTextField(out, { out = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("الترجمة") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clip.setText(AnnotatedString(out)) }) { Icon(Icons.Rounded.ContentCopy, null) }
                Button(onClick = { onSpeak(out, tgt) }, enabled = out.isNotBlank()) {
                    Icon(Icons.Rounded.VolumeUp, null); Spacer(Modifier.width(6.dp)); Text("نطق")
                }
            }
        }
    }
}

@Composable
fun TtsScreen(
    text: String, onText: (String) -> Unit, lang: Lang, onLang: (Lang) -> Unit,
    speak: (String, Lang) -> String, stop: () -> Unit,
) {
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf("") }
    fun open(i: Intent) { try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { msg = "مش لاقي الإعداد ده على جهازك" } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel {
            LangPicker("اللغة", lang) { onLang(it ?: lang) }
            OutlinedTextField(text, onText, Modifier.fillMaxWidth().heightIn(min = 160.dp), label = { Text("النص") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { msg = speak(text, lang) }, enabled = text.isNotBlank()) {
                    Icon(Icons.Rounded.VolumeUp, null); Spacer(Modifier.width(6.dp)); Text("تشغيل")
                }
                OutlinedButton(onClick = stop) { Icon(Icons.Rounded.Stop, null) }
            }
            if (msg.isNotEmpty()) Text(msg, color = AccC)
        }
        Panel {
            Text("الأصوات الأوفلاين بتتحمّل لمحرك الصوت في جهازك:", fontSize = 13.sp)
            OutlinedButton(onClick = { open(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }, modifier = Modifier.fillMaxWidth()) { Text("تثبيت الأصوات") }
            OutlinedButton(onClick = { open(Intent("com.android.settings.TTS_SETTINGS")) }, modifier = Modifier.fillMaxWidth()) { Text("إعدادات محرك الصوت") }
        }
    }
}

@Composable
fun ModelsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val ocr = remember { mutableStateMapOf<String, Boolean>() }
    val tr = remember { mutableStateMapOf<String, Boolean>() }
    val busy = remember { mutableStateMapOf<String, Float>() }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        LANGS.forEach { ocr[it.tess] = Engine.tessFile(ctx, it.tess).exists() }
        try { Engine.downloadedTranslation().forEach { tr[it] = true } } catch (_: Exception) {}
    }
    fun run(key: String, block: suspend () -> Unit) {
        scope.launch {
            busy[key] = -1f; msg = ""
            try { block() } catch (e: Exception) { msg = "فشل: ${e.message}" } finally { busy.remove(key) }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("نماذج OCR (أوفلاين)", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
        items(LANGS, key = { "o" + it.tess }) { l ->
            val k = "o" + l.tess
            ModelRow(l.name, ocr[l.tess] == true, busy[k],
                onGet = { run(k) { Engine.downloadTess(ctx, l.tess) { p -> busy[k] = p }; ocr[l.tess] = true } },
                onDel = { Engine.tessFile(ctx, l.tess).delete(); ocr[l.tess] = false })
        }
        item { Spacer(Modifier.height(8.dp)); Text("نماذج الترجمة (أوفلاين)", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
        items(LANGS, key = { "t" + it.code }) { l ->
            val k = "t" + l.code
            ModelRow(l.name, tr[l.code] == true, busy[k],
                onGet = { run(k) { Engine.mlDownload(l.code); tr[l.code] = true; tr["en"] = true } },
                onDel = { run(k) { Engine.mlDelete(l.code); tr[l.code] = false } })
        }
        if (msg.isNotEmpty()) item { Text(msg, color = Color(0xFFFF8A80)) }
    }
}

@Composable
fun ModelRow(name: String, installed: Boolean, progress: Float?, onGet: () -> Unit, onDel: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardC), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name)
                if (progress != null) {
                    if (progress < 0f) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                    else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            if (installed) {
                Icon(Icons.Rounded.CheckCircle, null, tint = Color(0xFF69F0AE))
                IconButton(onClick = onDel) { Icon(Icons.Rounded.Delete, null) }
            } else if (progress == null) {
                IconButton(onClick = onGet) { Icon(Icons.Rounded.CloudDownload, null, tint = AccC) }
            }
        }
    }
}
