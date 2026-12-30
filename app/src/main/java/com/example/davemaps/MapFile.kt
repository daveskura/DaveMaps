package com.example.davemaps

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cosh
import kotlin.math.hypot
import kotlin.math.sinh
import kotlin.math.tan

/** A spot in map units: Web Mercator with the world 2^27 units across, y growing southward. */
data class Spot(val x: Int, val y: Int)

object Units {
    private const val WORLD = 134217728.0

    fun spot(lat: Double, lon: Double) = Spot(
        ((lon + 180) / 360 * WORLD).toInt(),
        ((1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * WORLD).toInt(),
    )

    fun lon(x: Int) = x / WORLD * 360 - 180
    fun lat(y: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / WORLD))))
    fun metresPerUnit(y: Double) = 40075016.686 / WORLD / cosh(PI * (1 - 2 * y / WORLD))
    fun metres(a: Spot, b: Spot) =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) * metresPerUnit((a.y.toDouble() + b.y) / 2)
}

object RoadClass {
    const val MOTORWAY = 0
    const val TRUNK = 1
    const val PRIMARY = 2
    const val SECONDARY = 3
    const val TERTIARY = 4
    const val RESIDENTIAL = 6
    const val FERRY = 8
    const val RAIL = 9
    const val RIVER = 10
}

object EdgeFlag {
    const val FORWARD = 1
    const val BACKWARD = 2
    const val ROUNDABOUT = 4
    const val LINK = 8
    const val UNPAVED = 16
    const val POSTED = 32
    const val MAIN = 64
    const val TOLL = 128
}

/** Where a spot meets the road network: a stretch of road and how far along it. */
class Snap(val edge: Int, val fraction: Double, val spot: Spot, val metres: Double, val segment: Pair<Spot, Spot>)

class TownPlace(val name: String, val spot: Spot, val rank: Int, val people: Int)

/**
 * The map, read in place from the file made by tools/2_build.py. Nothing is loaded up front, so
 * opening it is instant. Safe to read from several threads.
 *
 * A stretch of road ("edge") runs between two junctions. A direction of travel along one is
 * written edge * 2, plus 1 when going from its end back to its start.
 */
class MapFile(file: ByteBuffer) {
    private val parts = HashMap<String, ByteBuffer>()

    init {
        val b = file.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        require(b.getInt(0) == 0x50414D44) { "Not a DaveMaps map" }
        require(b.getShort(4).toInt() == 1) { "Map made for another version of the app" }
        for (i in 0 until b.getShort(6)) {
            val at = 8 + i * 16
            val name = ByteArray(8) { b.get(at + it) }.decodeToString().trimEnd('\u0000')
            val part = b.duplicate()
            part.position(b.getInt(at + 8)).limit(b.getInt(at + 8) + b.getInt(at + 12))
            parts[name] = part.slice().order(ByteOrder.LITTLE_ENDIAN)
        }
    }

    private fun bytes(name: String) = parts.getValue(name)
    private fun ints(name: String): IntBuffer = bytes(name).asIntBuffer()

    // ---- words --------------------------------------------------------------------------------

    private val stringAt = ints("STR_AT")
    private val stringBytes = bytes("STR")
    val stringCount get() = stringAt.limit() - 1
    val date = ByteArray(bytes("DATE").limit()) { bytes("DATE").get(it) }.decodeToString()

    fun string(id: Int): String {
        val from = stringAt[id]
        return ByteArray(stringAt[id + 1] - from) { stringBytes.get(from + it) }.decodeToString()
    }

    // ---- roads --------------------------------------------------------------------------------

    private val nodeX = ints("NODE_X")
    private val nodeY = ints("NODE_Y")
    private val adjAt = ints("ADJ_AT")
    private val adj = ints("ADJ")
    private val eFrom = ints("E_FROM")
    private val eTo = ints("E_TO")
    private val eName = ints("E_NAME")
    private val eRef = ints("E_REF")
    private val eLen = ints("E_LEN")
    private val eClass = bytes("E_CLASS")
    private val eSpeed = bytes("E_SPEED")
    private val eFlags = bytes("E_FLAGS")
    private val eGeom = ints("E_GEOM")
    private val geom = bytes("GEOM")
    private val exits = ints("EXITS")
    private val banned = ints("BANNED")

    val edgeCount get() = eFrom.limit()
    val nodeCount get() = nodeX.limit()

    fun node(n: Int) = Spot(nodeX[n], nodeY[n])
    fun nodeX(n: Int) = nodeX[n]
    fun nodeY(n: Int) = nodeY[n]
    fun leavingFrom(n: Int) = adjAt[n]
    fun leavingTo(n: Int) = adjAt[n + 1]
    fun leaving(i: Int) = adj[i]

    /** Junction a direction of travel arrives at. */
    fun head(d: Int) = if (d and 1 == 0) eTo[d shr 1] else eFrom[d shr 1]
    fun tail(d: Int) = if (d and 1 == 0) eFrom[d shr 1] else eTo[d shr 1]
    fun flags(e: Int) = eFlags[e].toInt() and 255
    fun has(e: Int, flag: Int) = flags(e) and flag != 0
    fun roadClass(e: Int) = eClass[e].toInt()
    fun speed(e: Int) = eSpeed[e].toInt() and 255
    fun metres(e: Int) = eLen[e] / 10.0
    fun nameId(e: Int) = eName[e]
    fun refId(e: Int) = eRef[e]
    fun name(e: Int) = string(eName[e])
    fun ref(e: Int) = string(eRef[e])

    fun canDrive(d: Int) = has(d shr 1, if (d and 1 == 0) EdgeFlag.FORWARD else EdgeFlag.BACKWARD)

    /** The road's name as a driver would say it, or "" if it has none. */
    fun label(e: Int): String = name(e).ifEmpty { ref(e).let { if (it.isEmpty()) "" else "Highway $it" } }

    fun exitNumber(node: Int): String {
        var lo = 0
        var hi = exits.limit() / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val n = exits[mid * 2]
            if (n == node) return string(exits[mid * 2 + 1])
            if (n < node) lo = mid + 1 else hi = mid - 1
        }
        return ""
    }

    fun turnBanned(from: Int, to: Int): Boolean {
        var lo = 0
        var hi = banned.limit() / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val c = compareValues(banned[mid * 2], from).let { if (it != 0) it else compareValues(banned[mid * 2 + 1], to) }
            if (c == 0) return true
            if (c < 0) lo = mid + 1 else hi = mid - 1
        }
        return false
    }

    /** The points along a direction of travel, junctions included, as x, y, x, y... */
    fun shape(d: Int): IntArray {
        val e = d shr 1
        val r = Reader(geom, eGeom[e])
        val n = r.number()
        val out = IntArray((n + 2) * 2)
        out[0] = nodeX[eFrom[e]]
        out[1] = nodeY[eFrom[e]]
        for (i in 1..n) {
            out[i * 2] = out[i * 2 - 2] + r.signed()
            out[i * 2 + 1] = out[i * 2 - 1] + r.signed()
        }
        out[n * 2 + 2] = nodeX[eTo[e]]
        out[n * 2 + 3] = nodeY[eTo[e]]
        if (d and 1 == 1) {
            for (i in 0..n / 2) {
                val j = n + 1 - i
                if (i >= j) break
                for (k in 0..1) out[i * 2 + k] = out[j * 2 + k].also { out[j * 2 + k] = out[i * 2 + k] }
            }
        }
        return out
    }

    // Edges by small square, built on first use: junction order already follows the ground, so an
    // edge is listed under every square its box touches.
    private class Squares(val cols: Int, val rows: Int, val x0: Int, val y0: Int, val at: IntArray, val edges: IntArray)

    private val squares by lazy {
        val shift = 13
        val head = ints("T0_HEAD")
        val x0 = head[0]
        val y0 = head[1]
        val cols = head[3]
        val rows = head[4]
        val at = IntArray(cols * rows + 1)
        var edges = IntArray(0)
        for (pass in 0..1) {
            for (e in 0 until edgeCount) {
                // Long stretches bend away from the straight line between their ends.
                var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
                val r = Reader(geom, eGeom[e])
                var x = nodeX[eFrom[e]]
                var y = nodeY[eFrom[e]]
                val n = r.number()
                for (i in 0..n + 1) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    if (i < n) { x += r.signed(); y += r.signed() } else { x = nodeX[eTo[e]]; y = nodeY[eTo[e]] }
                }
                for (row in ((minY - y0) shr shift).coerceIn(0, rows - 1)..((maxY - y0) shr shift).coerceIn(0, rows - 1)) {
                    for (col in ((minX - x0) shr shift).coerceIn(0, cols - 1)..((maxX - x0) shr shift).coerceIn(0, cols - 1)) {
                        val s = row * cols + col
                        if (pass == 0) at[s + 1]++ else edges[at[s]++] = e
                    }
                }
            }
            if (pass == 0) {
                for (i in 1..cols * rows) at[i] += at[i - 1]
                edges = IntArray(at[cols * rows])
            } else {
                for (i in cols * rows downTo 1) at[i] = at[i - 1]
                at[0] = 0
            }
        }
        Squares(cols, rows, x0, y0, at, edges)
    }

    /**
     * The nearest road to [p] within [reach] metres. [score] may add metres to make a road less
     * likely (such as one running across the direction of travel), or return null to rule it out.
     */
    fun nearestRoad(p: Spot, reach: Double, score: (edge: Int, ax: Int, ay: Int, bx: Int, by: Int) -> Double?): Snap? {
        val q = squares
        val scale = Units.metresPerUnit(p.y.toDouble())
        val r = (reach / scale).toInt()
        val c0 = (p.x - r - q.x0) shr 13
        val c1 = (p.x + r - q.x0) shr 13
        val r0 = (p.y - r - q.y0) shr 13
        val r1 = (p.y + r - q.y0) shr 13
        var best: Snap? = null
        var bestScore = reach
        for (row in maxOf(r0, 0)..minOf(r1, q.rows - 1)) for (col in maxOf(c0, 0)..minOf(c1, q.cols - 1)) {
            for (i in q.at[row * q.cols + col] until q.at[row * q.cols + col + 1]) {
                val e = q.edges[i]
                val s = shape(e * 2)
                var along = 0.0
                var hit = -1.0
                var hitScore = bestScore
                var hx = 0; var hy = 0; var hd = 0.0; var hi = 0
                for (k in 0 until s.size / 2 - 1) {
                    val ax = s[k * 2]; val ay = s[k * 2 + 1]; val bx = s[k * 2 + 2]; val by = s[k * 2 + 3]
                    val dx = (bx - ax).toDouble()
                    val dy = (by - ay).toDouble()
                    val len = hypot(dx, dy)
                    val t = if (len == 0.0) 0.0 else (((p.x - ax) * dx + (p.y - ay) * dy) / (len * len)).coerceIn(0.0, 1.0)
                    val d = hypot(ax + dx * t - p.x, ay + dy * t - p.y) * scale
                    if (d < hitScore) {
                        val total = score(e, ax, ay, bx, by)?.plus(d)
                        if (total != null && total < hitScore) {
                            hitScore = total
                            hit = along + len * t
                            hx = (ax + dx * t).toInt(); hy = (ay + dy * t).toInt(); hd = d; hi = k
                        }
                    }
                    along += len
                }
                if (hit >= 0) {
                    bestScore = hitScore
                    best = Snap(
                        e, if (along > 0) hit / along else 0.0, Spot(hx, hy), hd,
                        Spot(s[hi * 2], s[hi * 2 + 1]) to Spot(s[hi * 2 + 2], s[hi * 2 + 3]),
                    )
                }
            }
        }
        return best
    }

    // ---- finding things -----------------------------------------------------------------------

    private val sName = ints("S_NAME")
    private val sTown = ints("S_TOWN")
    private val sEdgeAt = ints("S_EDGEAT")
    private val sEdges = ints("S_EDGES")
    private val sHouseAt = ints("S_HOUSAT")
    private val houses = ints("HOUSES")
    val streetCount get() = sName.limit()
    fun streetNameId(s: Int) = sName[s]
    fun streetTownId(s: Int) = sTown[s]
    fun streetEdges(s: Int) = IntArray(sEdgeAt[s + 1] - sEdgeAt[s]) { sEdges[sEdgeAt[s] + it] }

    /** House numbers on a street in ascending order. */
    fun houses(s: Int): List<Pair<Int, Spot>> = (sHouseAt[s] until sHouseAt[s + 1]).map {
        houses[it * 3] to Spot(houses[it * 3 + 1], houses[it * 3 + 2])
    }

    /** Most important first. */
    val places: List<TownPlace> by lazy {
        val b = ints("PLACES")
        List(b.limit() / 5) { TownPlace(string(b[it * 5 + 2]), Spot(b[it * 5], b[it * 5 + 1]), b[it * 5 + 3], b[it * 5 + 4]) }
    }

    private val pois = ints("POIS")

    fun nearestPois(kind: Int, from: Spot, count: Int): List<Pair<String, Spot>> =
        (0 until pois.limit() / 4).filter { pois[it * 4] == kind }
            .sortedBy { hypot((pois[it * 4 + 1] - from.x).toDouble(), (pois[it * 4 + 2] - from.y).toDouble()) }
            .take(count)
            .map { string(pois[it * 4 + 3]) to Spot(pois[it * 4 + 1], pois[it * 4 + 2]) }

    // ---- drawing ------------------------------------------------------------------------------

    inner class Level(n: Int) {
        private val head = ints("T${n}_HEAD")
        private val at = ints("T${n}_AT")
        private val data = bytes("T$n")
        val x0 = head[0]
        val y0 = head[1]
        val shift = head[2]
        val cols = head[3]
        val rows = head[4]

        /** A reader at the start of a square's drawing data, or null if there is nothing there. */
        fun tile(col: Int, row: Int): Reader? {
            if (col !in 0 until cols || row !in 0 until rows) return null
            val i = row * cols + col
            return if (at[i] == at[i + 1]) null else Reader(data, at[i])
        }
    }

    val levels = List(3) { Level(it) }

    /** Reads the packed numbers used for shapes. */
    class Reader(private val b: ByteBuffer, private var at: Int) {
        fun number(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val c = b.get(at++).toInt()
                v = v or ((c and 127) shl shift)
                if (c >= 0) return v
                shift += 7
            }
        }

        fun signed(): Int = number().let { (it ushr 1) xor -(it and 1) }
    }
}
