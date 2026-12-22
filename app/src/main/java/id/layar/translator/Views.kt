package id.layar.translator

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View

private const val COL_ACC = 0xFF8B98FF.toInt()
private const val COL_OK = 0xFF34D399.toInt()
private const val COL_WARN = 0xFFFBBF24.toInt()

private fun makeLayout(
    text: String,
    sizePx: Float,
    widthPx: Int,
    color: Int,
    bold: Boolean,
    align: Layout.Alignment
): StaticLayout {
    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    tp.textSize = sizePx
    tp.color = color
    tp.typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.DEFAULT
    val w = if (widthPx < 10) 10 else widthPx
    return StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
        .setAlignment(align)
        .setLineSpacing(0f, 1.1f)
        .build()
}

/**
 * Jendela transparan seukuran layar (tembus sentuhan): bingkai area, terjemahan overlay,
 * dan kartu panel terjemahan.
 */
class OverlayView(ctx: Context) : View(ctx) {
    var region: Rect? = null
    var blocks: List<Block> = emptyList()
    var showOverlay = true
    var dark = true
    var fontSp = 16
    var showOriginal = false
    var auto = false
    var busy = false
    val panelRect = Rect()

    private val d = ctx.resources.displayMetrics.density
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        framePaint.style = Paint.Style.STROKE
        framePaint.strokeWidth = 2f * d
        fill.style = Paint.Style.FILL
        stroke.style = Paint.Style.STROKE
        stroke.strokeWidth = 1f * d
    }

    private fun fit(text: String, w: Float, h: Float, fg: Int): Pair<StaticLayout, Float> {
        val minSize = 9f * d
        val maxSize = Math.max(minSize, Math.min((fontSp + 4) * d, h * 0.85f))
        var size = maxSize
        val innerW = (w - 12f * d).toInt()
        while (size >= minSize) {
            val l = makeLayout(text, size, innerW, fg, true, Layout.Alignment.ALIGN_CENTER)
            if (l.height <= h - 6f * d) return Pair(l, h)
            size -= d
        }
        val l = makeLayout(text, minSize, innerW, fg, true, Layout.Alignment.ALIGN_CENTER)
        return Pair(l, Math.max(h, l.height + 8f * d))
    }

    private fun drawBox(c: Canvas, r: Rect, b: Block, bg: Int, fg: Int) {
        val box = b.box ?: return
        val pad = 4f * d
        var bw = (box[2] - box[0]) / 1000f * r.width() + pad * 2
        val bh = Math.max(18f * d, (box[3] - box[1]) / 1000f * r.height() + pad * 2)
        var bx = r.left + box[0] / 1000f * r.width() - pad
        val by = r.top + box[1] / 1000f * r.height() - pad
        val minW = 90f * d
        if (bw < minW) {
            bx -= (minW - bw) / 2f
            bw = minW
        }
        if (bx < 0f) bx = 0f
        if (bx + bw > width) bx = Math.max(0f, width - bw)
        val fitted = fit(b.translation, bw, bh, fg)
        val layout = fitted.first
        val boxH = fitted.second
        fill.color = bg
        c.drawRoundRect(RectF(bx, by, bx + bw, by + boxH), 6f * d, 6f * d, fill)
        c.save()
        c.translate(bx + 6f * d, by + (boxH - layout.height) / 2f)
        layout.draw(c)
        c.restore()
    }

    private fun drawPanel(c: Canvas, r: Rect, list: List<Block>, bg: Int, fg: Int, mut: Int, acc: Int, line: Int) {
        val sw = width
        val sh = height
        val pw = Math.min(Math.max(r.width().toFloat(), 300f * d), sw - 16f * d).toInt()
        val inner = pw - (28f * d).toInt()
        val maxH = sh * 0.4f
        val items = ArrayList<StaticLayout>()
        var total = 16f * d
        var truncated = false
        for (b in list) {
            val parts = ArrayList<StaticLayout>()
            if (b.speaker.isNotEmpty()) {
                parts.add(makeLayout(b.speaker.uppercase(), 11f * d, inner, acc, true, Layout.Alignment.ALIGN_NORMAL))
            }
            parts.add(makeLayout(b.translation, fontSp * d, inner, fg, false, Layout.Alignment.ALIGN_NORMAL))
            if (showOriginal && b.original.isNotEmpty()) {
                parts.add(makeLayout(b.original, 12f * d, inner, mut, false, Layout.Alignment.ALIGN_NORMAL))
            }
            var h = 8f * d
            for (p in parts) h += p.height
            if (total + h > maxH && items.isNotEmpty()) {
                truncated = true
                break
            }
            items.addAll(parts)
            total += h
        }
        val ph = total.toInt()
        var px = r.centerX() - pw / 2
        if (px < 8f * d) px = (8f * d).toInt()
        if (px + pw > sw - 8f * d) px = (sw - 8f * d - pw).toInt()
        val gap = (10f * d).toInt()
        val py: Int = if (r.bottom + gap + ph <= sh - 8f * d) r.bottom + gap
        else if (r.top - gap - ph >= 8f * d) r.top - gap - ph
        else (sh - ph - 8f * d).toInt()
        panelRect.set(px, py, px + pw, py + ph)

        fill.color = bg
        val rr = RectF(px.toFloat(), py.toFloat(), (px + pw).toFloat(), (py + ph).toFloat())
        c.drawRoundRect(rr, 14f * d, 14f * d, fill)
        stroke.color = line
        c.drawRoundRect(rr, 14f * d, 14f * d, stroke)
        var y = py + 8f * d
        for (l in items) {
            c.save()
            c.translate(px + 14f * d, y)
            l.draw(c)
            c.restore()
            y += l.height
            // jarak antar blok kecil ditambahkan secara kasar setelah baris terjemahan
            y += 2f * d
        }
        if (truncated) {
            val l = makeLayout("...", 14f * d, inner, mut, true, Layout.Alignment.ALIGN_NORMAL)
            c.save()
            c.translate(px + 14f * d, Math.min(y, py + ph - l.height - 2f * d))
            l.draw(c)
            c.restore()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = region ?: return
        panelRect.setEmpty()
        val col = if (busy) COL_WARN else if (auto) COL_OK else COL_ACC
        framePaint.color = col
        framePaint.pathEffect = if (auto) null else DashPathEffect(floatArrayOf(10f * d, 7f * d), 0f)
        val fr = RectF(r)
        fr.inset(-3f * d, -3f * d)
        canvas.drawRoundRect(fr, 6f * d, 6f * d, framePaint)

        val bg = if (dark) 0xF2101219.toInt() else 0xF5FFFFFF.toInt()
        val fg = if (dark) 0xFFFFFFFF.toInt() else 0xFF12151F.toInt()
        val mut = if (dark) 0xFF9AA3B8.toInt() else 0xFF5D667C.toInt()
        val acc = if (dark) COL_ACC else 0xFF4F5EE0.toInt()
        val line = if (dark) 0x33FFFFFF else 0x33141828

        if (blocks.isEmpty()) return
        val panelBlocks: List<Block>
        if (showOverlay) {
            for (b in blocks) if (b.box != null) drawBox(canvas, r, b, bg, fg)
            panelBlocks = blocks.filter { it.box == null }
        } else {
            panelBlocks = blocks
        }
        if (panelBlocks.isNotEmpty()) drawPanel(canvas, r, panelBlocks, bg, fg, mut, acc, line)
    }
}

/** Jendela pemilih area: seret untuk memilih, atau tombol "Seluruh layar" / "Batal". */
class SelectionView(ctx: Context, private val onDone: (Rect?) -> Unit) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val dim = Paint()
    private val rectPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var ax = 0f
    private var ay = 0f
    private var bx = 0f
    private var by = 0f
    private var dragging = false
    private var downOn = 0 // 0 = tidak, 1 = seluruh layar, 2 = batal
    private val fullBtn = RectF()
    private val cancelBtn = RectF()

    init {
        dim.color = 0x99060810.toInt()
        rectPaint.style = Paint.Style.STROKE
        rectPaint.strokeWidth = 2f * d
        rectPaint.color = COL_ACC
        textPaint.color = 0xFFFFFFFF.toInt()
        textPaint.textSize = 14f * d
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun sel(): RectF = RectF(Math.min(ax, bx), Math.min(ay, by), Math.max(ax, bx), Math.max(ay, by))

    private fun layoutButtons() {
        val top = 56f * d
        val h = 40f * d
        val w1 = 150f * d
        val w2 = 100f * d
        val gap = 12f * d
        val startX = (width - (w1 + w2 + gap)) / 2f
        fullBtn.set(startX, top, startX + w1, top + h)
        cancelBtn.set(startX + w1 + gap, top, startX + w1 + gap + w2, top + h)
    }

    private fun drawPill(c: Canvas, r: RectF, label: String, color: Int) {
        pillPaint.color = color
        c.drawRoundRect(r, r.height() / 2f, r.height() / 2f, pillPaint)
        val tw = textPaint.measureText(label)
        c.drawText(label, r.centerX() - tw / 2f, r.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (dragging) {
            val s = sel()
            c.drawRect(0f, 0f, w, s.top, dim)
            c.drawRect(0f, s.bottom, w, h, dim)
            c.drawRect(0f, s.top, s.left, s.bottom, dim)
            c.drawRect(s.right, s.top, w, s.bottom, dim)
            c.drawRect(s, rectPaint)
            val label = Math.round(s.width()).toString() + " x " + Math.round(s.height()).toString()
            val tw = textPaint.measureText(label)
            val ly = Math.max(s.top - 8f * d, 24f * d)
            pillPaint.color = 0xFF6475F5.toInt()
            c.drawRoundRect(RectF(s.left, ly - 18f * d, s.left + tw + 16f * d, ly + 6f * d), 8f * d, 8f * d, pillPaint)
            c.drawText(label, s.left + 8f * d, ly, textPaint)
        } else {
            c.drawRect(0f, 0f, w, h, dim)
            layoutButtons()
            val hint = "Seret untuk memilih area teks"
            val tw = textPaint.measureText(hint)
            c.drawText(hint, (w - tw) / 2f, 40f * d, textPaint)
            drawPill(c, fullBtn, "Seluruh layar", 0xFF6475F5.toInt())
            drawPill(c, cancelBtn, "Batal", 0xFF3A3F52.toInt())
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                layoutButtons()
                downOn = if (fullBtn.contains(e.x, e.y)) 1 else if (cancelBtn.contains(e.x, e.y)) 2 else 0
                if (downOn == 0) {
                    ax = e.x
                    ay = e.y
                    bx = e.x
                    by = e.y
                    dragging = true
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    bx = e.x
                    by = e.y
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (downOn == 1 && fullBtn.contains(e.x, e.y)) {
                    onDone(Rect(0, 0, width, height))
                } else if (downOn == 2 && cancelBtn.contains(e.x, e.y)) {
                    onDone(null)
                } else if (dragging) {
                    bx = e.x
                    by = e.y
                    val s = sel()
                    dragging = false
                    if (s.width() >= 24f * d && s.height() >= 24f * d) {
                        val r = Rect(
                            Math.max(0, s.left.toInt()),
                            Math.max(0, s.top.toInt()),
                            Math.min(width, s.right.toInt()),
                            Math.min(height, s.bottom.toInt())
                        )
                        onDone(r)
                    }
                }
                downOn = 0
                dragging = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                downOn = 0
                dragging = false
                invalidate()
            }
        }
        return true
    }
}
