package com.example.davemaps

import java.math.BigDecimal
import java.math.RoundingMode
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

/**
 * Typed coordinates as a spot anywhere in the world, exactly as given, whether or not this map
 * reaches it. Only a longitude with no E or W that would be on the map if west is taken as west.
 */
fun anySpotFrom(typed: String): Spot? = anyPosition(typed)?.let { (lat, lon) ->
    Units.spot(lat.coerceIn(-85.0, 85.0), lon) // the projection runs out near the poles
}

private fun anyPosition(typed: String): Pair<Double, Double>? {
    val (lat, lon) = parsePosition(typed) ?: return null
    if (!Regex("""(?i)E(AST)?\b""").containsMatchIn(typed)) spotFrom(typed)?.let { return lat to -abs(lon) }
    return lat to lon
}

/** Typed coordinates in degrees with every digit that was given, or null. */
fun exactly(typed: String): String? = anyPosition(typed)?.let { (lat, lon) -> exactly(lat, lon, typed) }

/** Digits found in [typed] are kept as they are; those worked out from minutes and seconds stop at a millimetre. */
fun exactly(lat: Double, lon: Double, typed: String? = null) = listOf(lat, lon).joinToString(", ") {
    val all = BigDecimal.valueOf(it).stripTrailingZeros()
    if (typed == null || all.abs().toPlainString() in typed) all.toPlainString()
    else all.setScale(8, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}

/** As "43.451600, -80.492500", which can be copied into the private places file. */
fun coordinates(s: Spot) = String.format(Locale.US, "%.6f, %.6f", Units.lat(s.y), Units.lon(s.x))

private val WORDS = listOf(
    "[−–—]" to "-", "\\b(LATITUDE|LAT)\\b" to " ", "\\b(LONGITUDE|LONG|LON|LNG)\\b" to " ", "\\b(GEO|GPS)\\b" to " ",
    "\\bNORTH\\b" to "N", "\\bSOUTH\\b" to "S", "\\bEAST\\b" to "E", "\\bWEST\\b" to "W",
    "\\b(DEGREES|DEG|MINUTES|MIN|SECONDS|SEC)\\b" to " ", "[=/|]" to " ",
).map { (from, to) -> Regex(from) to to }
private val NUMBER = Regex("""[-+]?\s*(\d+\.?\d*|\.\d+)""")

/**
 * Reads a typed or pasted position: "45.4215, -75.6972", "N 45 25.290 W 75 41.832",
 * "45°25'17.4"N 75°41'49.9"W" and nearly anything else with two angles in it, latitude first unless
 * it says otherwise. Null if one is missing or out of range, or if there are other words.
 */
fun parsePosition(input: String): Pair<Double, Double>? {
    val upper = input.uppercase()
    val lonFirst = Regex("""\bLO?NG?""").find(upper)?.range?.first ?: Int.MAX_VALUE
    val latAt = Regex("""\bLAT""").find(upper)?.range?.first ?: -1
    var s = upper
    for ((from, to) in WORDS) s = s.replace(from, to)
    s = s.trim { it.isWhitespace() || it in "()[],;:" }
    if (!s.matches(Regex("""[-+0-9.,;:NSEW\s°º'"′″’”]+"""))) return null
    if (lonFirst < latAt) return parseLoosely(s)?.let { (a, b) -> inRange(b, a) }
    return parseStrictly(s) ?: parseLoosely(s)?.let { (a, b) -> inRange(a, b) }
}

private fun inRange(lat: Double, lon: Double) = if (abs(lat) <= 90 && abs(lon) <= 180) Pair(lat, lon) else null

/** For whatever [parseStrictly] cannot make out: a letter wins over a sign, and odd punctuation is ignored. */
private fun parseLoosely(s: String): Pair<Double, Double>? {
    val letters = s.filter { it in "NSEW" }
    if (letters.length == 2) { // 43.5 N, -79.6 W  or  43-35-20 N 79-38-38 W
        return s.replace(Regex("[-+]"), " ").takeIf { it != s }?.let { parseStrictly(it.trim()) }
    }
    if (letters.length > 2) return null
    val bare = s.replace(Regex("[NSEW]"), " ").trim()
    val comma = Regex("""([-+]?\d+),(\d+)[\s;,]+([-+]?\d+),(\d+)""").matchEntire(bare)?.groupValues // decimal commas
    val numbers = NUMBER.findAll(bare).map { it.value.filterNot(Char::isWhitespace) }.toList()
    val (a, b) = when {
        comma != null -> "${comma[1]}.${comma[2]}".toDouble() to "${comma[3]}.${comma[4]}".toDouble()
        // A third number after two with decimals is the altitude.
        numbers.size == 2 || numbers.size == 3 && '.' in numbers[0] && '.' in numbers[1] -> numbers[0].toDouble() to numbers[1].toDouble()
        else -> parseStrictly(bare) ?: return null
    }
    return when (letters) {
        "S" -> -abs(a) to b
        "W" -> a to -abs(b)
        else -> a to b
    }
}

private fun parseStrictly(s: String): Pair<Double, Double>? {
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
    return inRange(lat, lon)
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
