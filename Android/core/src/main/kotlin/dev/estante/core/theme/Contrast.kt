package dev.estante.core.theme

import kotlin.math.pow

/** A colour with straight (non-premultiplied) alpha, channels in 0..255. */
data class Rgba(val r: Float, val g: Float, val b: Float, val a: Float = 1f) {

    /** This colour composited over an opaque background. */
    fun over(background: Rgba): Rgba = Rgba(
        r = r * a + background.r * (1 - a),
        g = g * a + background.g * (1 - a),
        b = b * a + background.b * (1 - a),
        a = 1f,
    )

    companion object {
        fun parse(raw: String): Rgba {
            val text = raw.trim()
            if (text.startsWith("#")) {
                val hex = text.removePrefix("#")
                return when (hex.length) {
                    3 -> Rgba(
                        hex.substring(0, 1).repeat(2).toInt(16).toFloat(),
                        hex.substring(1, 2).repeat(2).toInt(16).toFloat(),
                        hex.substring(2, 3).repeat(2).toInt(16).toFloat(),
                    )
                    6 -> Rgba(
                        hex.substring(0, 2).toInt(16).toFloat(),
                        hex.substring(2, 4).toInt(16).toFloat(),
                        hex.substring(4, 6).toInt(16).toFloat(),
                    )
                    8 -> Rgba(
                        hex.substring(0, 2).toInt(16).toFloat(),
                        hex.substring(2, 4).toInt(16).toFloat(),
                        hex.substring(4, 6).toInt(16).toFloat(),
                        hex.substring(6, 8).toInt(16) / 255f,
                    )
                    else -> throw IllegalArgumentException("unsupported hex colour: $raw")
                }
            }
            if (text.startsWith("rgba(") && text.endsWith(")")) {
                val parts = text.removePrefix("rgba(").removeSuffix(")").split(',').map { it.trim().toFloat() }
                require(parts.size == 4) { "expected rgba(r, g, b, a): $raw" }
                return Rgba(parts[0], parts[1], parts[2], parts[3])
            }
            throw IllegalArgumentException("unsupported colour: $raw")
        }
    }
}

/** WCAG 2.2 contrast maths. */
object Contrast {

    fun luminance(color: Rgba): Double {
        fun channel(value: Float): Double {
            val scaled = value / 255.0
            return if (scaled <= 0.03928) scaled / 12.92 else ((scaled + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b)
    }

    fun ratio(first: Rgba, second: Rgba): Double {
        val a = luminance(first)
        val b = luminance(second)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun ratio(first: String, second: String): Double = ratio(Rgba.parse(first), Rgba.parse(second))

    /** Text on a translucent layer, composited over a base colour. */
    fun ratioOverLayer(text: String, layer: String, base: String): Double =
        ratio(Rgba.parse(text), Rgba.parse(layer).over(Rgba.parse(base)))
}
