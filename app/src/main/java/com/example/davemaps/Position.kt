package com.example.davemaps

import java.util.Locale
import kotlin.math.abs

/**
 * Typed coordinates as a spot on this map, or null. Everywhere here is west of Greenwich, so a
 * longitude typed without its minus sign is taken as west.
 */
fun spotFrom(typed: String): Spot? {
    val (lat, lon) = parsePosition(typed) ?: return null
    val west = -abs(lon)
    return if (lat in 41.6..46.65 && west in -83.3..-74.2) Units.spot(lat, west) else null
}

/** As "43.45160, -80.49250", which can be copied into the private places file. */
fun coordinates(s: Spot) = String.format(Locale.US, "%.5f, %.5f", Units.lat(s.y), Units.lon(s.x))

/**
 * Reads a typed or pasted position: "45.4215, -75.6972", "N 45 25.290 W 75 41.832",
 * "45°25'17.4"N 75°41'49.9"W" and similar. Null if it is incomplete, out of range or ambiguous.
 */
fun parsePosition(input: String): Pair<Double, Double>? {
    val s = input.trim().uppercase().replace('−', '-')
    if (!s.matches(Regex("""[-+0-9.,;:NSEW\s°º'"′″’”]+"""))) return null
    val letters = s.filter { it in "NSEW" }
    val parts: List<String> = when (letters.length) {
        0 -> {
            val byComma = s.split(',')
            val words = s.split(Regex("""\s+"""))
            when {
                byComma.size == 2 -> byComma
                byComma.size > 2 || words.size % 2 != 0 -> return null
                else -> words.chunked(words.size / 2) { it.joinToString(" ") }
            }
        }
        2 -> {
            if (Regex("""\d,\d""").containsMatchIn(s)) return null // a decimal comma, probably
            val pieces = s.split('N', 'S', 'E', 'W')
            // Letters come either before both numbers or after both.
            val blank = if (s[0] in "NSEW") 0 else 2
            if (pieces[blank].any { it.isDigit() }) return null
            pieces.filterIndexed { i, _ -> i != blank }
        }
        else -> return null
    }
    val values = parts.map { parseAngle(it, signed = letters.isEmpty()) ?: return null }
    val signed = values.mapIndexed { i, v -> if (letters.getOrNull(i) in listOf('S', 'W')) -v else v }
    val latFirst = letters.isEmpty() || letters[0] in "NS"
    if (letters.isNotEmpty() && (letters[1] in "NS") == latFirst) return null
    val (lat, lon) = if (latFirst) signed else signed.reversed()
    return if (abs(lat) <= 90 && abs(lon) <= 180) Pair(lat, lon) else null
}

/** Degrees, optionally followed by minutes and seconds; only the last may have decimals. */
private fun parseAngle(text: String, signed: Boolean): Double? {
    val words = text.split(Regex("""[\s,;:°º'"′″’”]+""")).filter { it.isNotEmpty() }
    if (words.size !in 1..3) return null
    var total = 0.0
    words.forEachIndexed { i, w ->
        val pattern = (if (i == 0 && signed) "[-+]?" else "") + """\d+""" +
            if (i == words.lastIndex) """(\.\d*)?""" else ""
        if (!w.matches(Regex(pattern))) return null
        val v = abs(w.toDouble())
        if (i > 0 && v >= 60) return null
        total += v / listOf(1, 60, 3600)[i]
    }
    return if (words[0].startsWith("-")) -total else total
}
