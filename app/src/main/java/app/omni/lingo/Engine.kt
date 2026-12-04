package app.omni.lingo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Base64
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Lang(val name: String, val code: String, val tess: String, val ocrs: String?)

val LANGS = listOf(
    Lang("العربية", "ar", "ara", "ara"), Lang("English", "en", "eng", "eng"),
    Lang("Français", "fr", "fra", "fre"), Lang("Deutsch", "de", "deu", "ger"),
    Lang("Español", "es", "spa", "spa"), Lang("Italiano", "it", "ita", "ita"),
    Lang("Português", "pt", "por", "por"), Lang("Русский", "ru", "rus", "rus"),
    Lang("Türkçe", "tr", "tur", "tur"), Lang("فارسی", "fa", "fas", null),
    Lang("اردو", "ur", "urd", null), Lang("हिन्दी", "hi", "hin", null),
    Lang("中文", "zh", "chi_sim", "chs"), Lang("日本語", "ja", "jpn", "jpn"),
    Lang("한국어", "ko", "kor", "kor"), Lang("Indonesia", "id", "ind", null),
    Lang("Nederlands", "nl", "nld", "dut"), Lang("Polski", "pl", "pol", "pol"),
    Lang("Українська", "uk", "ukr", "ukr"), Lang("עברית", "he", "heb", null),
    Lang("বাংলা", "bn", "ben", null), Lang("ไทย", "th", "tha", "tha"),
    Lang("Tiếng Việt", "vi", "vie", "vnm"), Lang("Ελληνικά", "el", "ell", "gre"),
)

object Engine {
    fun online(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun tessFile(ctx: Context, code: String) = File(ctx.filesDir, "tessdata/$code.traineddata")

    private fun post(url: String, body: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.connectTimeout = 15000
        c.readTimeout = 45000
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(body.toByteArray()) }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun scale(b: Bitmap, max: Int): Bitmap {
        val m = maxOf(b.width, b.height)
        if (m <= max) return b
        val f = max.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
    }

    suspend fun load(ctx: Context, uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        val b = ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
            ?: error("تعذّر فتح الصورة")
        scale(b, 2400)
    }

    // ---------- OCR ----------
    suspend fun ocr(ctx: Context, bmp: Bitmap, lang: Lang): Pair<String, String> {
        val hasModel = tessFile(ctx, lang.tess).exists()
        if (online(ctx)) {
            try { return ocrOnline(bmp, lang) to "أونلاين" } catch (e: Exception) { if (!hasModel) throw e }
        }
        return ocrOffline(ctx, bmp, lang) to "أوفلاين"
    }

    private suspend fun ocrOnline(bmp: Bitmap, lang: Lang): String = withContext(Dispatchers.IO) {
        val bos = ByteArrayOutputStream()
        scale(bmp, 1400).compress(Bitmap.CompressFormat.JPEG, 75, bos)
        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        val body = "apikey=helloworld&OCREngine=2&detectOrientation=true" +
            (lang.ocrs?.let { "&language=$it" } ?: "") +
            "&base64Image=" + URLEncoder.encode("data:image/jpeg;base64,$b64", "UTF-8")
        val j = JSONObject(post("https://api.ocr.space/parse/image", body))
        if (j.optBoolean("IsErroredOnProcessing")) error(j.optJSONArray("ErrorMessage")?.optString(0) ?: "خطأ في الخدمة")
        j.getJSONArray("ParsedResults").getJSONObject(0).getString("ParsedText")
    }

    private suspend fun ocrOffline(ctx: Context, bmp: Bitmap, lang: Lang): String = withContext(Dispatchers.IO) {
        if (!tessFile(ctx, lang.tess).exists()) error("حمّل نموذج OCR للغة ${lang.name} من قسم النماذج")
        val api = TessBaseAPI()
        try {
            if (!api.init(ctx.filesDir.absolutePath, lang.tess)) error("تعذّر تشغيل النموذج")
            api.setImage(bmp)
            api.getUTF8Text() ?: ""
        } finally { api.recycle() }
    }

    // ---------- Translate ----------
    suspend fun translate(ctx: Context, text: String, src: Lang?, tgt: Lang): Pair<String, String> {
        if (online(ctx)) {
            try { return gTranslate(text, src?.code ?: "auto", tgt.code) to "أونلاين" } catch (_: Exception) {}
        }
        val s = src?.code ?: LanguageIdentification.getClient().identifyLanguage(text).await()
        if (s == "und") error("مش قادر أحدد لغة النص، اختارها يدويًا")
        return mlTranslate(text, s, tgt.code) to "أوفلاين"
    }

    private suspend fun gTranslate(text: String, sl: String, tl: String): String = withContext(Dispatchers.IO) {
        val r = post(
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t",
            "q=" + URLEncoder.encode(text, "UTF-8")
        )
        val a = JSONArray(r).getJSONArray(0)
        buildString { for (i in 0 until a.length()) append(a.getJSONArray(i).optString(0, "")) }
    }

    private suspend fun mlTranslate(text: String, s: String, t: String): String {
        val sl = TranslateLanguage.fromLanguageTag(s) ?: error("اللغة غير مدعومة أوفلاين")
        val tl = TranslateLanguage.fromLanguageTag(t) ?: error("اللغة غير مدعومة أوفلاين")
        if (sl == tl) return text
        val tr = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(sl).setTargetLanguage(tl).build())
        try {
            try { tr.downloadModelIfNeeded(DownloadConditions.Builder().build()).await() }
            catch (e: Exception) { error("حمّل نموذجي اللغتين من قسم النماذج") }
            return tr.translate(text).await()
        } finally { tr.close() }
    }

    suspend fun downloadedTranslation(): List<String> =
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await().map { it.language }

    suspend fun mlDownload(code: String) {
        val mgr = RemoteModelManager.getInstance()
        for (c in listOf(code, "en")) {
            val tag = TranslateLanguage.fromLanguageTag(c) ?: error("غير مدعومة")
            mgr.download(TranslateRemoteModel.Builder(tag).build(), DownloadConditions.Builder().build()).await()
        }
    }

    suspend fun mlDelete(code: String) {
        val tag = TranslateLanguage.fromLanguageTag(code) ?: return
        RemoteModelManager.getInstance().deleteDownloadedModel(TranslateRemoteModel.Builder(tag).build()).await()
    }

    // ---------- Model download (Tesseract) ----------
    suspend fun downloadTess(ctx: Context, code: String, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dest = tessFile(ctx, code)
        dest.parentFile!!.mkdirs()
        val tmp = File(dest.path + ".part")
        val c = URL("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/$code.traineddata")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        val total = c.contentLengthLong
        c.inputStream.use { i ->
            tmp.outputStream().use { o ->
                val buf = ByteArray(65536)
                var done = 0L
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        if (!tmp.renameTo(dest)) error("تعذّر حفظ النموذج")
    }
}
