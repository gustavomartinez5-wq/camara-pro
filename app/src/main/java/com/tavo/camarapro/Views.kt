package com.tavo.camarapro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

/** Vista previa con proporción 9:16 (video 16:9 con el teléfono vertical). */
class AutoFitTextureView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    TextureView(ctx, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w * 16 / 9)
    }
}

/** La rueda deslizable con marcas, estilo modo Pro. */
class RulerView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var labels: List<String> = emptyList()
    private var labelEvery = 3
    var index = 0
        private set
    var dragging = false
        private set
    var rulerEnabled = true
        set(v) {
            field = v
            alpha = if (v) 1f else 0.35f
        }
    var onChange: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val spacing = 14 * d
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 1.5f * d
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MUTED
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x0DFFFFFF }
    private var downX = 0f
    private var startIndex = 0

    fun setData(l: List<String>, i: Int, every: Int) {
        labels = l
        labelEvery = every.coerceAtLeast(1)
        index = i.coerceIn(0, (l.size - 1).coerceAtLeast(0))
        invalidate()
    }

    fun setIndexSilently(i: Int) {
        if (!dragging) {
            index = i.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = 12 * d
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, bg)
        val cx = width / 2f
        for (i in labels.indices) {
            val x = cx + (i - index) * spacing
            if (x < -60 || x > width + 60) continue
            val major = i % labelEvery == 0
            tick.alpha = if (major) 180 else 90
            canvas.drawLine(x, 6 * d, x, (if (major) 22 else 14) * d, tick)
            if (major) {
                text.color = if (i == index) Color.WHITE else MUTED
                canvas.drawText(labels[i], x, 44 * d, text)
            }
        }
        canvas.drawRoundRect(cx - 1.5f * d, 2 * d, cx + 1.5f * d, 30 * d, 2 * d, 2 * d, mark)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!rulerEnabled || labels.isEmpty()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x
                startIndex = index
                dragging = true
            }
            MotionEvent.ACTION_MOVE -> {
                val n = (startIndex + ((downX - e.x) / spacing).roundToInt()).coerceIn(0, labels.size - 1)
                if (n != index) {
                    index = n
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onChange?.invoke(n)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                dragging = false
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

/** Histograma de luminancia. */
class HistogramView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var bins = IntArray(64)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xBFF5F5F4.toInt() }
    private val path = Path()

    fun setBins(b: IntArray) {
        bins = b
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val max = (bins.maxOrNull() ?: 0).coerceAtLeast(1)
        val pad = 6 * resources.displayMetrics.density
        val w = width - 2 * pad
        val h = height - 2 * pad
        path.reset()
        path.moveTo(pad, pad + h)
        for (i in bins.indices) {
            val x = pad + w * i / (bins.size - 1)
            val y = pad + h - h * (bins[i].toFloat() / max)
            path.lineTo(x, y)
        }
        path.lineTo(pad + w, pad + h)
        path.close()
        canvas.drawPath(path, fill)
    }
}

/** Cuadrícula y zebras encima de la vista previa. */
class OverlayView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var grid = true
        set(v) {
            field = v
            invalidate()
        }
    private var hot: BooleanArray? = null
    private var mw = 0
    private var mh = 0
    private val line = Paint().apply {
        color = 0x24FFFFFF
        strokeWidth = resources.displayMetrics.density
    }
    private val zebra: Paint

    init {
        val s = 12
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3FFFFFF.toInt()
            strokeWidth = 3f
        }
        val f = s.toFloat()
        c.drawLine(0f, f, f, 0f, p)
        c.drawLine(-f / 2, f / 2, f / 2, -f / 2, p)
        c.drawLine(f / 2, f * 1.5f, f * 1.5f, f / 2, p)
        zebra = Paint().apply { shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    }

    fun setZebra(mask: BooleanArray?, w: Int, h: Int) {
        hot = mask
        mw = w
        mh = h
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val m = hot
        if (m != null && mw > 0 && mh > 0 && m.size >= mw * mh) {
            val cw = width.toFloat() / mw
            val ch = height.toFloat() / mh
            for (y in 0 until mh) {
                var x = 0
                while (x < mw) {
                    if (m[y * mw + x]) {
                        val start = x
                        while (x < mw && m[y * mw + x]) x++
                        canvas.drawRect(start * cw, y * ch, x * cw, (y + 1) * ch, zebra)
                    } else {
                        x++
                    }
                }
            }
        }
        if (grid) {
            for (i in 1..2) {
                val x = width * i / 3f
                canvas.drawLine(x, 0f, x, height.toFloat(), line)
                val y = height * i / 3f
                canvas.drawLine(0f, y, width.toFloat(), y, line)
            }
        }
    }
}

/** Medidor de audio de dos barras. */
class AudioMeterView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var level = 0f
        set(v) {
            field = v
            invalidate()
        }
    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000 }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4ADE80.toInt() }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 10 * d, 10 * d, bg)
        val barW = 6 * d
        val gap = 4 * d
        val top = 8 * d
        val bottom = height - 8 * d
        val h = bottom - top
        val left = (width - (2 * barW + gap)) / 2
        fill.color = if (level > 0.95f) REC else 0xFF4ADE80.toInt()
        for (i in 0..1) {
            val x = left + i * (barW + gap)
            canvas.drawRoundRect(x, top, x + barW, bottom, 3 * d, 3 * d, back)
            canvas.drawRoundRect(x, bottom - h * level, x + barW, bottom, 3 * d, 3 * d, fill)
        }
    }
}

/** Botón de grabar: círculo rojo, cuadrado mientras graba. */
class RecordButton @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var recording = false
        set(v) {
            field = v
            contentDescription = if (v) "Detener" else "Grabar"
            invalidate()
        }
    private val d = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TEXT
        style = Paint.Style.STROKE
        strokeWidth = 4 * d
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = REC }

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - 3 * d
        canvas.drawCircle(cx, cy, r, ring)
        if (recording) {
            val s = 14 * d
            canvas.drawRoundRect(cx - s, cy - s, cx + s, cy + s, 6 * d, 6 * d, dot)
        } else {
            canvas.drawCircle(cx, cy, r - 9 * d, dot)
        }
    }
}
