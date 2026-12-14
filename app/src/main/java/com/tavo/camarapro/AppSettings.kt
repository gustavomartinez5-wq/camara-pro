package com.tavo.camarapro

import android.content.Context

enum class Profile(val label: String) {
    NATURAL("Natural"),
    PLANO("Plano"),
    ESTANDAR("Estándar")
}

enum class Level(val label: String) {
    OFF("Apagada"),
    LOW("Baja"),
    HIGH("Alta")
}

/** Ajustes que se guardan entre sesiones. */
class AppSettings(ctx: Context) {
    private val p = ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    var uhd: Boolean
        get() = p.getBoolean("uhd", true)
        set(v) { p.edit().putBoolean("uhd", v).apply() }

    var fps: Int
        get() = p.getInt("fps", 30)
        set(v) { p.edit().putInt("fps", v).apply() }

    var hevc: Boolean
        get() = p.getBoolean("hevc", true)
        set(v) { p.edit().putBoolean("hevc", v).apply() }

    var bitrateMbps: Int
        get() = p.getInt("bitrate", 80)
        set(v) { p.edit().putInt("bitrate", v).apply() }

    var profile: Profile
        get() = runCatching { Profile.valueOf(p.getString("profile", null) ?: "NATURAL") }
            .getOrDefault(Profile.NATURAL)
        set(v) { p.edit().putString("profile", v.name).apply() }

    /** 100 = sin cambios. Rango 0–150. */
    var saturation: Int
        get() = p.getInt("saturation", 90)
        set(v) { p.edit().putInt("saturation", v).apply() }

    var sharpness: Level
        get() = runCatching { Level.valueOf(p.getString("sharpness", null) ?: "OFF") }.getOrDefault(Level.OFF)
        set(v) { p.edit().putString("sharpness", v.name).apply() }

    var noise: Level
        get() = runCatching { Level.valueOf(p.getString("noise", null) ?: "LOW") }.getOrDefault(Level.LOW)
        set(v) { p.edit().putString("noise", v.name).apply() }

    var histogram: Boolean
        get() = p.getBoolean("histogram", true)
        set(v) { p.edit().putBoolean("histogram", v).apply() }

    var zebras: Boolean
        get() = p.getBoolean("zebras", true)
        set(v) { p.edit().putBoolean("zebras", v).apply() }

    var grid: Boolean
        get() = p.getBoolean("grid", true)
        set(v) { p.edit().putBoolean("grid", v).apply() }

    var audioMeter: Boolean
        get() = p.getBoolean("audioMeter", true)
        set(v) { p.edit().putBoolean("audioMeter", v).apply() }

    var stabilization: Boolean
        get() = p.getBoolean("stabilization", true)
        set(v) { p.edit().putBoolean("stabilization", v).apply() }
}
