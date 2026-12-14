package com.tavo.camarapro

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import kotlin.math.ln
import kotlin.math.pow

/** Matemáticas de color: matrices 3x3 en orden por filas. */
object ColorMath {

    /** XYZ (D50) -> sRGB lineal (adaptación Bradford). */
    val XYZ50_TO_SRGB = doubleArrayOf(
        3.1338561, -1.6168667, -0.4906146,
        -0.9787684, 1.9161415, 0.0334540,
        0.0719453, -0.2289914, 1.4052427
    )

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                var s = 0.0
                for (k in 0 until 3) s += a[i * 3 + k] * b[k * 3 + j]
                r[i * 3 + j] = s
            }
        }
        return r
    }

    fun mulVec(a: DoubleArray, v: DoubleArray): DoubleArray = DoubleArray(3) { i ->
        a[i * 3] * v[0] + a[i * 3 + 1] * v[1] + a[i * 3 + 2] * v[2]
    }

    /** w * a + (1 - w) * b */
    fun lerp(a: DoubleArray, b: DoubleArray, w: Double): DoubleArray =
        DoubleArray(9) { a[it] * w + b[it] * (1 - w) }

    fun fromCst(t: ColorSpaceTransform): DoubleArray =
        DoubleArray(9) { i -> t.getElement(i % 3, i / 3).toDouble() }

    fun toCst(m: DoubleArray): ColorSpaceTransform {
        val e = IntArray(18)
        for (i in 0 until 9) {
            e[i * 2] = Math.round(m[i] * 10000).toInt()
            e[i * 2 + 1] = 10000
        }
        return ColorSpaceTransform(e)
    }

    /** Matriz de saturación que conserva la luminancia. s = 1 no cambia nada. */
    fun saturation(s: Double): DoubleArray {
        val lr = 0.2126
        val lg = 0.7152
        val lb = 0.0722
        val k = 1 - s
        return doubleArrayOf(
            lr * k + s, lg * k, lb * k,
            lr * k, lg * k + s, lb * k,
            lr * k, lg * k, lb * k + s
        )
    }

    /** Coordenadas xy del cuerpo negro (aproximación de Kim et al.). */
    fun xyForKelvin(kIn: Double): DoubleArray {
        val t = kIn.coerceIn(1700.0, 25000.0)
        val x = if (t <= 4000) {
            -0.2661239e9 / t.pow(3) - 0.2343589e6 / t.pow(2) + 0.8776956e3 / t + 0.179910
        } else {
            -3.0258469e9 / t.pow(3) + 2.1070379e6 / t.pow(2) + 0.2226347e3 / t + 0.240390
        }
        val y = when {
            t <= 2222 -> -1.1063814 * x.pow(3) - 1.34811020 * x.pow(2) + 2.18555832 * x - 0.20219683
            t <= 4000 -> -0.9549476 * x.pow(3) - 1.37418593 * x.pow(2) + 2.09137015 * x - 0.16748867
            else -> 3.0817580 * x.pow(3) - 5.87338670 * x.pow(2) + 3.75112997 * x - 0.37001483
        }
        return doubleArrayOf(x, y)
    }

    /** Temperatura aproximada de los iluminantes de referencia de Camera2. */
    fun illuminantKelvin(code: Int): Double = when (code) {
        1, 4, 9 -> 5500.0
        2, 14 -> 4150.0
        3, 17 -> 2856.0
        10 -> 6500.0
        11 -> 7500.0
        12 -> 6430.0
        13 -> 5000.0
        15 -> 3450.0
        18 -> 4874.0
        19 -> 6774.0
        20 -> 5503.0
        21 -> 6504.0
        22 -> 7504.0
        23 -> 5003.0
        24 -> 3200.0
        else -> 5000.0
    }

    /** Color aproximado de una fuente de luz (0–255), para el plan B sin calibración. */
    private fun lightRgb(k: Double): DoubleArray {
        val t = k / 100.0
        val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
        val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
        val b = when {
            t >= 66 -> 255.0
            t <= 19 -> 1.0
            else -> 138.5177312231 * ln(t - 10) - 305.0447927307
        }
        return doubleArrayOf(r.coerceIn(1.0, 255.0), g.coerceIn(1.0, 255.0), b.coerceIn(1.0, 255.0))
    }

    /** Factores para rojo y azul relativos a 5500 K (plan B). */
    fun heuristicScale(k: Int): DoubleArray {
        val l = lightRgb(k.toDouble())
        val ref = lightRgb(5500.0)
        val sr = (l[1] / l[0]) / (ref[1] / ref[0])
        val sb = (l[1] / l[2]) / (ref[1] / ref[2])
        return doubleArrayOf(sr.coerceIn(0.25, 4.0), sb.coerceIn(0.25, 4.0))
    }

    /** Curvas de tono. La entrada es lineal; la salida ya va codificada para video. */
    fun curve(profile: Profile, maxPoints: Int): FloatArray {
        val n = maxPoints.coerceIn(2, 64)
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            val x = (i.toDouble() / (n - 1)).pow(2)
            val y = when (profile) {
                Profile.PLANO -> 0.06 + 0.88 * ln(1 + 30 * x) / ln(31.0)
                else -> if (x < 0.018) 4.5 * x else 1.099 * x.pow(0.45) - 0.099
            }
            out[i * 2] = x.toFloat()
            out[i * 2 + 1] = y.coerceIn(0.0, 1.0).toFloat()
        }
        return out
    }
}

/** Calibración de color del sensor (matrices tipo DNG) para fijar el balance en Kelvin. */
class ColorCalib(chars: CameraCharacteristics) {
    private val cm1: DoubleArray?
    private val cm2: DoubleArray?
    private val fm1: DoubleArray?
    private val fm2: DoubleArray?
    private val t1: Double
    private val t2: Double
    val ok: Boolean

    init {
        val c1 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)
        val c2 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)
        val f1 = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)
        val f2 = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)
        val k1 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)
        val k2 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)
        val i1 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
        val i2 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)

        val e1 = effective(c1, k1)
        cm1 = e1
        cm2 = effective(c2, k2) ?: e1
        val ff1 = f1?.let { ColorMath.fromCst(it) }
        fm1 = ff1
        fm2 = f2?.let { ColorMath.fromCst(it) } ?: ff1
        t1 = ColorMath.illuminantKelvin(i1 ?: 21)
        t2 = if (i2 != null) ColorMath.illuminantKelvin(i2.toInt()) else t1
        ok = cm1 != null && fm1 != null
    }

    private fun effective(c: ColorSpaceTransform?, k: ColorSpaceTransform?): DoubleArray? {
        if (c == null) return null
        val m = ColorMath.fromCst(c)
        return if (k != null) ColorMath.mul(ColorMath.fromCst(k), m) else m
    }

    /** Ganancias RGGB y matriz cámara -> sRGB lineal para una temperatura. */
    fun forKelvin(k: Int): Pair<FloatArray, DoubleArray>? {
        val a1 = cm1 ?: return null
        val a2 = cm2 ?: return null
        val b1 = fm1 ?: return null
        val b2 = fm2 ?: return null
        val w = if (t1 == t2) 1.0 else ((1.0 / k - 1.0 / t2) / (1.0 / t1 - 1.0 / t2)).coerceIn(0.0, 1.0)
        val cm = ColorMath.lerp(a1, a2, w)
        val fm = ColorMath.lerp(b1, b2, w)
        val xy = ColorMath.xyForKelvin(k.toDouble())
        val xyz = doubleArrayOf(xy[0] / xy[1], 1.0, (1 - xy[0] - xy[1]) / xy[1])
        val n = ColorMath.mulVec(cm, xyz)
        if (n[0] <= 0 || n[1] <= 0 || n[2] <= 0) return null
        val r = (n[1] / n[0]).coerceIn(0.1, 16.0).toFloat()
        val b = (n[1] / n[2]).coerceIn(0.1, 16.0).toFloat()
        val ccm = ColorMath.mul(ColorMath.XYZ50_TO_SRGB, fm)
        return Pair(floatArrayOf(r, 1f, 1f, b), ccm)
    }
}
