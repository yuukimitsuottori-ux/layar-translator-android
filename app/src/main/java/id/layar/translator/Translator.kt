package id.layar.translator

import android.graphics.Bitmap

/** Memilih jalur terjemahan: Claude membaca gambar langsung, atau OCR di HP lalu model teks. */
object Translator {
    fun run(p: Prefs, b64: String, bmp: Bitmap?, history: List<Pair<String, String>>): ApiResult {
        if (p.provider != "openai") return Api.translate(p, b64, history)
        if (bmp == null) return ApiResult(false, null, "unknown", "Tangkapan layar kosong.")

        val blocks: List<OcrBlock> = try {
            Ocr.read(bmp, p.ocrScript)
        } catch (e: Exception) {
            return ApiResult(false, null, "ocr", "Gagal membaca teks (OCR): " + (e.message ?: e.javaClass.simpleName))
        }
        if (blocks.isEmpty()) return ApiResult(true, TResult(false, "", emptyList()), "", "")

        val lr = OpenAiApi.translateLines(p, blocks.map { it.text }, history)
        if (!lr.ok) return ApiResult(false, null, lr.code, lr.error)

        val out = ArrayList<Block>()
        for (i in blocks.indices) {
            val t = (if (i < lr.lines.size) lr.lines[i] else "").trim()
            if (t.isNotEmpty()) out.add(Block(blocks[i].box, "", blocks[i].text, t))
        }
        val lang = when (p.ocrScript) {
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese (Simplified)"
            else -> ""
        }
        return ApiResult(true, TResult(out.isNotEmpty(), lang, out), "", "")
    }
}
