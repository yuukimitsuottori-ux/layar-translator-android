package id.layar.translator

import org.json.JSONArray
import org.json.JSONObject

class LinesResult(val ok: Boolean, val lines: List<String>, val code: String, val error: String)

/** Klien untuk API kompatibel OpenAI (POST {base}/chat/completions). */
object OpenAiApi {
    private class Chat(val text: String?, val err: ApiResult?)

    private fun endpoint(base: String): String {
        val b = base.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    private fun failChat(code: String, msg: String) = Chat(null, ApiResult(false, null, code, msg))

    private fun chat(p: Prefs, system: String?, user: String, maxTokens: Int, timeoutMs: Int): Chat {
        val base = p.oaiBase.trim()
        val key = p.oaiKey.trim()
        val model = p.oaiModel.trim()
        if (base.isEmpty()) return failChat("nokey", "Base URL penyedia belum diisi di pengaturan.")
        if (!base.startsWith("https://")) return failChat("bad", "Base URL harus diawali https://")
        if (model.isEmpty()) return failChat("model", "Nama model belum diisi di pengaturan.")

        val msgs = JSONArray()
        if (system != null) msgs.put(JSONObject().put("role", "system").put("content", system))
        msgs.put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject()
            .put("model", model)
            .put("messages", msgs)
            .put("temperature", 0.2)
            .put("max_tokens", maxTokens)

        val headers = HashMap<String, String>()
        if (key.isNotEmpty()) headers["authorization"] = "Bearer $key"
        val raw = Api.call(endpoint(base), headers, body.toString(), timeoutMs)
        if (raw.err != null) return Chat(null, raw.err)
        val json = raw.json ?: return failChat("server", "Balasan kosong dari penyedia.")

        val msg = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        val text = if (msg == null || msg.isNull("content")) "" else msg.optString("content", "")
        if (text.isBlank()) {
            val e = json.optJSONObject("error")?.optString("message", "") ?: ""
            return failChat("server", if (e.isNotEmpty()) "Penyedia membalas galat: " + e.take(200) else "Balasan kosong dari model.")
        }
        return Chat(text, null)
    }

    fun test(p: Prefs): ApiResult {
        val c = chat(p, null, "Reply with: OK", 16, 30000)
        if (c.err != null) return c.err
        return ApiResult(true, null, "", p.oaiModel.trim())
    }

    fun translateLines(p: Prefs, lines: List<String>, history: List<Pair<String, String>>): LinesResult {
        val c = chat(p, Prompts.ocrSystem(p), Prompts.ocrUser(p, lines, history), 3000, 90000)
        if (c.err != null) return LinesResult(false, emptyList(), c.err.code, c.err.error)
        val out = parseLines(c.text ?: "", lines.size)
            ?: return LinesResult(false, emptyList(), "parse", "Balasan model tidak bisa dibaca sebagai terjemahan. Coba model lain.")
        return LinesResult(true, out, "", "")
    }

    private fun parseLines(raw: String, n: Int): List<String>? {
        var t = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        t = t.replace(Regex("^```[a-zA-Z]*\\s*"), "").replace(Regex("\\s*```\$"), "").trim()

        val s = t.indexOf('[')
        val e = t.lastIndexOf(']')
        if (s >= 0 && e > s) {
            try {
                val arr = JSONArray(t.substring(s, e + 1))
                val res = ArrayList<String>()
                for (i in 0 until arr.length()) res.add(if (arr.isNull(i)) "" else arr.optString(i, ""))
                if (res.size >= n) return res.subList(0, n).toList()
                if (res.isNotEmpty()) {
                    while (res.size < n) res.add("")
                    return res
                }
            } catch (ex: Exception) {
                // lanjut ke cara cadangan
            }
        }
        val lines = t.lines().map { it.trim().replace(Regex("^\\d+[.):\\-]\\s*"), "") }.filter { it.isNotEmpty() }
        if (lines.size == n) return lines
        if (n == 1 && t.isNotBlank()) return listOf(t.trim().trim('"'))
        return null
    }
}
