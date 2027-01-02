package com.example.davemaps

import android.graphics.Bitmap
import android.graphics.Canvas as Paper
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The pages behind the map. The one on top of the stack is showing; an empty stack is the map. */
private sealed class Page(val title: String) {
    class Menu : Page("WHERE TO?")
    class Private : Page("PRIVATE PLACES")
    class Position : Page("GPS COORDINATES")
    class Emergency : Page("EMERGENCY")
    /** One category of the emergency directory. It keeps its place in the list while another page is open. */
    class Listing(val category: String) : Page(category.substringBefore(" (").uppercase()) { var list = LazyListState() }
    class Limit : Page("SHOW PLACES")
    class Type(val towns: Boolean) : Page(if (towns) "TOWN OR CITY" else "STREET OR ADDRESS")
    class Pick(title: String, val find: () -> List<Found>) : Page(title)
    class Place(val f: Found) : Page("GO TO")
    class Name(val f: Found) : Page("NAME THIS PLACE")
    class Directions : Page("DIRECTIONS")
    class Setup : Page("SETUP")
    class About : Page("ABOUT")
}

private val Case = Color(0xFF23262B)
private val Ink = Color(0xFFF2F0E4)
private val Dim = Color(0xFFA9ADB3)
private val Banner = Color(0xFF0B6B32)
private val Amber = Color(0xFFFFC22E)
private const val LATEST = "https://github.com/daveskura/DaveMaps/releases/latest"
private val EVERYWHERE = "Everywhere" to Only()

class Ui(private val fixTrouble: () -> Unit, private val choosePrivate: () -> Unit, private val browse: (String) -> Unit) {
    private val pages = mutableStateListOf<Page>()

    // When the driver drags the map it stops following the car until CAR is pressed.
    private var looking by mutableStateOf<Pair<Double, Double>?>(null)
    private var pointedAt by mutableStateOf<Found?>(null)

    // What the emergency lists are limited to, and how that reads. Starts as everywhere each time the app starts.
    private var only by mutableStateOf(EVERYWHERE)

    fun back(): Boolean {
        if (pages.isNotEmpty()) { pages.removeAt(pages.lastIndex); return true }
        if (looking != null) { follow(); return true }
        return false
    }

    private fun open(p: Page) { pages.add(p) }
    private fun follow() { looking = null; pointedAt = null }

    /** Puts the flag on a place and the map around it. */
    private fun show(f: Found) {
        looking = f.spot.x.toDouble() to f.spot.y.toDouble()
        pointedAt = f
        pages.clear()
    }

    /** Where a typed address or town is looked for first: the middle of the map when looking elsewhere, or the car. */
    private val here get() = looking?.let { Spot(it.first.toInt(), it.second.toInt()) } ?: Nav.position

    @Composable
    fun Device() {
        BoxWithConstraints(Modifier.fillMaxSize().background(Case).windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth > maxHeight
            val page = pages.lastOrNull()
            when {
                page != null -> key(page) { Column { Heading(page.title); Show(page) } }
                wide -> Row {
                    Box(Modifier.weight(1f).fillMaxHeight()) { MapWindow() }
                    Column(Modifier.width(250.dp).fillMaxHeight().padding(6.dp), Arrangement.SpaceBetween) {
                        Top()
                        Column { Gauges(true); Spacer(Modifier.height(6.dp)); MainKeys() }
                    }
                }
                else -> Column {
                    Top()
                    Box(Modifier.weight(1f).fillMaxWidth()) { MapWindow() }
                    Gauges(false)
                    Box(Modifier.padding(6.dp)) { MainKeys() }
                }
            }
        }
    }

    // ---- the map page -------------------------------------------------------------------------

    @Composable
    private fun Top() {
        Nav.version
        val g = Nav.guide
        val km = Nav.metric.value
        val trouble = when {
            Nav.demo -> null
            !Nav.hasReceiver -> "NO GPS IN THIS DEVICE"
            !Nav.hasPermission -> "TAP TO ALLOW LOCATION"
            !Nav.switchedOn -> "LOCATION IS OFF - TAP TO FIX"
            !Nav.live -> "FINDING SATELLITES (${Nav.satellites} SEEN)"
            else -> null
        }
        Column {
            if (g != null) {
                Row(
                    Modifier.fillMaxWidth().background(Banner).clickable { open(Page.Directions()) }.padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TurnPicture(g.next, 58.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(Guide.distance(g.toNext, km), color = Ink, fontSize = 27.sp, fontWeight = FontWeight.Black)
                        Text(g.next.text, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, lineHeight = 20.sp, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                val s = Nav.status.ifEmpty { Nav.road.uppercase() }.ifEmpty { "DAVEMAPS" }
                Strip(s, Color(0xFF14171B), Ink, 19.sp)
            }
            if (trouble != null) {
                Box(Modifier.clickable(enabled = Nav.hasReceiver && !(Nav.hasPermission && Nav.switchedOn)) { fixTrouble() }) {
                    Strip(trouble, Amber, Color.Black, 14.sp)
                }
            } else if (Nav.demo) Strip("DEMO DRIVE - NOT YOUR REAL POSITION", Amber, Color.Black, 14.sp)
            else if (g != null && Nav.status.isNotEmpty()) Strip(Nav.status, Amber, Color.Black, 14.sp)
        }
    }

    @Composable
    private fun Strip(s: String, back: Color, ink: Color, size: TextUnit) {
        Text(
            s, Modifier.fillMaxWidth().background(back).padding(8.dp), color = ink, fontSize = size,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }

    @Composable
    private fun MapWindow() {
        Box(Modifier.fillMaxSize().clipToBounds()) {
            MapPicture()
            Column(Modifier.align(Alignment.CenterEnd).padding(8.dp), Arrangement.spacedBy(8.dp)) {
                Button("+", Modifier.size(54.dp), 26.sp, spoken = "Zoom in") { Nav.zoom-- }
                Button("−", Modifier.size(54.dp), 26.sp, spoken = "Zoom out") { Nav.zoom++ }
            }
            val aim = pointedAt
            if (looking != null) Column(Modifier.align(Alignment.BottomEnd).padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.End) {
                if (aim != null) Text(
                    listOf(aim.name, aim.detail).filter { it.isNotEmpty() }.joinToString("\n"),
                    Modifier.background(Case).padding(horizontal = 8.dp, vertical = 4.dp), color = Ink, fontSize = 14.sp,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.End, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (aim != null) Button("GO TO FLAG", Modifier.width(120.dp).height(48.dp), 14.sp) { open(Page.Place(aim)) }
                    Button("CAR", Modifier.width(76.dp).height(48.dp), 15.sp, spoken = "Back to the car") { follow() }
                }
            }
        }
    }

    @Composable
    private fun MapPicture() {
        val holder = remember { arrayOfNulls<Bitmap>(1) }
        val shown = remember { arrayOfNulls<View>(1) }
        val paint = remember { Paint() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The map is drawn for a screen about 360 pixels across, like the real thing.
            val cell = (constraints.maxWidth.coerceAtMost(constraints.maxHeight) / 360f).roundToInt().coerceAtLeast(1)
            fun spotAt(x: Float, y: Float): Pair<Double, Double>? = shown[0]?.let { v ->
                val k = v.metresPerPixel / Units.metresPerUnit(v.y)
                val dx = (x / cell - v.centreX) * k
                val dy = (y / cell - v.centreY) * k
                val a = Math.toRadians(v.turn.toDouble())
                v.x + dx * cos(a) - dy * sin(a) to v.y + dx * sin(a) + dy * cos(a)
            }
            Canvas(
                Modifier.fillMaxSize()
                    .pointerInput(cell) {
                        var pinch = 1f
                        detectTransformGestures { _, pan, zoom, _ ->
                            val v = shown[0] ?: return@detectTransformGestures
                            spotAt(v.centreX * cell - pan.x, v.centreY * cell - pan.y)?.let { (x, y) ->
                                val l = Nav.map.levels[0]
                                // Stay on the map, or between it and a flag that is off it.
                                val flag = pointedAt?.spot ?: Spot(l.x0, l.y0)
                                looking = x.coerceIn(minOf(l.x0, flag.x).toDouble(), maxOf(l.x0 + l.cols * 8192.0, flag.x.toDouble())) to
                                    y.coerceIn(minOf(l.y0, flag.y).toDouble(), maxOf(l.y0 + l.rows * 8192.0, flag.y.toDouble()))
                            }
                            pinch *= zoom
                            if (pinch > 1.45f) { Nav.zoom--; pinch = 1f } else if (pinch < 0.69f) { Nav.zoom++; pinch = 1f }
                        }
                    }
                    .pointerInput(cell) {
                        detectTapGestures(onLongPress = { at ->
                            val (x, y) = spotAt(at.x, at.y) ?: return@detectTapGestures
                            val v = shown[0]!!
                            looking = looking ?: (v.x to v.y)
                            val p = Spot(x.toInt(), y.toInt())
                            pointedAt = Found("Map point", "", p)
                            Nav.search({ Nav.router.snap(p)?.edge?.let(Nav.map::label).orEmpty() }) { road ->
                                if (pointedAt?.spot == p && road.isNotEmpty()) pointedAt = Found("Near $road", "Map point", p)
                            }
                        })
                    }
            ) {
                Nav.version
                val w = (size.width / cell).toInt() + 1
                val h = (size.height / cell).toInt() + 1
                val at = looking
                val ahead = Nav.headingUp.value && at == null
                val v = View(
                    at?.first ?: Nav.position.x.toDouble(), at?.second ?: Nav.position.y.toDouble(),
                    Painter.metresPerPixel(Nav.zoom), if (ahead) Nav.heading.toFloat() else 0f,
                    w / 2f, if (ahead) h * 0.7f else h / 2f,
                )
                shown[0] = v
                val colours = if (Nav.night.value) Palette.NIGHT else Palette.DAY
                val sharp = !Nav.classic.value
                fun draw(c: Paper) {
                    val g = Nav.guide
                    Nav.painter.paint(c, w, h, v, colours, sharp, g?.route, g?.point ?: 0, pointedAt?.spot ?: Nav.goal?.spot)
                    if (Nav.hasPosition) {
                        val k = Units.metresPerUnit(v.y) / v.metresPerPixel
                        val dx = (Nav.position.x - v.x) * k
                        val dy = (Nav.position.y - v.y) * k
                        val a = Math.toRadians(-v.turn.toDouble())
                        val x = v.centreX + (dx * cos(a) - dy * sin(a)).toFloat()
                        val y = v.centreY + (dx * sin(a) + dy * cos(a)).toFloat()
                        if (abs(x) < 5000 && abs(y) < 5000) Nav.painter.car(c, x, y, Nav.heading.toFloat() - v.turn, Nav.live)
                    }
                    furniture(c, h, v, colours, paint, sharp)
                }
                drawIntoCanvas { screen ->
                    val c = screen.nativeCanvas
                    if (sharp) {
                        c.save()
                        c.scale(cell.toFloat(), cell.toFloat())
                        draw(c)
                        c.restore()
                    } else {
                        val b = holder[0]?.takeIf { it.width == w && it.height == h }
                            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { holder[0] = it }
                        draw(Paper(b))
                        paint.isFilterBitmap = false
                        c.drawBitmap(b, null, Rect(0, 0, w * cell, h * cell), paint)
                    }
                }
            }
        }
    }

    /** Scale bar and north arrow. */
    private fun furniture(c: Paper, h: Int, v: View, p: Palette, q: Paint, smooth: Boolean) {
        q.isAntiAlias = smooth
        q.typeface = android.graphics.Typeface.DEFAULT_BOLD
        q.textSize = 11f
        val m = Painter.SCALES[Nav.zoom].toDouble()
        val miles = !Nav.metric.value
        val s = if (miles) Guide.distance(m, false) else if (m < 1000) "${m.toInt()} m" else if (m % 1000 == 0.0) "${(m / 1000).toInt()} km" else "${m / 1000} km"
        val len = (m / v.metresPerPixel).toFloat()
        q.color = p.halo
        c.drawRect(5f, h - 26f, 13 + len, h - 5f, q)
        q.color = p.text
        c.drawText(s, 9f, h - 14f, q)
        c.drawRect(9f, h - 10f, 9 + len, h - 8f, q)
        c.drawRect(9f, h - 13f, 10.5f, h - 8f, q)
        c.drawRect(7.5f + len, h - 13f, 9 + len, h - 8f, q)
        c.save()
        c.translate(20f, 20f)
        q.color = p.halo
        c.drawCircle(0f, 0f, 14f, q)
        c.rotate(-v.turn)
        q.color = 0xFFD02020.toInt()
        c.drawPath(android.graphics.Path().apply { moveTo(0f, -13f); lineTo(4f, -3f); lineTo(-4f, -3f); close() }, q)
        q.color = p.text
        c.drawText("N", -4f, 8f, q)
        c.restore()
    }

    @Composable
    private fun Gauges(tall: Boolean) {
        Nav.version
        val g = Nav.guide
        val km = Nav.metric.value
        val pace = (Nav.speed * if (km) 3.6 else 2.23694).roundToInt()
        val limit = (Nav.speedLimit / if (km) 1.0 else 1.609344).roundToInt()
        val over = Nav.live && limit > 0 && pace > limit + 3
        val clock = SimpleDateFormat("h:mm", Locale.US)
        val cells: List<Triple<String, String, Color>> = listOf(
            Triple(if (km) "KM/H" else "MPH", if (Nav.live) "$pace" else "--", if (over) Color(0xFFFF6A55) else Ink),
            Triple("LIMIT", if (limit > 0) "$limit" else "--", Ink),
        ) + if (g != null) listOf(
            Triple("ARRIVE", clock.format(Date(System.currentTimeMillis() + (g.secondsLeft * 1000).toLong())), Amber),
            Triple("TO GO", Guide.distance(g.metresLeft, km), Amber),
        ) else listOf(
            Triple("TIME", clock.format(Date()), Ink),
            Triple("SATS", "${Nav.satellitesUsed}", Ink),
        )
        val rows = if (tall) cells.chunked(2) else listOf(cells)
        Column(Modifier.background(Color(0xFF0D0F12))) {
            for (row in rows) Row(Modifier.fillMaxWidth()) {
                for ((label, value, colour) in row) Column(
                    Modifier.weight(1f).border(1.dp, Color(0xFF33383F)).padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(label, color = Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(value, color = colour, fontSize = 21.sp, fontWeight = FontWeight.Black, maxLines = 1)
                }
            }
        }
    }

    @Composable
    private fun MainKeys() {
        Nav.version
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button("FIND", Modifier.weight(1f).height(58.dp)) { open(Page.Menu()) }
            if (Nav.goal != null) Button("STOP", Modifier.weight(1f).height(58.dp)) { Nav.cancel() }
            Button("SETUP", Modifier.weight(1f).height(58.dp)) { open(Page.Setup()) }
        }
    }

    // ---- the other pages ----------------------------------------------------------------------

    @Composable
    private fun Heading(title: String) {
        Row(Modifier.fillMaxWidth().background(Color(0xFF14171B)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Button("◄ BACK", Modifier.width(96.dp).height(46.dp), 15.sp) { back() }
            Text(title, Modifier.weight(1f), color = Amber, fontSize = 18.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Button("MAP", Modifier.width(70.dp).height(46.dp), 15.sp) { pages.clear() }
        }
    }

    @Composable
    private fun Show(p: Page) = when (p) {
        is Page.Menu -> MenuPage()
        is Page.Private -> PrivatePage()
        is Page.Position -> PositionPage()
        is Page.Emergency -> EmergencyPage()
        is Page.Listing -> ListingPage(p)
        is Page.Limit -> LimitPage()
        is Page.Type -> TypePage(p.towns)
        is Page.Pick -> PickPage(p.find)
        is Page.Place -> PlacePage(p.f)
        is Page.Name -> NamePage(p.f)
        is Page.Directions -> DirectionsPage()
        is Page.Setup -> SetupPage()
        is Page.About -> AboutPage()
    }

    @Composable
    private fun MenuPage() {
        Nav.version
        val near = Nav.position
        fun poi(kind: Int) = { Nav.map.nearestPois(kind, near, 40).map { Found(it.first, "", it.second) } }
        val items: List<Pair<String, () -> Unit>> = listOf(
            "ADDRESS" to { open(Page.Type(false)) },
            "TOWN" to { open(Page.Type(true)) },
            "COORDINATES" to { open(Page.Position()) },
            "HOME" to {
                (Nav.home ?: Nav.privatePlaces.find { it.place.name.equals("home", true) }?.found)?.let { open(Page.Place(it)) }
                    ?: open(Page.Pick("NO HOME SET YET") { emptyList() })
            },
            "PRIVATE" to { open(Page.Private()) },
            "SAVED" to { open(Page.Pick("SAVED PLACES") { Nav.saved }) },
            "RECENT" to { open(Page.Pick("RECENT") { Nav.recent }) },
            "GAS" to { open(Page.Pick("GAS NEARBY", poi(0))) },
            "FOOD" to { open(Page.Pick("FOOD NEARBY", poi(1))) },
            "LODGING" to { open(Page.Pick("LODGING NEARBY", poi(2))) },
            "HOSPITAL" to { open(Page.Pick("HOSPITALS NEARBY", poi(3))) },
            "PHARMACY" to { open(Page.Pick("PHARMACIES NEARBY", poi(4))) },
        )
        BoxWithConstraints {
            val across = if (maxWidth > maxHeight) 4 else 2
            LazyColumn(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item { Button("EMERGENCY", Modifier.fillMaxWidth().height(64.dp), 20.sp, Color(0xFF9E1B1B)) { open(Page.Emergency()) } }
                itemsIndexed(items.chunked(across)) { _, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((label, act) in row) Button(label, Modifier.weight(1f).height(76.dp), 18.sp, onPress = act)
                        repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }

    /** Coordinates as somewhere to go, with the nearest road to show whether they were typed right. */
    private fun atPosition(spot: Spot, at: String): Found {
        val road = Nav.router.snap(spot)?.edge?.let(Nav.map::label).orEmpty()
        val l = Nav.map.levels[0]
        val covered = spot.x in l.x0..l.x0 + l.cols * 8192 && spot.y in l.y0..l.y0 + l.rows * 8192
        return Found(at, if (!covered) "Outside the area this map covers" else if (road.isEmpty()) "No named road nearby" else "Near $road", spot, at = at)
    }

    @Composable
    private fun PositionPage() {
        var typed by remember { mutableStateOf("") }
        var found by remember { mutableStateOf<Found?>(null) }
        val spot = anySpotFrom(typed)
        val at = exactly(typed).orEmpty()
        // The flag goes up at once; what is nearby only fills in its label.
        fun go() {
            val s = spot ?: return
            show(found?.takeIf { it.at == at } ?: Found(at, "", s, at = at))
            Nav.search({ atPosition(s, at) }) { if (pointedAt?.at == it.at) pointedAt = it }
        }
        LaunchedEffect(at) {
            found = null
            if (spot != null) Nav.search({ atPosition(spot, at) }) { if (exactly(typed) == it.at) found = it }
        }
        Column {
            Field(typed, ::go) { typed = it }
            if (spot == null) Note((if (typed.isBlank()) "" else "Two numbers are needed, up to 90 and up to 180.\n\n") + "Latitude first, then longitude, like\n43.4516, -80.4925\nor  N 43 27.096 W 80 29.550\nor  43 27 05.8 N 80 29 33.0 W")
            else ShowKey(::go)
            Results(listOfNotNull(found))
        }
    }

    @Composable
    private fun PrivatePage() {
        val all = Nav.privatePlaces
        val lost = all.filter { it.found == null }
        Column {
            if (Nav.privateTrouble.isNotEmpty()) Note("The file could not be loaded.\n${Nav.privateTrouble}")
            if (all.isEmpty()) Note("Nothing loaded on this phone.\nUse SETUP, PRIVATE PLACES, LOAD.")
            if (lost.isNotEmpty()) Note("Address not found, so add lat and lon to the file:\n" + lost.joinToString("\n") { it.place.name })
            Results(all.mapNotNull { it.found })
        }
    }

    @Composable
    private fun EmergencyPage() {
        LazyColumn(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Note("Call 911 if you can. Hours and access may have changed since this list was made in the winter of 2026-27.") }
            item { LimitKey() }
            itemsIndexed(Nav.emergency.categories) { _, c ->
                Button(c, Modifier.fillMaxWidth().height(56.dp), 16.sp) { open(Page.Listing(c)) }
            }
        }
    }

    /** Shows what the lists are limited to, in green when something is being left out. */
    @Composable
    private fun LimitKey() =
        Button("SHOW: ${only.first.uppercase()} ▼", Modifier.fillMaxWidth().height(56.dp), 17.sp, if (only === EVERYWHERE) null else Banner) { open(Page.Limit()) }

    @Composable
    private fun ListingPage(p: Page.Listing) {
        val found = remember(only) { Nav.emergency.nearest(p.category, Nav.position, only.second) }
        Column {
            Box(Modifier.padding(6.dp)) { LimitKey() }
            if (found.isEmpty()) {
                val next = remember { Nav.emergency.nearest(p.category, Nav.position).first() }
                Note("None listed here. The nearest is ${next.name}, ${Guide.distance(Units.metres(Nav.position, next.spot), Nav.metric.value)} away in a straight line.")
                Button("SHOW EVERYWHERE", Modifier.fillMaxWidth().padding(6.dp).height(56.dp)) { only = EVERYWHERE }
            } else Results(found, p.list)
        }
    }

    @Composable
    private fun LimitPage() {
        val km = Nav.metric.value
        val near = listOf(5, 10, 25, 50, 100, 200).map { "Within $it ${if (km) "km" else "miles"}" to Only(metres = it * if (km) 1000.0 else 1609.344) }
        fun towns(l: List<String>) = l.map { (if (it == "Toronto") "Toronto (central)" else it) to Only(town = it) }
        val groups = remember(km) {
            listOf("" to near, "NEAREST TOWNS" to towns(Nav.emergency.townsNear(Nav.position, 8)), "ALL TOWNS, A TO Z" to towns(Nav.emergency.towns))
        }
        fun choose(o: Pair<String, Only>) {
            only = o
            pages.filterIsInstance<Page.Listing>().forEach { it.list = LazyListState() }
            back()
        }
        LazyColumn(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Button("EVERYWHERE", Modifier.fillMaxWidth().height(56.dp), 17.sp) { choose(EVERYWHERE) } }
            for ((title, group) in groups) {
                if (title.isNotEmpty()) item { Small(title) }
                itemsIndexed(group.chunked(2)) { _, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (o in row) Button(o.first, Modifier.weight(1f).height(56.dp), 16.sp) { choose(o) }
                        if (row.size < 2) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }

    /** What the directory says about who may use a place, in a colour to match. */
    @Composable
    private fun Access(e: Entry, size: TextUnit) {
        val back = when (e.level) {
            Entry.Level.DANGER -> Color(0xFFD12B2B)
            Entry.Level.CAUTION -> Amber
            Entry.Level.FINE -> Color(0xFF17924A)
        }
        Text(
            e.access + if (e.unconfirmed) "  -  UNCONFIRMED" else "",
            Modifier.padding(vertical = 3.dp).background(back).padding(horizontal = 7.dp, vertical = 2.dp),
            color = if (e.level == Entry.Level.CAUTION) Color.Black else Color.White, fontSize = size, fontWeight = FontWeight.Black,
        )
    }

    @Composable
    private fun TypePage(towns: Boolean) {
        var typed by remember { mutableStateOf("") }
        var found by remember { mutableStateOf<List<Found>>(emptyList()) }
        var searched by remember { mutableStateOf("") }
        val near = remember { here }
        val page = remember { pages.last() }
        fun look(then: (List<Found>) -> Unit) {
            val asked = typed
            Nav.search({
                val spot = anySpotFrom(asked)
                when {
                    spot != null -> listOf(atPosition(spot, exactly(asked)!!))
                    towns -> Nav.finder.towns(asked, near)
                    else -> Nav.finder.streets(asked, near).ifEmpty { Nav.finder.closest(asked, near) }
                }
            }) {
                if (typed == asked) { found = it; searched = asked; then(it) }
            }
        }
        // Searches again, as the list may be behind the typing.
        fun go() = look { all -> if (pages.lastOrNull() === page) all.firstOrNull()?.let(::show) }
        LaunchedEffect(typed) {
            kotlinx.coroutines.delay(200) // wait for a pause in the typing
            look {}
        }
        Column {
            Field(typed, ::go) { typed = it }
            if (typed.isNotBlank()) ShowKey(::go)
            if (typed.isBlank()) Note(if (towns) "Type the start of a name, like  STRAT" else "Type any part, like  KING ST W HAMILTON\nor with a number:  240 KING ST W KITCHENER")
            else if (found.isEmpty() && searched == typed) Note("NOT FOUND ON THIS MAP.\nCheck the spelling, add the town, or type its GPS coordinates.")
            Results(found)
        }
    }

    @Composable
    private fun ShowKey(onPress: () -> Unit) =
        Button("SHOW ON MAP", Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp).height(56.dp), 20.sp, Banner, onPress = onPress)

    @Composable
    private fun Field(value: String, onEnter: () -> Unit, onChange: (String) -> Unit) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().padding(8.dp).background(Color(0xFFF3EBCB)).border(2.dp, Amber).padding(12.dp).focusRequester(focus),
            singleLine = true,
            textStyle = TextStyle(Color.Black, 21.sp, FontWeight.Bold),
            cursorBrush = SolidColor(Color.Black),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onEnter() }),
        )
    }

    @Composable
    private fun Note(s: String) =
        Text(s, Modifier.fillMaxWidth().padding(18.dp), color = Dim, fontSize = 16.sp, textAlign = TextAlign.Center)

    @Composable
    private fun Part(s: String) =
        Text(s, Modifier.padding(top = 10.dp), color = Amber, fontSize = 19.sp, fontWeight = FontWeight.Bold)

    @Composable
    private fun Small(s: String) = Text(s, color = Ink, fontSize = 15.sp)

    @Composable
    private fun PickPage(find: () -> List<Found>) {
        Nav.version // a place may just have been forgotten
        var found by remember { mutableStateOf<List<Found>?>(null) }
        LaunchedEffect(Unit) { Nav.search(find) { found = it } }
        if (found?.isEmpty() == true) Note("NOTHING HERE YET.\nFind a place, then choose SAVE or SET AS HOME.")
        Results(found.orEmpty())
    }

    /** Distances are always from the car, as on the page for each place. */
    @Composable
    private fun Results(found: List<Found>, list: LazyListState = remember { LazyListState() }) {
        val near = remember(found) { Nav.position }
        val km = Nav.metric.value
        LazyColumn(Modifier.fillMaxSize(), list) {
            if (found.isNotEmpty()) item {
                Text(
                    "Distances are in a straight line. The drive is longer.",
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), color = Dim, fontSize = 14.sp,
                )
            }
            itemsIndexed(found) { i, f ->
                Row(
                    Modifier.fillMaxWidth().background(if (i % 2 == 0) Color(0xFF2C3036) else Case)
                        .clickable { open(Page.Place(f)) }.padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        if (f.detail.isNotEmpty()) Text(f.detail, color = Dim, fontSize = 14.sp)
                        f.info?.let { Access(it, 13.sp) }
                    }
                    Text(Guide.distance(Units.metres(near, f.spot), km), color = Amber, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    @Composable
    private fun PlacePage(f: Found) {
        Nav.version
        LazyColumn(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Nav.version
                Text(f.name, color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Black)
                Text(
                    listOf(f.detail, Guide.distance(Units.metres(Nav.position, f.spot), Nav.metric.value) + " in a straight line")
                        .filter { it.isNotEmpty() }.joinToString("  -  "),
                    color = Dim, fontSize = 15.sp,
                )
                if (f.name != f.at) Text("GPS " + f.at, color = Dim, fontSize = 15.sp)
                if (!Nav.hasPosition) Note("No GPS position yet, so the route will start from downtown Toronto.")
                else if (!Nav.live) Note("No GPS signal right now. The route will start from your last known position.")
            }
            val note = f.note.ifEmpty { Nav.privatePlaces.find { it.found?.spot == f.spot }?.found?.note.orEmpty() }
            if (note.isNotEmpty()) item { Text(note, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            val e = f.info ?: Nav.emergency.at(f)
            if (e != null) item {
                Column {
                    Access(e, 20.sp)
                    for ((label, value) in listOf("Phone" to e.phone, "Hours" to e.hours, "Note" to e.notes)) {
                        if (value.isNotEmpty()) Text("$label: $value", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("Source: ${e.source}. ${e.confidence}.", color = Dim, fontSize = 13.sp)
                }
            }
            item { Button("GO!", Modifier.fillMaxWidth().height(72.dp), 26.sp, Banner) { Nav.go(f); pages.clear(); follow() } }
            item {
                Button("SHOW ON MAP", Modifier.fillMaxWidth().height(56.dp)) { show(f) }
            }
            if (f.street >= 0) item {
                Button("PICK A CROSS STREET", Modifier.fillMaxWidth().height(56.dp)) {
                    open(Page.Pick("CROSS STREETS") { Nav.finder.crossStreets(f.street) })
                }
            }
            item {
                if (Nav.saved.any { it.spot == f.spot }) Button("FORGET", Modifier.fillMaxWidth().height(56.dp)) { Nav.forget(f); pages.clear() }
                else Button("SAVE", Modifier.fillMaxWidth().height(56.dp)) { open(Page.Name(f)) }
            }
            item {
                val isHome = Nav.home?.spot == f.spot
                Button(if (isHome) "THIS IS HOME" else "SET AS HOME", Modifier.fillMaxWidth().height(56.dp)) { Nav.home = f }
            }
        }
    }

    @Composable
    private fun NamePage(f: Found) {
        var name by remember { mutableStateOf(f.name) }
        Column {
            fun save() { Nav.save(f, name); back() }
            Field(name, ::save) { name = it.take(40) }
            Button("SAVE", Modifier.fillMaxWidth().padding(8.dp).height(60.dp)) { save() }
        }
    }

    @Composable
    private fun DirectionsPage() {
        Nav.version
        val g = Nav.guide ?: return Note("NO ROUTE")
        val km = Nav.metric.value
        val steps = g.route.steps
        val now = steps.indexOf(g.next)
        Column {
            Row(Modifier.fillMaxWidth().padding(10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("${Guide.distance(g.route.length, km)}   ${Guide.duration(g.route.duration)}", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Black)
                Button(if (Nav.demo) "STOP DEMO" else "DEMO DRIVE", Modifier.width(130.dp).height(46.dp), 14.sp) { Nav.toggleDemo(); if (Nav.demo) { pages.clear(); follow() } }
            }
            LazyColumn {
                itemsIndexed(steps) { i, s ->
                    Row(
                        Modifier.fillMaxWidth().background(if (i == now) Banner else if (i % 2 == 0) Color(0xFF2C3036) else Case)
                            .clickable {
                                looking = g.route.shape[s.point * 2].toDouble() to g.route.shape[s.point * 2 + 1].toDouble()
                                Nav.zoom = minOf(Nav.zoom, 3)
                                pages.clear()
                            }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}.", Modifier.width(38.dp), color = Dim, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        TurnPicture(s, 34.dp)
                        Text(s.text, Modifier.weight(1f).padding(horizontal = 10.dp), color = if (i < now) Dim else Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        steps.getOrNull(i + 1)?.let { Text(Guide.distance(it.at - s.at, km), color = Amber, fontSize = 14.sp) }
                    }
                }
            }
        }
    }

    @Composable
    private fun SetupPage() {
        Nav.version
        LazyColumn(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(Nav.settings) { _, s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, Modifier.weight(1f).padding(start = 6.dp), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Button(if (s.value) s.on else s.off, Modifier.width(130.dp).height(52.dp)) { s.flip() }
                }
            }
            item {
                val count = Nav.privatePlaces.size
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        Text("Private places", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(Nav.privateTrouble.ifEmpty { "$count on this phone only" }, color = if (Nav.privateTrouble.isEmpty()) Dim else Amber, fontSize = 14.sp)
                    }
                    if (count > 0) Button("REMOVE", Modifier.width(100.dp).height(52.dp), 15.sp) { Nav.forgetPrivate() }
                    Button("LOAD", Modifier.width(90.dp).height(52.dp), 15.sp) { choosePrivate() }
                }
            }
            item { Button("ABOUT DAVEMAPS", Modifier.fillMaxWidth().height(56.dp)) { open(Page.About()) } }
            item {
                Nav.version
                Note(
                    "Satellites: ${Nav.satellitesUsed} used, ${Nav.satellites} seen\n\n" +
                        "Map of ${Nav.map.date}, from OpenStreetMap\n© OpenStreetMap contributors (ODbL)\n\n" +
                        "The map may be wrong or out of date. Obey signs, and set your route before driving."
                )
            }
        }
    }

    @Composable
    private fun AboutPage() {
        val about = Nav.about
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text("DaveMaps ${Nav.appVersion}", color = Ink, fontSize = 27.sp, fontWeight = FontWeight.Black) }
            item { Button("SEE THE LATEST VERSION", Modifier.fillMaxWidth().height(60.dp), 18.sp, Banner) { browse(LATEST) } }
            item { Small("Opens your web browser, which needs the internet. DaveMaps itself never goes online, so it cannot tell you about updates.\n$LATEST") }
            item { Part("Emergency directory") }
            item { Small("%,d places. Last checked:".format(Locale.CANADA, Nav.emergency.entries.size)) }
            itemsIndexed(about.checked) { _, s -> Small(s) }
            item { Small("Hours and places change, so call first where you can.") }
            item { Part("Map") }
            item { Small("Map of ${Nav.map.date}. It may be wrong or out of date.") }
            item { Part("Credits") }
            item { Small("Map © OpenStreetMap contributors, Open Database Licence, openstreetmap.org/copyright. The emergency directory also uses the sources below. None of them endorses this app.") }
            itemsIndexed(about.credits) { _, s -> Small(s) }
            item { Small("App © 2026 Dave Skura, MIT licence. Full credits: github.com/daveskura/DaveMaps") }
        }
    }

    // ---- parts --------------------------------------------------------------------------------

    @Composable
    private fun Button(
        label: String, modifier: Modifier, size: TextUnit = 17.sp, colour: Color? = null, spoken: String = label, onPress: () -> Unit,
    ) {
        val shape = RoundedCornerShape(8.dp)
        Box(
            modifier.clip(shape)
                .background(Brush.verticalGradient(if (colour != null) listOf(lerp(colour, Color.White, 0.18f), colour) else listOf(Color(0xFF5A616B), Color(0xFF343940))))
                .border(2.dp, Color(0xFF14171B), shape)
                .clickable(onClickLabel = spoken, role = Role.Button, onClick = onPress),
            contentAlignment = Alignment.Center,
        ) { Text(label, color = Ink, fontSize = size, fontWeight = FontWeight.Black, maxLines = 1, textAlign = TextAlign.Center) }
    }

    @Composable
    private fun TurnPicture(s: Step, size: Dp) = Canvas(Modifier.size(size)) { turnPicture(s) }

    private fun DrawScope.turnPicture(s: Step) = scale(size.width / 24f, Offset.Zero) {
        val pen = Stroke(3.6f, cap = StrokeCap.Butt, join = StrokeJoin.Round)
        fun head(x: Float, y: Float, turn: Float) = rotate(turn, Offset(x, y)) {
            drawPath(Path().apply { moveTo(x, y - 6); lineTo(x + 5.5f, y + 1); lineTo(x - 5.5f, y + 1); close() }, Ink)
        }

        fun bent(degrees: Float) { // up from the bottom, then off at an angle
            val a = Math.toRadians(degrees.toDouble())
            val x = 12f - sin(a).toFloat() * 3
            val ex = x + sin(a).toFloat() * 7
            val ey = 13f - cos(a).toFloat() * 7
            drawPath(Path().apply { moveTo(x, 23f); lineTo(x, 13f); lineTo(ex, ey) }, Ink, style = pen)
            head(ex, ey, degrees)
        }
        when (s.turn) {
            Turn.START, Turn.CONTINUE -> bent(0f)
            Turn.SLIGHT_LEFT, Turn.KEEP_LEFT -> bent(-40f)
            Turn.LEFT -> bent(-90f)
            Turn.SHARP_LEFT -> bent(-135f)
            Turn.SLIGHT_RIGHT, Turn.KEEP_RIGHT, Turn.EXIT, Turn.RAMP -> bent(40f)
            Turn.RIGHT -> bent(90f)
            Turn.SHARP_RIGHT -> bent(135f)
            Turn.U_TURN -> {
                drawPath(Path().apply { moveTo(17f, 23f); lineTo(17f, 9f); cubicTo(17f, 2f, 7f, 2f, 7f, 9f); lineTo(7f, 15f) }, Ink, style = pen)
                head(7f, 15f, 180f)
            }
            Turn.ROUNDABOUT -> {
                drawCircle(Ink, 5.5f, Offset(12f, 11f), style = Stroke(3f))
                drawPath(Path().apply { moveTo(12f, 23f); lineTo(12f, 16f) }, Ink, style = pen)
                head(19.5f, 8f, 60f)
            }
            Turn.FERRY -> {
                drawPath(Path().apply { moveTo(2f, 14f); lineTo(22f, 14f); lineTo(18f, 20f); lineTo(6f, 20f); close() }, Ink)
                drawRect(Ink, Offset(8f, 7f), Size(8f, 6f))
            }
            Turn.ARRIVE -> for (row in 0..3) for (col in 0..4) drawRect(
                if ((row + col) % 2 == 0) Color.Black else Color.White,
                Offset(4f + col * 3.4f, 3f + row * 3.4f), Size(3.4f, 3.4f),
            ).also { if (row == 0 && col == 0) drawRect(Ink, Offset(2.5f, 2f), Size(1.5f, 21f)) }
        }
    }
}
