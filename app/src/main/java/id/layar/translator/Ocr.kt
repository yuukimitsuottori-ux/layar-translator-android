package id.layar.translator

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class OcrBlock(val text: String, val box: FloatArray)

val OCR_SCRIPTS: List<Pair<String, String>> = listOf(
    "ja" to "Jepang (juga membaca huruf Latin)",
    "ko" to "Korea",
    "zh" to "Mandarin",
    "latin" to "Latin (Inggris, Indonesia, dll)"
)

object Ocr {
    private val clients = HashMap<String, TextRecognizer>()

    private fun client(script: String): TextRecognizer {
        synchronized(clients) {
            val existing = clients[script]
            if (existing != null) return existing
            val made: TextRecognizer = when (script) {
                "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
                "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }
            clients[script] = made
            return made
        }
    }

    /** Membaca teks dari bitmap. Dipanggil dari thread latar (memblokir sampai selesai). */
    fun read(bmp: Bitmap, script: String): List<OcrBlock> {
        val result = Tasks.await(client(script).process(InputImage.fromBitmap(bmp, 0)))
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val joiner = if (script == "ja" || script == "zh") "" else " "
        val out = ArrayList<OcrBlock>()
        for (b in result.textBlocks) {
            val r = b.boundingBox ?: continue
            val text = b.text.replace("\r", "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(joiner)
            if (text.none { it.isLetter() }) continue
            val box = floatArrayOf(
                (r.left / w * 1000f).coerceIn(0f, 1000f),
                (r.top / h * 1000f).coerceIn(0f, 1000f),
                (r.right / w * 1000f).coerceIn(0f, 1000f),
                (r.bottom / h * 1000f).coerceIn(0f, 1000f)
            )
            if (box[2] - box[0] < 5f || box[3] - box[1] < 5f) continue
            out.add(OcrBlock(text, box))
            if (out.size >= 30) break
        }
        return out
    }
}
