package com.amstudio.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class EasingSpec(val type: String, val params: DoubleArray = DoubleArray(0))

object Easing {
    private const val MIN_BOUNCE = 0.0055
    private const val BOUNCE_SLACK = 1e-6

    private fun bezierAt(a: Double, b: Double, s: Double): Double {
        val c1 = 3.0 * a
        val c2 = 3.0 * (b - a) - c1
        val c3 = 1.0 - c1 - c2
        return ((c3 * s + c2) * s + c1) * s
    }

    private fun bezierSlope(a: Double, b: Double, s: Double): Double {
        val c1 = 3.0 * a
        val c2 = 3.0 * (b - a) - c1
        val c3 = 1.0 - c1 - c2
        return (3.0 * c3 * s + 2.0 * c2) * s + c1
    }

    private fun cubicBezier(x1: Double, y1: Double, x2: Double, y2: Double, u: Double): Double {
        val cx1 = min(max(x1, 0.0), 1.0)
        val cx2 = min(max(x2, 0.0), 1.0)
        if (u <= 0.0) {
            val slope = if (cx1 > 0.0) y1 / cx1 else if (y1 == 0.0 && cx2 > 0.0) y2 / cx2 else 0.0
            return u * slope
        }
        if (u >= 1.0) {
            val slope = if (cx2 < 1.0) (y2 - 1.0) / (cx2 - 1.0) else if (y2 == 1.0 && cx1 < 1.0) (y1 - 1.0) / (cx1 - 1.0) else 0.0
            return 1.0 + (u - 1.0) * slope
        }
        var s = u
        var found = false
        for (i in 0 until 8) {
            val miss = bezierAt(cx1, cx2, s) - u
            if (abs(miss) < 1e-5) {
                found = s in 0.0..1.0
                break
            }
            val slope = bezierSlope(cx1, cx2, s)
            if (abs(slope) < 1e-6) break
            s -= miss / slope
        }
        if (!found) {
            var lo = 0.0
            var hi = 1.0
            for (i in 0 until 60) {
                s = (lo + hi) * 0.5
                if (bezierAt(cx1, cx2, s) < u) lo = s else hi = s
            }
        }
        return bezierAt(y1, y2, s)
    }

    private fun bounce(lengthBase: Double, damping: Double, u: Double): Double {
        if (!(lengthBase > 0.0)) return u
        val drop = lengthBase * 0.5
        if (u < drop) {
            val ratio = u / drop
            return ratio * ratio
        }
        var start = drop
        var length = lengthBase * damping
        var height = damping
        var iter = 0
        while (iter < 10000 && height >= MIN_BOUNCE && (start + length <= 1.0 + BOUNCE_SLACK || (u < 1.0 && length >= 0.1 && 3.0 * (1.0 - start) >= length))) {
            if (u < start + length) {
                return 1.0 - 4.0 * height * (u - start) * (start + length - u) / (length * length)
            }
            start += length
            length *= damping
            height *= damping
            iter += 1
        }
        return 1.0
    }

    private fun elastic(period: Double, decay: Double, amplitude: Double, u: Double): Double {
        if (!(period > 0.0)) return u
        val power = 1.0 + 15.0 * decay * decay
        fun ring(t: Double): Double = 1.0 - amplitude * abs(1.0 - t).pow(power) * cos(PI * t / period)
        val x = u / period
        if (x >= 1.0) return ring(u)
        val fade = x * x * x
        return fade * ring(u) + (1.0 - fade) * ring(period) * (1.0 - cos(PI * x)) * 0.5
    }

    private fun cyclic(period: Double, hardness: Double, scale: Double, offset: Double, pause: Double, alt: Double, u: Double): Double {
        if (!(period > 0.0)) return u
        val scaled = u / period
        val cycle = floor(scaled).toLong()
        val phase = scaled - cycle.toDouble()
        val hold = min(max(pause, 0.0), 0.9)
        val active = 1.0 - hold
        val wave = if (alt >= 0.5) {
            if (phase >= active) 0.5 else {
                val lp = if (active > 1e-6) phase / active else 0.0
                val eased = (1.0 - hardness) * (1.0 - cos(PI * lp)) * 0.5 + hardness * lp
                if (cycle % 2L == 0L) eased else 1.0 - eased
            }
        } else if (phase < active) {
            val lp = if (active > 1e-6) phase / active else 0.0
            (1.0 - hardness) * (1.0 - cos(PI * lp)) * 0.5 + hardness * lp
        } else {
            1.0
        }
        return offset + scale * wave
    }

    fun parse(raw: String?): EasingSpec {
        if (raw.isNullOrBlank()) return EasingSpec("linear")
        val parts = raw.trim().split(Regex("\\s+"))
        val name = parts[0].lowercase()
        val nums = parts.drop(1).mapNotNull { it.toDoubleOrNull() }.filter { it.isFinite() }
        return when {
            name == "cubicbezier" && nums.size >= 4 -> EasingSpec("cubicBezier", nums.take(4).toDoubleArray())
            name == "bounce" && nums.size >= 2 -> EasingSpec("bounce", nums.take(2).toDoubleArray())
            name == "elastic" && nums.size >= 3 -> EasingSpec("elastic", nums.take(3).toDoubleArray())
            name == "cyclic" && nums.isNotEmpty() -> EasingSpec(
                "cyclic",
                doubleArrayOf(
                    nums.getOrElse(0) { 0.5 },
                    nums.getOrElse(1) { 0.0 },
                    nums.getOrElse(2) { 1.0 },
                    nums.getOrElse(3) { 0.0 },
                    nums.getOrElse(4) { 0.0 },
                    nums.getOrElse(5) { 0.0 },
                ),
            )
            name == "step" -> EasingSpec("step", nums.toDoubleArray())
            else -> EasingSpec("linear")
        }
    }

    fun eval(spec: EasingSpec, u: Double): Double {
        val p = spec.params
        return when (spec.type) {
            "cubicBezier" -> cubicBezier(p[0], p[1], p[2], p[3], u)
            "bounce" -> bounce(p[0], p[1], u)
            "elastic" -> elastic(p[0], p[1], p[2], u)
            "cyclic" -> cyclic(p[0], p[1], p[2], p[3], p[4], p[5], u)
            "step" -> if (u >= 1.0) 1.0 else 0.0
            else -> u
        }
    }
}
