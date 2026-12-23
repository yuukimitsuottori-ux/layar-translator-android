package id.layar.translator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private companion object {
        const val REQ_CAPTURE = 101
        const val REQ_NOTIF = 102

        // id -> (label, base URL, model)
        val GATEWAY_PRESETS: List<Triple<String, String, String>> = listOf(
            Triple("custom", "", ""),
            Triple("zrouter", "https://api.zrouter.dev/v1", "subq-savant-1.4:free"),
            Triple("binzu-luna", "https://ai.binzu.us.ci/v1", "gpt-6-luna"),
            Triple("binzu-ds", "https://ai.binzu.us.ci/v1", "deepseek-v4-1-flash-uncensored")
        )
        val GATEWAY_LABELS: List<Pair<String, String>> = listOf(
            "custom" to "Kustom (isi sendiri)",
            "zrouter" to "zrouter - subq-savant-1.4:free",
            "binzu-luna" to "binzu - gpt-6-luna",
            "binzu-ds" to "binzu - deepseek-v4-1-flash-uncensored"
        )
    }

    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private lateinit var parent: LinearLayout
    private lateinit var startBtn: Button
    private var claudeBox: LinearLayout? = null
    private var oaiBox: LinearLayout? = null
    private var claudeMsg: TextView? = null
    private var oaiMsg: TextView? = null
    private var oaiBaseField: EditText? = null
    private var oaiModelField: EditText? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#0F111A"))
        scroll.isFillViewport = true
        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(18), dp(28), dp(18), dp(28))
        scroll.addView(content)
        setContentView(scroll)
        parent = content

        title("Layar Translator AI")
        note("Terjemahkan teks di layar apa pun (game, visual novel, komik, video). Tombol melayang muncul di atas aplikasi lain.")

        startBtn = Button(this)
        startBtn.setTextColor(Color.WHITE)
        startBtn.textSize = 16f
        startBtn.background = round(Color.parseColor("#6475F5"), 14)
        startBtn.setOnClickListener { onStartClicked() }
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54))
        slp.topMargin = dp(14)
        startBtn.layoutParams = slp
        content.addView(startBtn)
        note("Saat Android bertanya apa yang dibagikan, pilih \"Seluruh layar\" agar bisa membaca aplikasi lain.")

        section("Penyedia terjemahan")
        spinner(
            listOf(
                "claude" to "Claude - membaca gambar langsung (paling akurat)",
                "openai" to "Kompatibel OpenAI - OCR di HP + model teks (bisa gratis)"
            ),
            prefs.provider
        ) {
            prefs.provider = it
            updateProviderUi()
        }

        // ---- kotak Claude
        claudeBox = newBox()
        parent = claudeBox!!
        section("API key Claude")
        val key = field("sk-ant-...", prefs.apiKey, true) { prefs.apiKey = it }
        addKeyButtons(key) { testKey(claudeMsg) }
        claudeMsg = hintView("Buat key di console.anthropic.com (perlu saldo kredit). Key hanya disimpan di HP ini dan dikirim ke api.anthropic.com.")
        label("Model")
        spinner(MODELS, prefs.model) { prefs.model = it }
        label("Nama model kustom (jika memilih Kustom)")
        field("claude-...", prefs.customModel, false) { prefs.customModel = it }
        label("Dari bahasa")
        spinner(listOf("auto" to "Deteksi otomatis") + LANGS, prefs.sourceLang) { prefs.sourceLang = it }
        parent = content

        // ---- kotak OpenAI-compatible
        oaiBox = newBox()
        parent = oaiBox!!
        section("Penyedia kompatibel OpenAI")
        note("Teks di layar dibaca di HP (OCR, offline). Hanya teks hasil OCR yang dikirim ke penyedia, bukan gambar layarmu.")
        label("Isi cepat")
        spinner(GATEWAY_LABELS, "custom") { id ->
            val p = GATEWAY_PRESETS.firstOrNull { it.first == id }
            if (p != null && p.first != "custom") {
                oaiBaseField?.setText(p.second)
                oaiModelField?.setText(p.third)
            }
        }
        label("Base URL (harus https)")
        oaiBaseField = field("https://.../v1", prefs.oaiBase, false) { prefs.oaiBase = it }
        label("API key")
        val oKey = field("kunci dari penyedia", prefs.oaiKey, true) { prefs.oaiKey = it }
        addKeyButtons(oKey) { testKey(oaiMsg) }
        oaiMsg = hintView("Tes ini mengirim satu pesan pendek ke penyedia untuk memastikan Base URL, key, dan model benar.")
        label("Nama model")
        oaiModelField = field("nama model", prefs.oaiModel, false) { prefs.oaiModel = it }
        label("Bahasa teks di layar (untuk OCR)")
        spinner(OCR_SCRIPTS, prefs.ocrScript) { prefs.ocrScript = it }
        note("Penyedia gratis pihak ketiga bisa berhenti atau berubah sewaktu-waktu, dan kamu tidak tahu siapa yang mengelola servernya. Jangan terjemahkan layar yang berisi data pribadi.")
        parent = content

        section("Terjemahan")
        label("Mode")
        spinner(PRESET_LIST, prefs.preset) { prefs.preset = it }
        label("Ke bahasa")
        spinner(LANGS, prefs.targetLang) { prefs.targetLang = it }
        label("Gaya bahasa")
        spinner(TONE_LIST, prefs.tone) { prefs.tone = it }
        label("Glosarium (satu baris: asli = terjemahan)")
        multiline("Maou = Raja Iblis", prefs.glossary, 3) { prefs.glossary = it }
        label("Instruksi tambahan (opsional)")
        multiline("Contoh: tokoh utama bicara kasar", prefs.extra, 2) { prefs.extra = it }
        check("Ingat kalimat sebelumnya (nama dan nada konsisten)", prefs.historyContext) { prefs.historyContext = it }
        check("Terjemahkan efek suara manga (hanya mode Claude)", prefs.translateSfx) { prefs.translateSfx = it }

        section("Tampilan")
        label("Cara menampilkan")
        spinner(DISPLAY_LIST, prefs.display) { prefs.display = it }
        label("Tema")
        spinner(listOf("dark" to "Gelap", "light" to "Terang"), if (prefs.darkTheme) "dark" else "light") {
            prefs.darkTheme = (it == "dark")
        }
        label("Ukuran huruf (sp)")
        number(prefs.fontSp) { prefs.fontSp = it }
        check("Tampilkan teks asli di panel", prefs.showOriginal) { prefs.showOriginal = it }

        section("Auto-translate")
        label("Interval pengecekan (ms, minimum 700)")
        number(prefs.autoInterval) { prefs.autoInterval = it }
        label("Kepekaan deteksi perubahan")
        spinner(SENS_LIST, prefs.sensitivity) { prefs.sensitivity = it }
        label("Batas panggilan per sesi Auto")
        number(prefs.maxAutoCalls) { prefs.maxAutoCalls = it }
        note("Auto hanya memanggil API saat teks berubah dan sudah selesai muncul. Batas di atas menghentikan Auto otomatis agar biaya tidak membengkak.")
        note("Mode overlay berkedip singkat saat Auto memeriksa layar. Mode panel tidak.")

        updateProviderUi()
        refreshStartButton()
    }

    override fun onResume() {
        super.onResume()
        refreshStartButton()
    }

    private fun updateProviderUi() {
        val openai = prefs.provider == "openai"
        claudeBox?.visibility = if (openai) View.GONE else View.VISIBLE
        oaiBox?.visibility = if (openai) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------ mulai / berhenti

    private fun refreshStartButton() {
        startBtn.text = if (ScreenService.running) "Berhenti" else "Mulai"
    }

    private fun onStartClicked() {
        if (ScreenService.running) {
            startService(Intent(this, ScreenService::class.java).setAction(ScreenService.ACTION_STOP))
            main.postDelayed({ refreshStartButton() }, 400)
            return
        }
        if (prefs.provider == "openai") {
            if (prefs.oaiBase.isEmpty() || prefs.oaiModel.isEmpty()) {
                Toast.makeText(this, "Isi Base URL dan nama model penyedia dulu.", Toast.LENGTH_LONG).show()
                return
            }
        } else if (prefs.apiKey.isEmpty()) {
            Toast.makeText(this, "Isi API key Claude dulu.", Toast.LENGTH_LONG).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Aktifkan \"Tampilkan di atas aplikasi lain\" untuk Layar Translator, lalu kembali dan tekan Mulai.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        requestCapture()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) requestCapture() // lanjut walau notifikasi ditolak
    }

    private fun requestCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Izin tangkap layar dibatalkan.", Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, ScreenService::class.java)
        i.action = ScreenService.ACTION_START
        i.putExtra(ScreenService.EXTRA_CODE, resultCode)
        i.putExtra(ScreenService.EXTRA_DATA, data)
        startForegroundService(i)
        Toast.makeText(this, "Aktif. Buka game/komik, lalu ketuk tombol melayang.", Toast.LENGTH_LONG).show()
        main.postDelayed({
            refreshStartButton()
            moveTaskToBack(true)
        }, 500)
    }

    private fun testKey(msgView: TextView?) {
        val mv = msgView ?: return
        mv.setTextColor(Color.parseColor("#9AA3B8"))
        mv.text = "Menguji..."
        io.execute {
            val r = try {
                Api.testKey(prefs)
            } catch (e: Exception) {
                ApiResult(false, null, "unknown", e.message ?: "Gagal.")
            }
            main.post {
                if (r.ok) {
                    val model = if (prefs.provider == "openai") prefs.oaiModel else Api.resolveModel(prefs)
                    mv.setTextColor(Color.parseColor("#34D399"))
                    mv.text = "Berhasil. Koneksi dan model " + model + " bisa dipakai."
                } else {
                    mv.setTextColor(Color.parseColor("#F87171"))
                    mv.text = r.error
                }
            }
        }
    }

    // ------------------------------------------------------------ pembangun UI

    private fun round(color: Int, r: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(r).toFloat()
        return g
    }

    private fun newBox(): LinearLayout {
        val b = LinearLayout(this)
        b.orientation = LinearLayout.VERTICAL
        content.addView(b)
        return b
    }

    private fun title(t: String) {
        val v = TextView(this)
        v.text = t
        v.textSize = 24f
        v.setTextColor(Color.WHITE)
        v.setTypeface(v.typeface, android.graphics.Typeface.BOLD)
        parent.addView(v)
    }

    private fun note(t: String) {
        val v = TextView(this)
        v.text = t
        v.textSize = 13f
        v.setTextColor(Color.parseColor("#9AA3B8"))
        v.setPadding(0, dp(6), 0, dp(2))
        parent.addView(v)
    }

    private fun hintView(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = 12f
        v.setTextColor(Color.parseColor("#9AA3B8"))
        v.setPadding(0, dp(4), 0, dp(2))
        parent.addView(v)
        return v
    }

    private fun section(t: String) {
        val v = TextView(this)
        v.text = t
        v.textSize = 16f
        v.setTextColor(Color.parseColor("#8B98FF"))
        v.setTypeface(v.typeface, android.graphics.Typeface.BOLD)
        v.setPadding(0, dp(26), 0, dp(4))
        parent.addView(v)
    }

    private fun label(t: String) {
        val v = TextView(this)
        v.text = t
        v.textSize = 13f
        v.setTextColor(Color.WHITE)
        v.setPadding(0, dp(12), 0, dp(2))
        parent.addView(v)
    }

    private fun watch(e: EditText, onChange: (String) -> Unit) {
        e.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onChange(s?.toString() ?: "")
            }
        })
    }

    private fun field(hint: String, value: String, secret: Boolean, onChange: (String) -> Unit): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextColor(Color.WHITE)
        e.setHintTextColor(Color.parseColor("#5D667C"))
        e.isSingleLine = true
        e.inputType = InputType.TYPE_CLASS_TEXT or
            (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL)
        watch(e, onChange)
        parent.addView(e)
        return e
    }

    private fun addKeyButtons(key: EditText, onTest: () -> Unit) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val show = smallButton("Lihat") {
            val hidden = (key.inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0
            key.inputType = InputType.TYPE_CLASS_TEXT or
                (if (hidden) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD)
            key.setSelection(key.text.length)
        }
        val test = smallButton("Tes koneksi") { onTest() }
        row.addView(show)
        row.addView(test)
        parent.addView(row)
    }

    private fun multiline(hint: String, value: String, lines: Int, onChange: (String) -> Unit) {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextColor(Color.WHITE)
        e.setHintTextColor(Color.parseColor("#5D667C"))
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        e.minLines = lines
        e.gravity = Gravity.TOP or Gravity.START
        watch(e, onChange)
        parent.addView(e)
    }

    private fun number(value: Int, onChange: (Int) -> Unit) {
        val e = EditText(this)
        e.setText(value.toString())
        e.setTextColor(Color.WHITE)
        e.inputType = InputType.TYPE_CLASS_NUMBER
        e.isSingleLine = true
        watch(e) { s ->
            val n = s.toIntOrNull()
            if (n != null) onChange(n)
        }
        parent.addView(e)
    }

    private fun check(text: String, value: Boolean, onChange: (Boolean) -> Unit) {
        val c = CheckBox(this)
        c.text = text
        c.setTextColor(Color.WHITE)
        c.isChecked = value
        c.setOnCheckedChangeListener { _, b -> onChange(b) }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8)
        c.layoutParams = lp
        parent.addView(c)
    }

    private fun smallButton(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.setTextColor(Color.WHITE)
        b.background = round(Color.parseColor("#2B3042"), 10)
        val lp = LinearLayout.LayoutParams(0, dp(44), 1f)
        lp.topMargin = dp(8)
        lp.marginEnd = dp(8)
        b.layoutParams = lp
        b.setOnClickListener { onClick() }
        return b
    }

    private fun spinner(items: List<Pair<String, String>>, current: String, onSelect: (String) -> Unit) {
        val sp = Spinner(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items.map { it.second })
        sp.adapter = adapter
        val idx = items.indexOfFirst { it.first == current }
        sp.setSelection(if (idx >= 0) idx else 0)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onSelect(items[position].first)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        this.parent.addView(sp)
    }
}
