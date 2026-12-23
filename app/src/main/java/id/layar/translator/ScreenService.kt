package id.layar.translator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class ScreenService : Service() {

    companion object {
        const val ACTION_START = "id.layar.translator.START"
        const val ACTION_STOP = "id.layar.translator.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "layar"

        @Volatile
        var running = false
    }

    private class Cap(val b64: String, val thumb: ByteArray, val bmp: Bitmap?)

    private lateinit var prefs: Prefs
    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val lock = Any()

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vdisplay: VirtualDisplay? = null
    private var held: Image? = null
    private var dispW = 0
    private var dispH = 0
    private var dispDpi = 0

    private var overlayView: OverlayView? = null
    private var overlayLp: WindowManager.LayoutParams? = null
    private var bubbleRoot: LinearLayout? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var menuView: LinearLayout? = null
    private var statusView: TextView? = null
    private var autoBtn: TextView? = null
    private var modeBtn: TextView? = null
    private var selectionView: SelectionView? = null

    private var started = false
    private var alive = false

    // status terjemahan
    private var region: Rect? = null
    private var auto = false
    private var busy = false
    private var selecting = false
    private var autoAfterSelect = false
    private var current: TResult? = null
    private var lastThumb: ByteArray? = null
    private var prevTick: ByteArray? = null
    private var unstable = 0
    private var sensBoost = 1.0
    private var errStreak = 0
    private var backoffUntil = 0L
    private var lastCall = 0L
    private var autoCalls = 0
    private val history = ArrayList<Pair<String, String>>()
    private val cache = LinkedHashMap<String, TResult>()
    private var hiddenBubble = false
    private var hiddenOverlay = false

    private val tickRunnable = Runnable { tick() }

    private val d: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * d).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (!started) begin(intent)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        main.postDelayed({ if (alive) onRotate() }, 350)
    }

    // ------------------------------------------------------------ mulai & henti

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Layar Translator", NotificationManager.IMPORTANCE_LOW))
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, ScreenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Layar Translator aktif")
            .setContentText("Ketuk bubble melayang untuk menerjemahkan")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openIntent)
            .addAction(0, "Berhenti", stopIntent)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun begin(intent: Intent) {
        started = true
        prefs = Prefs(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForegroundNow()

        if (!Settings.canDrawOverlays(this)) {
            toast("Izin tampil di atas aplikasi lain belum diberikan.")
            shutdown()
            return
        }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }
        if (data == null) {
            toast("Izin tangkap layar tidak valid. Coba mulai lagi.")
            shutdown()
            return
        }
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mpm.getMediaProjection(code, data)
            if (p == null) {
                toast("Gagal memulai tangkap layar.")
                shutdown()
                return
            }
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { shutdown() }
                }
            }, main)
            projection = p
            alive = true
            running = true
            setupDisplay()
            buildOverlay()
            buildBubble()
            restoreRegion()
            setStatus("Siap. Ketuk Terjemahkan, atau pilih area dulu.", Color.parseColor("#9AA3B8"))
        } catch (e: Exception) {
            toast("Gagal memulai: " + (e.message ?: e.javaClass.simpleName))
            shutdown()
        }
    }

    private fun shutdown() {
        cleanup()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // abaikan
        }
        stopSelf()
    }

    private fun cleanup() {
        if (!alive && projection == null && overlayView == null && bubbleRoot == null) {
            running = false
            return
        }
        alive = false
        running = false
        auto = false
        main.removeCallbacksAndMessages(null)
        removeView(selectionView)
        selectionView = null
        removeView(bubbleRoot)
        bubbleRoot = null
        removeView(overlayView)
        overlayView = null
        synchronized(lock) {
            try {
                held?.close()
            } catch (e: Exception) {
                // abaikan
            }
            held = null
        }
        try {
            vdisplay?.release()
        } catch (e: Exception) {
            // abaikan
        }
        vdisplay = null
        try {
            reader?.close()
        } catch (e: Exception) {
            // abaikan
        }
        reader = null
        try {
            projection?.stop()
        } catch (e: Exception) {
            // abaikan
        }
        projection = null
    }

    private fun removeView(v: View?) {
        if (v == null) return
        try {
            wm.removeView(v)
        } catch (e: Exception) {
            // sudah dilepas
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------ layar & tangkapan

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return dm
    }

    private fun setupDisplay() {
        val dm = realMetrics()
        val w = dm.widthPixels
        val h = dm.heightPixels
        if (reader != null && w == dispW && h == dispH) return
        dispW = w
        dispH = h
        dispDpi = dm.densityDpi
        synchronized(lock) {
            try {
                held?.close()
            } catch (e: Exception) {
                // abaikan
            }
            held = null
        }
        try {
            reader?.close()
        } catch (e: Exception) {
            // abaikan
        }
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img: Image? = try {
                rd.acquireLatestImage()
            } catch (e: Exception) {
                null
            }
            if (img != null) {
                synchronized(lock) {
                    try {
                        held?.close()
                    } catch (e: Exception) {
                        // abaikan
                    }
                    held = img
                }
            }
        }, main)
        reader = r
        val vd = vdisplay
        if (vd == null) {
            vdisplay = projection?.createVirtualDisplay(
                "layar", w, h, dispDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main
            )
        } else {
            vd.resize(w, h, dispDpi)
            vd.surface = r.surface
        }
    }

    private fun onRotate() {
        try {
            setupDisplay()
        } catch (e: Exception) {
            toast("Gagal menyesuaikan layar: " + (e.message ?: ""))
        }
        val lp = overlayLp
        val ov = overlayView
        if (lp != null && ov != null) {
            lp.width = dispW
            lp.height = dispH
            try {
                wm.updateViewLayout(ov, lp)
            } catch (e: Exception) {
                // abaikan
            }
        }
        val r = region
        if (r != null && (r.right > dispW || r.bottom > dispH)) {
            closeRegion()
        } else {
            render()
        }
    }

    private fun grabBitmap(r: Rect): Bitmap? {
        synchronized(lock) {
            val img = held ?: return null
            val plane = img.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val buf = plane.buffer
            buf.rewind()
            val fullW = rowStride / pixelStride
            val full = Bitmap.createBitmap(fullW, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(buf)
            val x = r.left.coerceIn(0, img.width - 8)
            val y = r.top.coerceIn(0, img.height - 8)
            val w = Math.min(r.width(), img.width - x)
            val h = Math.min(r.height(), img.height - y)
            if (w < 8 || h < 8) {
                full.recycle()
                return null
            }
            val out = Bitmap.createBitmap(full, x, y, w, h)
            if (out !== full) full.recycle()
            return out
        }
    }

    private fun process(src: Bitmap): Cap {
        val useVision = prefs.provider != "openai"
        var b64 = ""
        if (useVision) {
            val longest = Math.max(src.width, src.height)
            val scale: Float = if (longest > 1400) 1400f / longest
            else if (longest < 640) Math.min(2f, 640f / longest)
            else 1f
            val img: Bitmap = if (scale != 1f) {
                Bitmap.createScaledBitmap(
                    src,
                    Math.max(8, Math.round(src.width * scale)),
                    Math.max(8, Math.round(src.height * scale)),
                    true
                )
            } else src
            val out = ByteArrayOutputStream()
            img.compress(Bitmap.CompressFormat.JPEG, 90, out)
            b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        val th = Bitmap.createScaledBitmap(src, THUMB_W, THUMB_H, true)
        val px = IntArray(THUMB_W * THUMB_H)
        th.getPixels(px, 0, THUMB_W, 0, 0, THUMB_W, THUMB_H)
        val lum = ByteArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val l = (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
            lum[i] = l.toByte()
        }
        return Cap(b64, lum, if (useVision) null else src)
    }

    private fun needsHideOverlay(): Boolean {
        val r = region ?: return false
        val ov = overlayView ?: return false
        if (ov.visibility != View.VISIBLE) return false
        val cur = current
        if (prefs.display == "overlay" && cur != null && cur.blocks.any { it.box != null }) return true
        if (!ov.panelRect.isEmpty && Rect.intersects(ov.panelRect, r)) return true
        return false
    }

    private fun bubbleRect(): Rect? {
        val b = bubbleRoot ?: return null
        if (b.visibility != View.VISIBLE) return null
        val loc = IntArray(2)
        b.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + b.width, loc[1] + b.height)
    }

    private fun capture(cb: (Cap?) -> Unit) {
        val r = region
        if (r == null) {
            cb(null)
            return
        }
        val hideOv = needsHideOverlay()
        val br = bubbleRect()
        val hideBubble = br != null && Rect.intersects(br, r)
        val grab = Runnable {
            val bmp: Bitmap? = try {
                grabBitmap(r)
            } catch (e: Exception) {
                null
            }
            if (hiddenOverlay) {
                overlayView?.visibility = View.VISIBLE
                hiddenOverlay = false
            }
            if (hiddenBubble) {
                bubbleRoot?.visibility = View.VISIBLE
                hiddenBubble = false
            }
            if (bmp == null) {
                cb(null)
            } else {
                io.execute {
                    val cap: Cap? = try {
                        process(bmp)
                    } catch (e: Exception) {
                        null
                    }
                    main.post { if (alive) cb(cap) }
                }
            }
        }
        if (hideOv || hideBubble) {
            if (hideOv) {
                overlayView?.visibility = View.INVISIBLE
                hiddenOverlay = true
            }
            if (hideBubble) {
                bubbleRoot?.visibility = View.INVISIBLE
                hiddenBubble = true
            }
            main.postDelayed(grab, 170)
        } else {
            grab.run()
        }
    }

    // ------------------------------------------------------------ jendela overlay

    private fun overlayType(): Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun buildOverlay() {
        val v = OverlayView(this)
        val lp = WindowManager.LayoutParams(
            dispW, dispH, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, lp)
        overlayView = v
        overlayLp = lp
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = dp(radiusDp).toFloat()
        return g
    }

    private fun menuButton(label: String, onClick: () -> Unit): TextView {
        val t = TextView(this)
        t.text = label
        t.setTextColor(Color.WHITE)
        t.textSize = 14f
        t.gravity = Gravity.CENTER
        t.setPadding(dp(14), dp(10), dp(14), dp(10))
        t.background = rounded(Color.parseColor("#2B3042"), 10)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        t.layoutParams = lp
        t.setOnClickListener { onClick() }
        return t
    }

    private fun buildBubble() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        val head = TextView(this)
        head.text = "文"
        head.textSize = 22f
        head.gravity = Gravity.CENTER
        head.setTextColor(Color.WHITE)
        head.background = rounded(Color.parseColor("#E66475F5"), 28)
        head.layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))

        val menu = LinearLayout(this)
        menu.orientation = LinearLayout.VERTICAL
        menu.setPadding(dp(10), dp(8), dp(10), dp(12))
        menu.background = rounded(Color.parseColor("#F2101219"), 16)
        menu.visibility = View.GONE
        val mlp = LinearLayout.LayoutParams(dp(236), LinearLayout.LayoutParams.WRAP_CONTENT)
        mlp.topMargin = dp(6)
        menu.layoutParams = mlp

        val st = TextView(this)
        st.textSize = 12f
        st.setTextColor(Color.parseColor("#9AA3B8"))
        st.setPadding(dp(4), dp(2), dp(4), dp(2))
        menu.addView(st)

        menu.addView(menuButton("Terjemahkan") { translateNow() })
        val ab = menuButton("Auto: MATI") { toggleAuto() }
        menu.addView(ab)
        menu.addView(menuButton("Pilih area") { collapseMenu(); startSelection() })
        val mb = menuButton("") { toggleDisplay() }
        menu.addView(mb)
        menu.addView(menuButton("Salin terjemahan") { copyText() })
        menu.addView(menuButton("Sembunyikan hasil") { clearResult() })
        menu.addView(menuButton("Berhenti") { shutdown() })

        root.addView(head)
        root.addView(menu)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(8)
        lp.y = dp(140)

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        head.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true
                    if (moved) {
                        lp.x = Math.max(0, startX + dx.toInt())
                        lp.y = Math.max(0, startY + dy.toInt())
                        try {
                            wm.updateViewLayout(root, lp)
                        } catch (ex: Exception) {
                            // abaikan
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleMenu()
                    true
                }
                else -> false
            }
        }

        wm.addView(root, lp)
        bubbleRoot = root
        bubbleLp = lp
        menuView = menu
        statusView = st
        autoBtn = ab
        modeBtn = mb
        refreshButtons()
    }

    private fun toggleMenu() {
        val m = menuView ?: return
        m.visibility = if (m.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun collapseMenu() {
        menuView?.visibility = View.GONE
    }

    private fun refreshButtons() {
        autoBtn?.text = if (auto) "Auto: NYALA" else "Auto: MATI"
        autoBtn?.background = rounded(if (auto) Color.parseColor("#059669") else Color.parseColor("#2B3042"), 10)
        modeBtn?.text = if (prefs.display == "overlay") "Tampilan: Overlay" else "Tampilan: Panel"
    }

    private fun setStatus(text: String, color: Int) {
        statusView?.text = text
        statusView?.setTextColor(color)
    }

    private fun idleStatus() {
        if (auto) {
            setStatus("Auto aktif - memantau layar - " + autoCalls + "/" + prefs.maxAutoCalls + " panggilan", Color.parseColor("#34D399"))
        } else {
            setStatus("Siap. Ketuk Terjemahkan atau nyalakan Auto.", Color.parseColor("#9AA3B8"))
        }
    }

    private fun toggleDisplay() {
        prefs.display = if (prefs.display == "overlay") "panel" else "overlay"
        cache.clear()
        refreshButtons()
        render()
    }

    private fun copyText() {
        val c = current
        if (c == null || c.blocks.isEmpty()) {
            setStatus("Belum ada yang bisa disalin.", Color.parseColor("#FBBF24"))
            return
        }
        val sb = StringBuilder()
        for (b in c.blocks) {
            if (b.speaker.isNotEmpty()) sb.append(b.speaker).append(": ")
            sb.append(b.translation).append('\n')
        }
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("terjemahan", sb.toString().trim()))
        setStatus("Tersalin ke clipboard.", Color.parseColor("#34D399"))
    }

    private fun clearResult() {
        current = null
        render()
        setStatus("Hasil disembunyikan.", Color.parseColor("#9AA3B8"))
    }

    private fun render() {
        val ov = overlayView ?: return
        ov.region = region
        ov.blocks = current?.blocks ?: emptyList()
        ov.showOverlay = prefs.display == "overlay"
        ov.dark = prefs.darkTheme
        ov.fontSp = prefs.fontSp
        ov.showOriginal = prefs.showOriginal
        ov.auto = auto
        ov.busy = busy
        ov.invalidate()
        refreshButtons()
    }

    // ------------------------------------------------------------ area

    private fun startSelection() {
        if (selecting || !alive) return
        selecting = true
        bubbleRoot?.visibility = View.GONE
        overlayView?.visibility = View.INVISIBLE
        val v = SelectionView(this) { rect -> finishSelection(rect) }
        val lp = WindowManager.LayoutParams(
            dispW, dispH, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, lp)
        selectionView = v
    }

    private fun finishSelection(rect: Rect?) {
        removeView(selectionView)
        selectionView = null
        selecting = false
        bubbleRoot?.visibility = View.VISIBLE
        overlayView?.visibility = View.VISIBLE
        if (rect == null) {
            autoAfterSelect = false
            return
        }
        region = rect
        prefs.region = rect.left.toString() + "," + rect.top + "," + rect.right + "," + rect.bottom
        resetForNewRegion()
        render()
        if (autoAfterSelect) {
            autoAfterSelect = false
            if (!auto) startAuto()
        } else if (auto) {
            scheduleTick(0)
        } else {
            translateNow()
        }
    }

    private fun restoreRegion(): Boolean {
        val parts = prefs.region.split(",")
        if (parts.size != 4) return false
        val v = parts.mapNotNull { it.trim().toIntOrNull() }
        if (v.size != 4) return false
        val r = Rect(v[0], v[1], v[2], v[3])
        if (r.width() < 24 || r.height() < 24 || r.right > dispW || r.bottom > dispH || r.left < 0 || r.top < 0) return false
        region = r
        resetForNewRegion()
        render()
        return true
    }

    private fun resetForNewRegion() {
        cache.clear()
        history.clear()
        lastThumb = null
        prevTick = null
        unstable = 0
        current = null
        sensBoost = 1.0
    }

    private fun closeRegion() {
        stopAuto()
        region = null
        current = null
        render()
    }

    // ------------------------------------------------------------ terjemahan

    private fun translateNow() {
        if (!alive) return
        if (region == null) {
            collapseMenu()
            startSelection()
            return
        }
        if (busy) return
        busy = true
        sensBoost = 1.0
        render()
        capture { cap ->
            if (cap == null) {
                busy = false
                render()
                setStatus("Gagal menangkap layar. Coba lagi.", Color.parseColor("#F87171"))
            } else {
                dispatch(cap, true) {}
            }
        }
    }

    private fun dispatch(cap: Cap, force: Boolean, done: () -> Unit) {
        val key = thumbKey(cap.thumb)
        if (!force) {
            val c = cache[key]
            if (c != null) {
                lastThumb = cap.thumb
                busy = false
                showResult(c, 0.0, true)
                done()
                return
            }
        }
        busy = true
        render()
        setStatus("Menerjemahkan...", Color.parseColor("#FBBF24"))
        val hist: List<Pair<String, String>> =
            if (prefs.historyContext) history.takeLast(4).toList() else emptyList()
        val t0 = SystemClock.elapsedRealtime()
        io.execute {
            val r: ApiResult = try {
                Translator.run(prefs, cap.b64, cap.bmp, hist)
            } catch (e: Exception) {
                ApiResult(false, null, "unknown", "Galat tak terduga: " + (e.message ?: ""))
            }
            main.post {
                if (alive) {
                    onResult(r, cap, key, t0)
                    done()
                }
            }
        }
    }

    private fun onResult(r: ApiResult, cap: Cap, key: String, t0: Long) {
        busy = false
        val res = r.result
        if (!r.ok || res == null) {
            if (r.code == "refusal") lastThumb = cap.thumb
            render()
            handleErr(r)
            return
        }
        errStreak = 0
        lastCall = SystemClock.elapsedRealtime()
        if (auto) autoCalls++
        cache[key] = res
        if (cache.size > 80) {
            val first = cache.keys.iterator().next()
            cache.remove(first)
        }
        lastThumb = cap.thumb
        for (b in res.blocks) history.add(Pair(b.original, b.translation))
        while (history.size > 12) history.removeAt(0)
        val secs = (SystemClock.elapsedRealtime() - t0) / 1000.0
        val same = showResult(res, secs, false)
        if (auto) sensBoost = if (same) Math.min(3.0, sensBoost * 1.5) else 1.0
    }

    private fun showResult(res: TResult, secs: Double, cached: Boolean): Boolean {
        val same = current != null && current!!.sig == res.sig
        current = res
        render()
        val green = Color.parseColor("#34D399")
        if (!res.hasText) {
            setStatus("Tidak ada teks terdeteksi" + (if (auto) " - Auto terus memantau." else "."), Color.parseColor("#9AA3B8"))
        } else if (auto) {
            idleStatus()
        } else {
            var s = if (cached) "Dari cache" else "Selesai"
            if (res.lang.isNotEmpty()) {
                s += " - " + (LANG_ID[res.lang] ?: res.lang) + " ke " + (LANG_ID[prefs.targetLang] ?: prefs.targetLang)
            }
            if (secs > 0) s += " - " + String.format("%.1f", secs) + " dtk"
            setStatus(s, green)
        }
        return same
    }

    private fun handleErr(r: ApiResult) {
        val red = Color.parseColor("#F87171")
        when (r.code) {
            "nokey", "auth", "billing", "model", "bad" -> {
                if (auto) stopAuto()
                setStatus(r.error, red)
                toast(r.error)
            }
            "rate" -> {
                backoffUntil = SystemClock.elapsedRealtime() + 6000
                setStatus(r.error, Color.parseColor("#FBBF24"))
            }
            else -> {
                errStreak++
                setStatus(if (r.error.isNotEmpty()) r.error else "Terjadi kesalahan.", red)
                if (auto && errStreak >= 4) {
                    stopAuto()
                    setStatus(r.error + " Auto dimatikan setelah beberapa kali gagal.", red)
                }
            }
        }
    }

    // ------------------------------------------------------------ auto

    private fun toggleAuto() {
        if (auto) {
            stopAuto()
            return
        }
        if (region == null) {
            autoAfterSelect = true
            collapseMenu()
            startSelection()
            return
        }
        startAuto()
    }

    private fun startAuto() {
        auto = true
        autoCalls = 0
        errStreak = 0
        sensBoost = 1.0
        prevTick = null
        unstable = 0
        render()
        idleStatus()
        scheduleTick(0)
    }

    private fun stopAuto() {
        auto = false
        main.removeCallbacks(tickRunnable)
        render()
        idleStatus()
    }

    private fun scheduleTick(ms: Long) {
        main.removeCallbacks(tickRunnable)
        if (auto && alive) main.postDelayed(tickRunnable, ms)
    }

    private fun tick() {
        if (!auto || !alive) return
        val next = Math.max(700, prefs.autoInterval).toLong()
        if (busy || selecting || region == null || SystemClock.elapsedRealtime() < backoffUntil) {
            scheduleTick(next)
            return
        }
        busy = true
        capture { cap ->
            if (!auto) {
                busy = false
            } else if (cap == null) {
                busy = false
                errStreak++
                if (errStreak >= 4) {
                    stopAuto()
                    setStatus("Gagal menangkap layar berulang kali. Auto dimatikan.", Color.parseColor("#F87171"))
                } else {
                    scheduleTick(next)
                }
            } else {
                decide(cap, next)
            }
        }
    }

    private fun decide(cap: Cap, next: Long) {
        val sens = sensValue(prefs.sensitivity) * sensBoost
        val last = lastThumb
        val first = last == null
        val changed = first || diffFrac(last, cap.thumb) > sens
        if (!changed) {
            unstable = 0
            prevTick = cap.thumb
            errStreak = 0
            busy = false
            scheduleTick(next)
            return
        }
        val pt = prevTick
        val settled = pt != null && diffFrac(pt, cap.thumb) <= sens * 0.5
        prevTick = cap.thumb
        unstable++
        val forced = unstable >= 5 && SystemClock.elapsedRealtime() - lastCall > 8000
        if (!(first || settled || forced)) {
            busy = false
            scheduleTick(next)
            return
        }
        if (autoCalls >= prefs.maxAutoCalls) {
            busy = false
            stopAuto()
            setStatus("Batas Auto tercapai (" + autoCalls + " panggilan). Nyalakan Auto lagi untuk lanjut.", Color.parseColor("#FBBF24"))
            return
        }
        unstable = 0
        dispatch(cap, false) { scheduleTick(next) }
    }
}
