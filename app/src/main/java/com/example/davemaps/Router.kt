package com.example.davemaps

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

class Avoid(val tolls: Boolean = false, val highways: Boolean = false, val ferries: Boolean = false)

enum class Turn(val words: String) {
    START("Drive"), CONTINUE("Continue"),
    SLIGHT_LEFT("Bear left"), LEFT("Turn left"), SHARP_LEFT("Sharp left"),
    SLIGHT_RIGHT("Bear right"), RIGHT("Turn right"), SHARP_RIGHT("Sharp right"),
    U_TURN("Make a U-turn"), KEEP_LEFT("Keep left"), KEEP_RIGHT("Keep right"),
    RAMP("Take the ramp"), EXIT("Take the exit"), ROUNDABOUT("Enter the roundabout"),
    FERRY("Board the ferry"), ARRIVE("Arrive"),
}

/** One line of the directions. [at] is metres from the start of the route, [point] its index in the shape. */
class Step(val turn: Turn, val road: String, val detail: String, val at: Double, val point: Int) {
    val text: String
        get() = when (turn) {
            Turn.START -> if (road.isEmpty()) "Start driving" else "Start on $road"
            Turn.ARRIVE -> "Arrive at $road"
            Turn.EXIT -> "Take exit" + (if (detail.isEmpty()) "" else " $detail") + (if (road.isEmpty()) "" else " to $road")
            Turn.RAMP -> "Take the ramp" + if (road.isEmpty()) "" else " to $road"
            Turn.KEEP_LEFT, Turn.KEEP_RIGHT -> turn.words + if (road.isEmpty()) "" else " for $road"
            Turn.ROUNDABOUT -> "Roundabout: take exit $detail" + if (road.isEmpty()) "" else " onto $road"
            Turn.FERRY -> "Board the ferry" + if (road.isEmpty()) "" else ": $road"
            else -> turn.words + if (road.isEmpty()) "" else " onto $road"
        }
}

class Route(
    /** Points as x, y pairs. */
    val shape: IntArray,
    /** Metres from the start, and seconds from the start, for each point. */
    val metres: DoubleArray,
    val seconds: DoubleArray,
    /** The stretch of road each point leads into. */
    val edges: IntArray,
    val steps: List<Step>,
) {
    val length get() = metres.last()
    val duration get() = seconds.last()
}

/** Finds the quickest way between two spots with nothing but the map in the phone. */
class Router(private val map: MapFile) {

    private fun metresPerSecond(e: Int): Double {
        val c = map.roadClass(e)
        // Share of the speed limit you average once lights, stop signs and traffic have had their say.
        val share = when {
            c == RoadClass.FERRY -> 1.0
            map.has(e, EdgeFlag.LINK) -> 0.75
            c == RoadClass.MOTORWAY -> 1.0
            c == RoadClass.TRUNK -> 0.92
            c == RoadClass.PRIMARY -> 0.85
            c == RoadClass.SECONDARY -> 0.82
            c == RoadClass.TERTIARY -> 0.78
            else -> 0.65
        }
        return map.speed(e) / 3.6 * share * if (map.has(e, EdgeFlag.UNPAVED)) 0.75 else 1.0
    }

    /** Seconds to drive a stretch. */
    fun seconds(e: Int) = map.metres(e) / metresPerSecond(e)

    /** Seconds the search pretends a stretch takes, so that it steers clear of what the driver dislikes. */
    private fun cost(e: Int, avoid: Avoid): Double {
        var s = seconds(e)
        val c = map.roadClass(e)
        if (avoid.tolls && map.has(e, EdgeFlag.TOLL)) s *= 8
        if (avoid.highways && c == RoadClass.MOTORWAY) s *= 5
        if (avoid.ferries && c == RoadClass.FERRY) s = s * 5 + 7200
        return s
    }

    private fun turnCost(from: Int, to: Int): Double {
        val a = from shr 1
        val b = to shr 1
        var s = 0.0
        if (map.roadClass(b) == RoadClass.FERRY && map.roadClass(a) != RoadClass.FERRY) s += 1200 // waiting for the boat
        val n = map.head(from)
        if (map.leavingTo(n) - map.leavingFrom(n) > 2 && map.roadClass(b) != RoadClass.MOTORWAY &&
            !map.has(b, EdgeFlag.LINK or EdgeFlag.ROUNDABOUT)
        ) s += if (map.nameId(a) != map.nameId(b)) 7.0 else 1.0
        return s
    }

    /** The road a trip would start or finish on. */
    fun snap(p: Spot, heading: Double? = null): Snap? = map.nearestRoad(p, 3000.0) { e, ax, ay, bx, by ->
        when {
            !map.has(e, EdgeFlag.MAIN) || map.roadClass(e) == RoadClass.FERRY -> null
            // Not the highway behind the house, unless we are driving on it.
            heading == null -> if (map.roadClass(e) == RoadClass.MOTORWAY || map.has(e, EdgeFlag.LINK)) 60.0 else 0.0
            else -> across(e, heading, ax, ay, bx, by)
        }
    }

    /** Metres to add for a road that does not run the way we are moving. */
    fun across(e: Int, heading: Double, ax: Int, ay: Int, bx: Int, by: Int): Double {
        val b = bearing(ax, ay, bx, by)
        val ahead = abs(turnAngle(b, heading))
        val off = when {
            !map.has(e, EdgeFlag.BACKWARD) -> ahead
            !map.has(e, EdgeFlag.FORWARD) -> 180 - ahead
            else -> minOf(ahead, 180 - ahead)
        }
        return off / 3
    }

    /** Null if there is no way through. [heading] is given when moving, to avoid starting with a U-turn. */
    fun route(from: Spot, to: Spot, toName: String, heading: Double? = null, avoid: Avoid = Avoid()): Route? {
        val start = snap(from, heading) ?: return null
        val goal = snap(to) ?: return null
        val n = map.edgeCount * 2
        val best = FloatArray(n) { Float.MAX_VALUE }
        val parent = IntArray(n) { -1 }
        val done = java.util.BitSet(n)
        val heap = Heap()
        val scale = Units.metresPerUnit(map.levels[0].y0.toDouble()) // smallest anywhere, so never an overestimate
        fun guess(node: Int) =
            hypot((map.nodeX(node) - goal.spot.x).toDouble(), (map.nodeY(node) - goal.spot.y).toDouble()) * scale / 31.0

        fun shareOf(d: Int, fraction: Double) = if (d and 1 == 0) fraction else 1 - fraction

        var goalCost = Double.MAX_VALUE
        var goalFrom = -1
        var goalDir = -1
        for (d in start.edge * 2..start.edge * 2 + 1) {
            if (!map.canDrive(d)) continue
            var penalty = 0.0
            if (heading != null) {
                val (a, b) = start.segment
                val way = bearing(a.x, a.y, b.x, b.y) + if (d and 1 == 1) 180 else 0
                if (abs(turnAngle(way, heading)) > 100) penalty = 90.0
            }
            val whole = cost(d shr 1, avoid)
            val begun = shareOf(d, start.fraction)
            if (d shr 1 == goal.edge && shareOf(d, goal.fraction) >= begun) {
                val c = penalty + whole * (shareOf(d, goal.fraction) - begun)
                if (c < goalCost) { goalCost = c; goalFrom = -1; goalDir = d }
            }
            val c = (penalty + whole * (1 - begun)).toFloat()
            best[d] = c
            heap.add(d, c + guess(map.head(d)).toFloat())
        }
        while (heap.size > 0) {
            if (heap.topKey >= goalCost) break
            val d = heap.pop()
            if (done[d]) continue
            done.set(d)
            val node = map.head(d)
            val a = map.leavingFrom(node)
            val z = map.leavingTo(node)
            for (i in a until z) {
                val next = map.leaving(i)
                if (!map.canDrive(next)) continue
                if (next == d xor 1 && z - a > 1) continue // turn around only at a dead end
                if (map.turnBanned(d, next)) continue
                val whole = cost(next shr 1, avoid)
                val at = best[d] + turnCost(d, next)
                if (next shr 1 == goal.edge) {
                    val c = at + whole * shareOf(next, goal.fraction)
                    if (c < goalCost) { goalCost = c; goalFrom = d; goalDir = next }
                }
                if (done[next]) continue
                val c = (at + whole).toFloat()
                if (c < best[next]) {
                    best[next] = c
                    parent[next] = d
                    heap.add(next, c + guess(map.head(next)).toFloat())
                }
            }
        }
        if (goalDir < 0) return null
        val path = ArrayList<Int>()
        path.add(goalDir)
        var d = goalFrom
        while (d >= 0) { path.add(d); d = parent[d] }
        path.reverse()
        return describe(path, start, goal, to, toName)
    }

    private fun describe(path: List<Int>, start: Snap, goal: Snap, to: Spot, toName: String): Route {
        val xs = ArrayList<Int>()
        val edges = ArrayList<Int>()
        val metres = ArrayList<Double>()
        val seconds = ArrayList<Double>()
        val firstPoint = IntArray(path.size)
        fun add(x: Int, y: Int, e: Int) {
            val n = metres.size
            var m = 0.0
            if (n > 0) {
                val before = Spot(xs[n * 2 - 2], xs[n * 2 - 1])
                if (before.x == x && before.y == y) { edges[n - 1] = e; return }
                m = Units.metres(before, Spot(x, y))
            }
            xs.add(x); xs.add(y); edges.add(e)
            metres.add(if (n == 0) 0.0 else metres[n - 1] + m)
            seconds.add(if (n == 0) 0.0 else seconds[n - 1] + m / metresPerSecond(edges[n - 1]))
        }
        for ((i, d) in path.withIndex()) {
            val s = shapeBetween(
                d,
                if (i == 0) start else null,
                if (i == path.size - 1) goal else null,
            )
            for (k in 0 until s.size / 2) {
                add(s[k * 2], s[k * 2 + 1], d shr 1)
                if (k == 0) firstPoint[i] = metres.size - 1
            }
        }
        if (metres.size == 1) { // already there
            xs.add(xs[0]); xs.add(xs[1]); edges.add(edges[0]); metres.add(0.0); seconds.add(0.0)
        }
        val steps = steps(path) { firstPoint[it] to metres[firstPoint[it]] }
        val n = metres.size
        val ax = xs[n * 2 - 4]; val ay = xs[n * 2 - 3]; val bx = xs[n * 2 - 2]; val by = xs[n * 2 - 1]
        val side = (bx - ax).toLong() * (to.y - ay) - (by - ay).toLong() * (to.x - ax)
        val where = if (Units.metres(Spot(bx, by), to) < 6 || side == 0L) "" else if (side > 0) "on the right" else "on the left"
        steps.add(Step(Turn.ARRIVE, toName, where, metres.last(), n - 1))
        return Route(xs.toIntArray(), metres.toDoubleArray(), seconds.toDoubleArray(), edges.toIntArray(), steps)
    }

    /** The shape of one stretch, cut short where the trip starts or ends part way along. */
    private fun shapeBetween(d: Int, start: Snap?, goal: Snap?): IntArray {
        val s = map.shape(d)
        if (start == null && goal == null) return s
        val n = s.size / 2
        val at = DoubleArray(n)
        for (i in 1 until n) at[i] = at[i - 1] + hypot((s[i * 2] - s[i * 2 - 2]).toDouble(), (s[i * 2 + 1] - s[i * 2 - 1]).toDouble())
        fun along(f: Double) = at[n - 1] * if (d and 1 == 0) f else 1 - f
        val a = start?.let { along(it.fraction) } ?: -1.0
        val b = goal?.let { along(it.fraction) } ?: Double.MAX_VALUE
        val out = ArrayList<Int>()
        start?.let { out.add(it.spot.x); out.add(it.spot.y) }
        for (i in 0 until n) if (at[i] > a && at[i] < b) { out.add(s[i * 2]); out.add(s[i * 2 + 1]) }
        goal?.let { out.add(it.spot.x); out.add(it.spot.y) }
        return out.toIntArray()
    }

    // ---- putting it into words ----------------------------------------------------------------

    private fun steps(path: List<Int>, place: (Int) -> Pair<Int, Double>): MutableList<Step> {
        val out = ArrayList<Step>()
        fun link(i: Int) = map.has(path[i] shr 1, EdgeFlag.LINK)
        fun round(i: Int) = map.has(path[i] shr 1, EdgeFlag.ROUNDABOUT)
        fun kind(i: Int) = map.roadClass(path[i] shr 1)
        fun add(i: Int, turn: Turn, road: String, detail: String = "") {
            val (point, at) = place(i)
            out.add(Step(turn, road, detail, at, point))
        }
        // What the signs say: the ramp's own sign, or else the road it leads to.
        fun rampTo(i: Int): String {
            val e = path[i] shr 1
            var j = i
            while (j < path.size && link(j)) j++
            val road = if (j < path.size) sign(path[j] shr 1) else ""
            val ref = map.ref(e)
            val name = map.name(e)
            val signed = listOf(if (ref.isEmpty()) "" else "Highway $ref", name).filter { it.isNotEmpty() }.joinToString(", ")
            return signed.ifEmpty { road }
        }

        val first = path.indexOfFirst { map.label(it shr 1).isNotEmpty() }.takeIf { it in 0..3 } ?: 0
        add(0, Turn.START, map.label(path[first] shr 1))
        var i = 1
        while (i < path.size) {
            val a = path[i - 1]
            val b = path[i]
            val e = a shr 1
            val f = b shr 1
            val node = map.head(a)
            if (kind(i) == RoadClass.FERRY && kind(i - 1) != RoadClass.FERRY) {
                add(i, Turn.FERRY, map.name(f)); i++; continue
            }
            if (round(i) && !round(i - 1)) {
                var j = i
                var count = 0
                while (j < path.size && round(j)) {
                    val n = map.head(path[j])
                    val leaves = (map.leavingFrom(n) until map.leavingTo(n)).map { map.leaving(it) }
                        .any { map.canDrive(it) && it != path[j] xor 1 && !map.has(it shr 1, EdgeFlag.ROUNDABOUT) }
                    if (leaves) count++
                    j++
                }
                if (j < path.size) add(i, Turn.ROUNDABOUT, map.label(path[j] shr 1), "$count")
                i = j + 1
                continue
            }
            val angle = turnAngle(arriving(a), departing(b))
            val others = (map.leavingFrom(node) until map.leavingTo(node)).map { map.leaving(it) }
                .filter { it != b && it != a xor 1 && map.canDrive(it) && map.roadClass(it shr 1) != RoadClass.FERRY }
            if (link(i) && !link(i - 1)) {
                var j = i
                while (j < path.size && link(j)) j++
                val fast = kind(i - 1) <= RoadClass.TRUNK && !map.has(e, EdgeFlag.BACKWARD)
                if (fast) {
                    if (others.isNotEmpty()) add(i, Turn.EXIT, rampTo(i), map.exitNumber(node))
                } else if (j < path.size && kind(j) > RoadClass.TRUNK) {
                    // A slip lane at an ordinary corner: just describe the corner.
                    val whole = turnAngle(arriving(a), departing(path[j]))
                    if (abs(whole) > 25 || !sameRoad(e, path[j] shr 1)) add(i, turnFor(whole), map.label(path[j] shr 1))
                    i = j + 1
                    continue
                } else add(i, Turn.RAMP, rampTo(i))
            } else if (link(i) && link(i - 1)) {
                val fork = others.filter { abs(turnAngle(arriving(a), departing(it))) < 60 }
                if (fork.isNotEmpty() && abs(angle) < 60) {
                    val other = fork.minOf { turnAngle(arriving(a), departing(it)) }
                    add(i, if (angle < other) Turn.KEEP_LEFT else Turn.KEEP_RIGHT, rampTo(i))
                } else if (abs(angle) >= 60 && others.isNotEmpty()) add(i, turnFor(angle), rampTo(i))
            } else if (link(i - 1) && kind(i) <= RoadClass.TRUNK && abs(angle) < 50) {
                // Merging: the ramp has already been announced with this road's name.
            } else if (others.isNotEmpty() || abs(angle) > 100 && b == a xor 1) {
                val same = sameRoad(e, f)
                val straighter = others.any { abs(turnAngle(arriving(a), departing(it))) < abs(angle) + 10 }
                when {
                    b == a xor 1 -> add(i, Turn.U_TURN, map.label(f))
                    same && abs(angle) < 50 -> {}
                    abs(angle) < 25 && kind(i - 1) == RoadClass.MOTORWAY && kind(i) == RoadClass.MOTORWAY -> {
                        // Two highways parting. Otherwise only the number on the sign has changed.
                        if (straighter && others.any { map.roadClass(it shr 1) == RoadClass.MOTORWAY }) {
                            val other = others.minOf { turnAngle(arriving(a), departing(it)) }
                            add(i, if (angle < other) Turn.KEEP_LEFT else Turn.KEEP_RIGHT, sign(f))
                        } else if (map.refId(e) != map.refId(f)) add(i, Turn.CONTINUE, sign(f))
                    }
                    abs(angle) < 25 -> if (map.label(f).isNotEmpty() && map.label(e).isNotEmpty()) add(i, Turn.CONTINUE, map.label(f))
                    else -> add(i, turnFor(angle), map.label(f))
                }
            }
            i++
        }
        return out
    }

    private fun sameRoad(e: Int, f: Int) =
        map.nameId(e) == map.nameId(f) || (map.refId(e) != 0 && map.refId(e) == map.refId(f))

    /** Highways go by number, other roads by name. */
    private fun sign(e: Int): String {
        val ref = map.ref(e)
        return if (map.roadClass(e) <= RoadClass.TRUNK && ref.isNotEmpty()) "Highway $ref" else map.label(e)
    }

    private fun turnFor(a: Double) = when {
        a > 165 || a < -165 -> Turn.U_TURN
        a > 125 -> Turn.SHARP_RIGHT
        a > 45 -> Turn.RIGHT
        a > 15 -> Turn.SLIGHT_RIGHT
        a > -15 -> Turn.CONTINUE
        a > -45 -> Turn.SLIGHT_LEFT
        a > -125 -> Turn.LEFT
        else -> Turn.SHARP_LEFT
    }

    /** Bearing over the first 25 m or so, which ignores the little kinks where lanes are drawn joining. */
    private fun departing(d: Int): Double {
        val s = map.shape(d)
        val reach = 25 / Units.metresPerUnit(s[1].toDouble())
        var i = 1
        while (i < s.size / 2 - 1 && hypot((s[i * 2] - s[0]).toDouble(), (s[i * 2 + 1] - s[1]).toDouble()) < reach) i++
        return bearing(s[0], s[1], s[i * 2], s[i * 2 + 1])
    }

    private fun arriving(d: Int) = departing(d xor 1) + 180

    private class Heap {
        private var keys = FloatArray(1024)
        private var values = IntArray(1024)
        var size = 0
            private set
        val topKey get() = keys[0]

        fun add(value: Int, key: Float) {
            if (size == keys.size) {
                keys = keys.copyOf(size * 2)
                values = values.copyOf(size * 2)
            }
            var i = size++
            while (i > 0) {
                val up = (i - 1) / 2
                if (keys[up] <= key) break
                keys[i] = keys[up]; values[i] = values[up]
                i = up
            }
            keys[i] = key; values[i] = value
        }

        fun pop(): Int {
            val top = values[0]
            val key = keys[--size]
            val value = values[size]
            var i = 0
            while (true) {
                var c = i * 2 + 1
                if (c >= size) break
                if (c + 1 < size && keys[c + 1] < keys[c]) c++
                if (keys[c] >= key) break
                keys[i] = keys[c]; values[i] = values[c]
                i = c
            }
            keys[i] = key; values[i] = value
            return top
        }
    }

    companion object {
        /** Degrees clockwise from north. */
        fun bearing(ax: Int, ay: Int, bx: Int, by: Int): Double =
            Math.toDegrees(atan2((bx - ax).toDouble(), (ay - by).toDouble()))

        /** From one bearing to another: -180 to 180, right is positive. */
        fun turnAngle(from: Double, to: Double): Double = ((to - from) % 360 + 540) % 360 - 180
    }
}
