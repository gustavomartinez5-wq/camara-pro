package com.tavo.camarapro

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue

val ACCENT = 0xFFFFB020.toInt()
val TEXT = 0xFFF5F5F4.toInt()
val MUTED = 0xFFA1A1AA.toInt()
val SOFT = 0xFFD4D4D8.toInt()
val BG = 0xFF0A0A0B.toInt()
val CARD = 0xFF161618.toInt()
val LINE = 0xFF26262A.toInt()
val REC = 0xFFE5484D.toInt()

const val MATCH = -1
const val WRAP = -2

fun Context.dp(v: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

fun Context.dpf(v: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

fun oval(color: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }
