package com.example.davemaps

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** What part of the map to show. [metresPerPixel] is for the painter's own chunky pixels. */
class View(val x: Double, val y: Double, val metresPerPixel: Double, val turn: Float, val centreX: Float, val centreY: Float)

class Palette(
    val land: Int, val water: Int, val river: Int, val waterText: Int, val rail: Int, val casing: Int, val ferry: Int,
    val roads: IntArray, val text: Int, val halo: Int, val route: Int, val routeEdge: Int, val shield: Int, val shieldText: Int,
) {
    companion object {
        val DAY = Palette(
            0xFFF3EBCB.toInt(), 0xFF8FB9E6.toInt(), 0xFF8FB9E6.toInt(), 0xFF24508C.toInt(), 0xFF8A8578.toInt(),
            0xFF7A725E.toInt(), 0xFF3E6DB0.toInt(),
            intArrayOf(
                0xFFE0482E.toInt(), 0xFFE8743A.toInt(), 0xFFF7B733.toInt(), 0xFFFFDB58.toInt(), 0xFFFFF0A0.toInt(),
                0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(),
            ),
            0xFF1B1B1B.toInt(), 0xFFF9F4DF.toInt(), 0xFFD400D4.toInt(), 0xFF6A006A.toInt(), 0xFFFFFFFF.toInt(), 0xFF14306B.toInt(),
        )
        val NIGHT = Palette(
            0xFF0B1020.toInt(), 0xFF14306B.toInt(), 0xFF14306B.toInt(), 0xFF7FA6E8.toInt(), 0xFF4A4F60.toInt(),
            0xFF05070E.toInt(), 0xFF4E7CC4.toInt(),
            intArrayOf(
                0xFFC8452E.toInt(), 0xFFC4622F.toInt(), 0xFFB98A2A.toInt(), 0xFF9C8638.toInt(), 0xFF7C7650.toInt(),
                0xFF5C6275.toInt(), 0xFF4B5164.toInt(), 0xFF4B5164.toInt(),
            ),
            0xFFE8E8E8.toInt(), 0xFF0B1020.toInt(), 0xFFFF4DFF.toInt(), 0xFF7A007A.toInt(), 0xFF14306B.toInt(), 0xFFFFFFFF.toInt(),
        )
    }
}

/** Draws the map. Used from the main thread only. */
class Painter(private val map: MapFile) {

    private class Label(val name: Int, val ref: Int, val kind: Int, val x: Float, val y: Float, val dx: Float, val dy: Float)
    private class Tile(val water: Path, val roads: Array<Path?>, val labels: List<Label>)

    private val cache = LruCache<Int, Tile>(220)
    private val empty = Tile(Path(), arrayOfNulls(11), emptyList())
    private val line = Paint().apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint().apply { style = Paint.Style.FILL }
    private val letters = Paint().apply { typeface = Typeface.DEFAULT_BOLD }
    private val matrix = Matrix()
    private val point = FloatArray(2)
    private val taken = ArrayList<RectF>()

    private fun tile(level: Int, col: Int, row: Int): Tile {
        val key = level shl 28 or (row shl 14) or col
        cache.get(key)?.let { return it }
        val r = map.levels[level].tile(col, row) ?: return empty
        val water = Path().apply { fillType = Path.FillType.EVEN_ODD }
        repeat(r.number()) {
            repeat(r.number()) {
                var x = 0
                var y = 0
                for (i in 0 until r.number()) {
                    x += r.signed(); y += r.signed()
                    if (i == 0) water.moveTo(x.toFloat(), y.toFloat()) else water.lineTo(x.toFloat(), y.toFloat())
                }
                water.close()
            }
        }
        val roads = arrayOfNulls<Path>(11)
        val labels = ArrayList<Label>()
        repeat(r.number()) {
            val kind = r.number()
            val name = r.number()
            val ref = r.number()
            val path = roads[kind and 15] ?: Path().also { roads[kind and 15] = it }
            var x = 0f
            var y = 0f
            var longest = 0f
            var label: Label? = null
            for (i in 0 until r.number()) {
                val nx = x + r.signed()
                val ny = y + r.signed()
                if (i == 0) path.moveTo(nx, ny) else {
                    path.lineTo(nx, ny)
                    val len = hypot(nx - x, ny - y)
                    if (len > longest && (name != 0 || ref != 0)) {
                        longest = len
                        label = Label(name, ref, kind and 15, (x + nx) / 2, (y + ny) / 2, nx - x, ny - y)
                    }
                }
                x = nx; y = ny
            }
            label?.let { labels.add(it) }
        }
        return Tile(water, roads, labels.sortedBy { it.kind }).also { cache.put(key, it) }
    }

    /** Paints everything that sits under the car: land, water, roads, the route and the names. */
    fun paint(c: Canvas, w: Int, h: Int, v: View, p: Palette, smooth: Boolean, route: Route?, routeFrom: Int, goal: Spot?) {
        for (q in listOf(line, fill, letters)) q.isAntiAlias = smooth
        c.drawColor(p.land)
        val mpu = Units.metresPerUnit(v.y)
        val scale = (mpu / v.metresPerPixel).toFloat() // pixels to a map unit
        val level = when {
            v.metresPerPixel < 11 -> 0
            v.metresPerPixel < 130 -> 1
            else -> 2
        }
        val l = map.levels[level]
        val size = 1 shl l.shift

        // Squares that could be on screen, whichever way the map is turned.
        val angle = Math.toRadians(v.turn.toDouble())
        val corners = listOf(0f to 0f, w.toFloat() to 0f, 0f to h.toFloat(), w.toFloat() to h.toFloat()).map { (sx, sy) ->
            val dx = (sx - v.centreX) / scale
            val dy = (sy - v.centreY) / scale
            v.x + dx * cos(angle) - dy * sin(angle) to v.y + dx * sin(angle) + dy * cos(angle)
        }
        val c0 = ((corners.minOf { it.first } - l.x0) / size).toInt().coerceAtLeast(0)
        val c1 = ((corners.maxOf { it.first } - l.x0) / size).toInt().coerceAtMost(l.cols - 1)
        val r0 = ((corners.minOf { it.second } - l.y0) / size).toInt().coerceAtLeast(0)
        val r1 = ((corners.maxOf { it.second } - l.y0) / size).toInt().coerceAtMost(l.rows - 1)

        fun place(x: Double, y: Double) { // map units relative to x, y -> screen
            matrix.reset()
            matrix.postTranslate((x - v.x).toFloat(), (y - v.y).toFloat())
            matrix.postRotate(-v.turn)
            matrix.postScale(scale, scale)
            matrix.postTranslate(v.centreX, v.centreY)
        }

        val screen = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val box = RectF()
        class Placed(val tile: Tile, val x: Double, val y: Double)
        val tiles = ArrayList<Placed>()
        for (row in r0..r1) for (col in c0..c1) {
            val x = l.x0 + col.toDouble() * size
            val y = l.y0 + row.toDouble() * size
            place(x, y)
            box.set(0f, 0f, size.toFloat(), size.toFloat())
            matrix.mapRect(box)
            if (!RectF.intersects(box, screen)) continue
            tile(level, col, row).let { if (it !== empty) tiles.add(Placed(it, x, y)) }
        }

        fun each(draw: (Tile) -> Unit) {
            for (t in tiles) {
                c.save()
                place(t.x, t.y)
                c.concat(matrix)
                draw(t.tile)
                c.restore()
            }
        }

        fun strokes(kind: Int, colour: Int, width: Float) {
            line.color = colour
            line.strokeWidth = width / scale
            line.strokeCap = if (width > 2.5f) Paint.Cap.ROUND else Paint.Cap.BUTT
            each { t -> t.roads[kind]?.let { c.drawPath(it, line) } }
        }

        fill.color = p.water
        each { c.drawPath(it.water, fill) }
        strokes(RoadClass.RIVER, p.river, if (level == 0) 2.5f else 1f)
        strokes(RoadClass.RAIL, p.rail, 1f)
        strokes(RoadClass.FERRY, p.ferry, 1.2f)

        val close = v.metresPerPixel
        fun width(kind: Int): Float = when {
            level == 2 -> floatArrayOf(2.4f, 1.8f, 1f)[minOf(kind, 2)]
            level == 1 -> floatArrayOf(4f, 3.4f, 2.4f, 1.8f, 1f)[minOf(kind, 4)] * if (close > 50) 0.75f else 1f
            else -> {
                val base = floatArrayOf(9f, 8f, 7.5f, 7f, 6f, 5f, 4.5f, 3f)[minOf(kind, 7)]
                (base * when { close < 0.8 -> 1.7; close < 1.6 -> 1.3; close < 3 -> 1.0; close < 6 -> 0.7; else -> 0.45 }).toFloat()
            }
        }
        val least = when { close < 9 -> 7; close < 45 -> 4; close < 130 -> 3; close < 450 -> 2; else -> 1 }
        for (kind in least downTo 0) if (width(kind) > 2.2f) strokes(kind, p.casing, width(kind) + 1.6f)
        for (kind in least downTo 0) {
            val thin = width(kind) <= 2.2f && kind > RoadClass.PRIMARY
            strokes(kind, if (thin) p.casing else p.roads[kind], width(kind))
        }

        if (route != null) {
            // Points relative to the view's centre keep their precision as floats.
            val path = Path()
            var px = Float.NaN
            var py = 0f
            val gap = 1.5f / scale
            for (i in routeFrom.coerceAtLeast(0) until route.shape.size / 2) {
                val x = (route.shape[i * 2] - v.x).toFloat()
                val y = (route.shape[i * 2 + 1] - v.y).toFloat()
                if (px.isNaN()) path.moveTo(x, y)
                else if (abs(x - px) + abs(y - py) < gap && i < route.shape.size / 2 - 1) continue
                else path.lineTo(x, y)
                px = x; py = y
            }
            c.save()
            place(v.x, v.y)
            c.concat(matrix)
            line.strokeCap = Paint.Cap.ROUND
            val wide = if (level == 0) maxOf(5f, width(RoadClass.TERTIARY) * 0.8f) else 4f
            line.color = p.routeEdge; line.strokeWidth = (wide + 1.6f) / scale; c.drawPath(path, line)
            line.color = p.route; line.strokeWidth = wide / scale; c.drawPath(path, line)
            c.restore()
        }

        // ---- names, most important first; anything that would overlap is left out ----
        taken.clear()
        taken.add(RectF(v.centreX - 9, v.centreY - 9, v.centreX + 9, v.centreY + 9))
        fun screenAt(x: Double, y: Double): FloatArray {
            place(v.x, v.y)
            point[0] = (x - v.x).toFloat(); point[1] = (y - v.y).toFloat()
            matrix.mapPoints(point)
            return point
        }

        fun free(b: RectF): Boolean {
            if (!RectF.intersects(b, screen) || taken.any { RectF.intersects(it, b) }) return false
            taken.add(b)
            return true
        }

        fun write(s: String, x: Float, y: Float, size: Float, colour: Int) {
            letters.textSize = size
            letters.style = Paint.Style.STROKE; letters.strokeWidth = 2.6f; letters.color = p.halo
            letters.strokeJoin = Paint.Join.ROUND
            c.drawText(s, x, y, letters)
            letters.style = Paint.Style.FILL; letters.color = colour
            c.drawText(s, x, y, letters)
        }

        goal?.let {
            val (gx, gy) = screenAt(it.x.toDouble(), it.y.toDouble()).let { q -> q[0] to q[1] }
            // A chequered flag.
            fill.color = p.text
            c.drawRect(gx - 0.8f, gy - 20, gx + 0.8f, gy, fill)
            for (row in 0..2) for (col in 0..3) {
                fill.color = if ((row + col) % 2 == 0) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
                c.drawRect(gx + 1 + col * 4, gy - 20 + row * 4, gx + 5 + col * 4, gy - 16 + row * 4, fill)
            }
            taken.add(RectF(gx - 2, gy - 21, gx + 18, gy + 1))
        }

        val deepest = when { close < 6 -> 5; close < 25 -> 4; close < 45 -> 3; close < 110 -> 2; close < 330 -> 1; else -> 0 }
        val placed = HashSet<String>()
        for (t in map.places) {
            if (t.rank > deepest) break
            if (close > 600 && t.people < 150_000) continue
            val q = screenAt(t.spot.x.toDouble(), t.spot.y.toDouble())
            val x = q[0]
            val y = q[1]
            if (x < -60 || x > w + 60 || y < -10 || y > h + 10 || !placed.add(t.name)) continue
            val size = floatArrayOf(15f, 13f, 11.5f, 11f, 10.5f, 10f, 10f)[t.rank]
            letters.textSize = size
            val half = letters.measureText(t.name) / 2
            if (free(RectF(x - half - 2, y - size, x + half + 2, y + 3))) write(t.name, x - half, y, size, p.text)
        }

        val shields = HashMap<Int, ArrayList<Float>>()
        val named = HashMap<Int, Int>()
        for (kind in 0..RoadClass.RIVER) for (t in tiles) for (a in t.tile.labels) {
            if (a.kind != kind || kind in 8 until RoadClass.RIVER || (kind < 8 && kind > least)) continue
            place(t.x, t.y)
            point[0] = a.x; point[1] = a.y
            matrix.mapPoints(point)
            val x = point[0]
            val y = point[1]
            if (x < 0 || x > w || y < 0 || y > h) continue
            if (a.ref != 0 && kind <= RoadClass.TERTIARY && (kind <= RoadClass.TRUNK || close < 60)) {
                val near = shields.getOrPut(a.ref) { ArrayList() }
                val apart = (0 until near.size / 2).all { hypot(near[it * 2] - x, near[it * 2 + 1] - y) > 130 }
                val ref = map.string(a.ref)
                if (apart && ref.length <= 6) {
                    letters.textSize = 10f
                    letters.style = Paint.Style.FILL
                    val half = letters.measureText(ref) / 2 + 3
                    val b = RectF(x - half, y - 7, x + half, y + 6)
                    if (free(b)) {
                        near.add(x); near.add(y)
                        fill.color = p.shieldText; c.drawRoundRect(b, 3f, 3f, fill)
                        fill.color = p.shield; c.drawRoundRect(b.left + 1, b.top + 1, b.right - 1, b.bottom - 1, 2f, 2f, fill)
                        letters.color = p.shieldText
                        c.drawText(ref, x - half + 3, y + 3.5f, letters)
                        continue
                    }
                }
            }
            if (a.name == 0 || close > 5 && !(kind <= RoadClass.TERTIARY && close < 9)) continue
            if ((named[a.name] ?: 0) >= 2) continue
            val name = map.string(a.name)
            val size = if (kind <= RoadClass.TERTIARY) 11f else 10f
            letters.textSize = size
            val len = letters.measureText(name)
            point[0] = a.dx; point[1] = a.dy
            matrix.mapVectors(point)
            if (hypot(point[0], point[1]) < len * 0.55f) continue
            var tilt = atan2(point[1], point[0])
            if (abs(tilt) > Math.PI / 2) tilt += Math.PI.toFloat()
            val bw = (abs(cos(tilt)) * len + abs(sin(tilt)) * size) / 2
            val bh = (abs(sin(tilt)) * len + abs(cos(tilt)) * size) / 2
            if (!free(RectF(x - bw, y - bh, x + bw, y + bh))) continue
            named[a.name] = (named[a.name] ?: 0) + 1
            c.save()
            c.translate(x, y)
            c.rotate(Math.toDegrees(tilt.toDouble()).toFloat())
            write(name, -len / 2, size * 0.35f, size, if (kind == RoadClass.RIVER) p.waterText else p.text)
            c.restore()
        }
    }

    /** The car: an arrowhead, hollow when its position is out of date. */
    fun car(c: Canvas, x: Float, y: Float, turn: Float, live: Boolean) {
        val arrow = Path().apply { moveTo(0f, -13f); lineTo(9f, 10f); lineTo(0f, 5f); lineTo(-9f, 10f); close() }
        c.save()
        c.translate(x, y)
        c.rotate(turn)
        fill.color = if (live) 0xFF1746D1.toInt() else 0xFF9A9A9A.toInt()
        c.drawPath(arrow, fill)
        line.color = 0xFFFFFFFF.toInt(); line.strokeWidth = 1.6f
        c.drawPath(arrow, line)
        c.restore()
    }

    companion object {
        /** Zoom steps, by the length of the scale bar in metres. */
        val SCALES = intArrayOf(30, 50, 80, 120, 200, 300, 500, 800, 1200, 2000, 3000, 5000, 8000, 12000, 20000, 30000, 50000, 80000)
        private const val BAR = 60 // roughly how many pixels wide the scale bar is
        fun metresPerPixel(zoom: Int) = SCALES[zoom] / BAR.toDouble()
    }
}
