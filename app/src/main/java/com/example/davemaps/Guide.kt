package com.example.davemaps

import kotlin.math.hypot
import kotlin.math.roundToInt

/** Follows a route: works out how far along it the car is, what comes next, and what to say. */
class Guide(val route: Route, private val metric: Boolean) {
    var along = 0.0
        private set
    var point = 0
        private set

    /** The car's position moved onto the road, and that road's bearing. */
    var onRoad = Spot(route.shape[0], route.shape[1])
        private set
    var bearing = 0.0
        private set
    var arrived = false
        private set
    private var strays = 0

    // Trips often begin in a driveway or parking lot, so being off the road only counts once it is
    // further than where we began.
    private var slack = -1.0
    private val said = HashSet<Pair<Int, Int>>()

    private val nextIndex get() = route.steps.indexOfFirst { it.at > along + 4 && it.turn != Turn.START }
        .let { if (it < 0) route.steps.size - 1 else it }
    val next: Step get() = route.steps[nextIndex]
    val afterNext: Step? get() = route.steps.getOrNull(nextIndex + 1)
    val toNext get() = (next.at - along).coerceAtLeast(0.0)
    val metresLeft get() = (route.length - along).coerceAtLeast(0.0)
    val secondsLeft: Double
        get() {
            val step = route.metres.getOrElse(point + 1) { along } - route.metres[point]
            val t = if (step > 0) ((along - route.metres[point]) / step).coerceIn(0.0, 1.0) else 0.0
            val now = route.seconds[point] + t * (route.seconds.getOrElse(point + 1) { route.seconds[point] } - route.seconds[point])
            return (route.duration - now).coerceAtLeast(0.0)
        }

    /** False once the car has clearly left the route. */
    fun moved(p: Spot, accuracy: Double, speed: Double): Boolean {
        val scale = Units.metresPerUnit(p.y.toDouble())
        val s = route.shape
        var best = Double.MAX_VALUE
        var i = point
        while (i > 0 && route.metres[i] > along - 60) i--
        while (i < s.size / 2 - 1 && route.metres[i] < along + 200 + speed * 10) {
            val dx = (s[i * 2 + 2] - s[i * 2]).toDouble()
            val dy = (s[i * 2 + 3] - s[i * 2 + 1]).toDouble()
            val len = hypot(dx, dy)
            val t = if (len == 0.0) 0.0 else (((p.x - s[i * 2]) * dx + (p.y - s[i * 2 + 1]) * dy) / (len * len)).coerceIn(0.0, 1.0)
            val x = s[i * 2] + dx * t
            val y = s[i * 2 + 1] + dy * t
            val d = hypot(x - p.x, y - p.y) * scale
            if (d < best) {
                best = d
                point = i
                along = route.metres[i] + t * (route.metres[i + 1] - route.metres[i])
                onRoad = Spot(x.toInt(), y.toInt())
                if (len > 0) bearing = Router.bearing(s[i * 2], s[i * 2 + 1], s[i * 2 + 2], s[i * 2 + 3])
            }
            i++
        }
        if (slack < 0) slack = best + 40
        if (best < 20) slack = 0.0
        if (best > maxOf(45.0, accuracy * 1.5, slack)) strays++ else strays = 0
        if (strays == 0 && metresLeft < 25) arrived = true
        return strays < 3
    }

    val offRoad get() = strays > 0 || slack > 0

    /** Something to say now, or null. Each turn gets up to three mentions: early, soon, and now. */
    fun speech(speed: Double): String? {
        val i = nextIndex
        val step = next
        if (step.turn == Turn.ARRIVE && arrived) {
            return if (said.add(i to 9)) "You have arrived" + (if (step.detail.isEmpty()) "." else ", ${step.detail}.") else null
        }
        if (step.turn == Turn.CONTINUE) return null
        val fast = speed > 22
        val now = maxOf(35.0, speed * 5)
        val soon = if (fast) 800.0 else 250.0
        val early = if (fast) 2000.0 else 700.0
        val stage = when {
            toNext < now -> 2
            toNext < soon -> 1
            toNext < early -> 0
            else -> return null
        }
        if (!said.add(i to stage)) return null
        for (k in 0 until stage) said.add(i to k)
        val words = step.text
        if (stage < 2) return "In ${spokenDistance(toNext, metric)}, ${words.replaceFirstChar { it.lowercase() }}."
        val then = afterNext?.takeIf { it.turn != Turn.CONTINUE && it.at - step.at < 150 }
        return "$words." + if (then == null) "" else " Then ${then.text.replaceFirstChar { it.lowercase() }}."
    }

    companion object {
        fun spokenDistance(m: Double, metric: Boolean): String = if (metric) {
            if (m < 950) "${(m / 50).roundToInt().coerceAtLeast(1) * 50} metres"
            else (m / 1000).roundToInt().let { if (it == 1) "1 kilometre" else "$it kilometres" }
        } else {
            val miles = m / 1609.344
            when {
                miles < 0.2 -> "${(m * 3.281 / 100).roundToInt().coerceAtLeast(1) * 100} feet"
                miles < 0.4 -> "a quarter mile"
                miles < 0.75 -> "half a mile"
                else -> miles.roundToInt().coerceAtLeast(1).let { if (it == 1) "1 mile" else "$it miles" }
            }
        }

        fun distance(m: Double, metric: Boolean): String = if (metric) when {
            m < 1000 -> "${(m / 10).roundToInt() * 10} m"
            m < 100_000 -> String.format(java.util.Locale.US, "%.1f km", m / 1000)
            else -> "${(m / 1000).roundToInt()} km"
        } else {
            val miles = m / 1609.344
            when {
                miles < 0.19 -> "${(m * 3.281 / 50).roundToInt() * 50} ft"
                miles < 100 -> String.format(java.util.Locale.US, "%.1f mi", miles)
                else -> "${miles.roundToInt()} mi"
            }
        }

        fun duration(s: Double): String {
            val m = (s / 60).roundToInt()
            return if (m < 60) "$m min" else "${m / 60} h ${(m % 60).toString().padStart(2, '0')}"
        }
    }
}
