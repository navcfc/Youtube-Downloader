package com.navcfc.yib

import java.util.Locale

class ClipError(val raw: String) : Exception(raw)

/** Port of the desktop app's clip-time parsing: 90, 1:30, 01:02:03, 1:30.5, 1h2m3s, 2m, 45s. */
object ClipTime {
    fun parse(raw: String): Double? {
        val text = raw.trim().lowercase(Locale.US)
        if (text.isEmpty()) return null
        if (text.any { it == 'h' || it == 'm' || it == 's' }) {
            var total = 0.0
            val number = StringBuilder()
            var sawUnit = false
            for (ch in text) {
                when {
                    ch.isDigit() || ch == '.' -> number.append(ch)
                    ch == 'h' || ch == 'm' || ch == 's' -> {
                        val v = number.toString().toDoubleOrNull() ?: throw ClipError(raw)
                        total += v * (if (ch == 'h') 3600 else if (ch == 'm') 60 else 1)
                        number.setLength(0)
                        sawUnit = true
                    }
                    ch == ' ' -> {}
                    else -> throw ClipError(raw)
                }
            }
            if (number.isNotEmpty()) total += number.toString().toDoubleOrNull() ?: throw ClipError(raw)
            if (!sawUnit) throw ClipError(raw)
            return total
        }
        val parts = text.split(":")
        if (parts.size !in 1..3) throw ClipError(raw)
        var total = 0.0
        parts.forEachIndexed { i, p ->
            val v = p.toDoubleOrNull() ?: throw ClipError(raw)
            if (v < 0 || (i > 0 && v >= 60)) throw ClipError(raw)
            total = total * 60 + v
        }
        return total
    }

    fun secs(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.US, "%.3f", v)

    fun clock(v: Double): String {
        val whole = v.toLong()
        val base = if (whole >= 3600)
            String.format(Locale.US, "%d:%02d:%02d", whole / 3600, (whole % 3600) / 60, whole % 60)
        else String.format(Locale.US, "%d:%02d", whole / 60, whole % 60)
        val frac = v - whole
        return if (frac > 0.0005) base + String.format(Locale.US, ".%03d", Math.round(frac * 1000)) else base
    }

    fun label(v: Double): String {
        val whole = v.toLong()
        val sb = StringBuilder()
        if (whole >= 3600) sb.append(whole / 3600).append("h")
        if (whole >= 60) sb.append((whole % 3600) / 60).append("m")
        sb.append(whole % 60).append("s")
        return sb.toString()
    }
}

data class ClipRange(val start: Double?, val end: Double?) {
    private val s get() = start ?: 0.0
    val section get() = "*${ClipTime.secs(s)}-${end?.let { ClipTime.secs(it) } ?: "inf"}"
    val label get() = "${ClipTime.label(s)}-${end?.let { ClipTime.label(it) } ?: "end"}"
    val duration: String? get() = end?.let { ClipTime.secs(it - s) }
    val display get() = "${ClipTime.clock(s)} to ${end?.let { ClipTime.clock(it) } ?: "end"}"
    val startSecs get() = ClipTime.secs(s)
}
