package com.example.davemaps

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.abs

/** These run on the PC against the real map that ships in the app. */
class MapTest {
    companion object {
        val map by lazy {
            val f = File("src/main/assets/ontario.map")
            RandomAccessFile(f, "r").use { MapFile(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())) }
        }
        val router by lazy { Router(map) }
        val finder by lazy { Finder(map) }

        val TORONTO = Units.spot(43.6453, -79.3806)      // Union Station
        val OTTAWA = Units.spot(45.4236, -75.7009)       // Parliament Hill
        val WINDSOR = Units.spot(42.3173, -83.0389)      // downtown
        val KITCHENER = Units.spot(43.4516, -80.4925)    // King and Queen
        val HAMILTON = Units.spot(43.2557, -79.8711)     // King and James
        val BURLINGTON = Units.spot(43.3255, -79.7990)
        val MARKHAM = Units.spot(43.8561, -79.3370)
        val THUNDER_BAY = Units.spot(48.3822, -89.2461)  // downtown Fort William
        val KENORA = Units.spot(49.7670, -94.4894)
        val SAULT = Units.spot(46.5136, -84.3358)
        val TIMMINS = Units.spot(48.4758, -81.3305)
    }

    private fun drive(from: Spot, to: Spot, avoid: Avoid = Avoid()): Route {
        val t = System.nanoTime()
        val r = router.route(from, to, "the end", null, avoid)
        assertNotNull("no route", r)
        println("%.1f km, %s, %d steps, found in %d ms".format(r!!.length / 1000, Guide.duration(r.duration), r.steps.size, (System.nanoTime() - t) / 1_000_000))
        return r
    }

    private fun km(r: Route) = r.length / 1000

    @Test fun positionsSurviveTheRoundTrip() {
        assertEquals(43.6532, Units.lat(Units.spot(43.6532, -79.3832).y), 1e-5)
        assertEquals(-79.3832, Units.lon(Units.spot(43.6532, -79.3832).x), 1e-5)
        // Toronto to Ottawa is about 352 km as the crow flies.
        assertEquals(352.0, Units.metres(TORONTO, OTTAWA) / 1000, 4.0)
    }

    @Test fun shapesRunBetweenTheirJunctions() {
        for (d in 0 until map.edgeCount * 2 step 9973) {
            val s = map.shape(d)
            assertEquals(map.node(map.tail(d)), Spot(s[0], s[1]))
            assertEquals(map.node(map.head(d)), Spot(s[s.size - 2], s[s.size - 1]))
            val back = map.shape(d xor 1).toList().chunked(2).reversed().flatten().toIntArray()
            assertArrayEquals(s, back)
            val long = (0 until s.size / 2 - 1).sumOf { Units.metres(Spot(s[it * 2], s[it * 2 + 1]), Spot(s[it * 2 + 2], s[it * 2 + 3])) }
            assertTrue("edge ${d / 2}: $long vs ${map.metres(d / 2)}", abs(long - map.metres(d / 2)) < 5 + long * 0.1)
        }
    }

    @Test fun knownTripsHaveSensibleLengths() {
        // Road distances and times as commonly given for these trips.
        drive(KITCHENER, HAMILTON).let { assertTrue("${km(it)}", km(it) in 55.0..75.0); assertTrue(it.duration / 60 in 40.0..75.0) }
        drive(TORONTO, OTTAWA).let { assertTrue("${km(it)}", km(it) in 395.0..470.0); assertTrue(it.duration / 3600 in 3.7..5.5) }
        drive(WINDSOR, OTTAWA).let { assertTrue("${km(it)}", km(it) in 740.0..830.0); assertTrue(it.duration / 3600 in 7.0..9.5) }
    }

    @Test fun northernTripsHaveSensibleLengths() {
        drive(SAULT, THUNDER_BAY).let { assertTrue("${km(it)}", km(it) in 670.0..740.0); assertTrue(it.duration / 3600 in 7.0..9.5) }
        drive(THUNDER_BAY, KENORA).let { assertTrue("${km(it)}", km(it) in 460.0..520.0); assertTrue(it.duration / 3600 in 4.7..7.0) }
        drive(TORONTO, TIMMINS).let { assertTrue("${km(it)}", km(it) in 650.0..740.0); assertTrue(it.duration / 3600 in 6.5..9.5) }
        drive(WINDSOR, KENORA).let { assertTrue("${km(it)}", km(it) in 2050.0..2400.0) } // the longest drive in the province
        assertEquals("Moosonee", finder.towns("moosonee", TORONTO).first().name)
        for ((q, town) in listOf("arthur st w thunder bay" to "Thunder Bay", "queen st e sault ste marie" to "Sault Ste. Marie", "algonquin blvd e timmins" to "Timmins")) {
            val f = finder.streets(q, TORONTO).first()
            assertTrue("$q: ${f.name}, ${f.detail}", town in f.detail)
        }
    }

    @Test fun routesObeyTheRules() {
        for ((a, b) in listOf(KITCHENER to HAMILTON, HAMILTON to TORONTO, TORONTO to MARKHAM)) {
            val r = drive(a, b)
            val edges = r.edges.toList().fold(ArrayList<Int>()) { l, e -> if (l.lastOrNull() != e) l.add(e); l }.dropLast(0)
            var at = -1
            var before = -1
            for ((x, y) in edges.zipWithNext()) {
                val d = listOf(x * 2, x * 2 + 1).first { d -> (at < 0 || map.tail(d) == at) && map.head(d) in listOf(map.tail(y * 2), map.head(y * 2)) }
                assertTrue("wrong way on ${map.label(x)}", map.canDrive(d))
                if (before >= 0) assertFalse("banned turn onto ${map.label(x)}", map.turnBanned(before, d))
                at = map.head(d)
                before = d
            }
        }
    }

    @Test fun tollRoadsCanBeAvoided() {
        fun tolls(r: Route) = r.edges.any { map.has(it, EdgeFlag.TOLL) }
        assertTrue("the 407 should be quickest", tolls(drive(BURLINGTON, MARKHAM)))
        assertFalse(tolls(drive(BURLINGTON, MARKHAM, Avoid(tolls = true))))
    }

    @Test fun highwaysCanBeAvoided() {
        val r = drive(KITCHENER, HAMILTON, Avoid(highways = true))
        assertEquals(0, r.edges.count { map.roadClass(it) == RoadClass.MOTORWAY })
    }

    @Test fun directionsReadLikeDirections() {
        for ((a, b) in listOf(KITCHENER to HAMILTON, TORONTO to OTTAWA)) {
            val r = drive(a, b, Avoid(tolls = true))
            r.steps.zipWithNext().forEach { (s, n) -> println("   ${s.text}  [${Guide.distance(n.at - s.at, true)}]") }
            println("   ${r.steps.last().text} ${r.steps.last().detail}")
            assertEquals(Turn.START, r.steps.first().turn)
            assertEquals(Turn.ARRIVE, r.steps.last().turn)
            assertTrue(r.steps.zipWithNext().all { (s, n) -> n.at >= s.at })
            assertTrue("${r.steps.size} steps", r.steps.size in 4..45)
        }
    }

    @Test fun guideFollowsARouteToItsEnd() {
        val r = drive(KITCHENER, HAMILTON)
        val g = Guide(r, true)
        val said = ArrayList<String>()
        var at = 0.0
        while (at < r.length) {
            val k = r.metres.indexOfLast { it <= at }.coerceAtMost(r.metres.size - 2)
            val t = (at - r.metres[k]) / (r.metres[k + 1] - r.metres[k])
            // Up to 8 m off to one side, like a real receiver.
            val p = Spot((r.shape[k * 2] + (r.shape[k * 2 + 2] - r.shape[k * 2]) * t + 30).toInt(), (r.shape[k * 2 + 1] + (r.shape[k * 2 + 3] - r.shape[k * 2 + 1]) * t).toInt())
            assertTrue("lost at $at", g.moved(p, 8.0, 15.0))
            assertTrue("at $at but guide says ${g.along}", abs(g.along - at) < 60)
            g.speech(15.0)?.let(said::add)
            at += 15
        }
        said.forEach { println("   \"$it\"") }
        g.moved(Spot(r.shape[r.shape.size - 2], r.shape[r.shape.size - 1]), 5.0, 1.0)
        assertTrue(g.arrived)
        val turns = r.steps.count { it.turn != Turn.START && it.turn != Turn.CONTINUE && it.turn != Turn.ARRIVE }
        assertTrue("${said.size} announcements for $turns turns", said.size >= turns)
    }

    @Test fun guideNoticesLeavingTheRoute() {
        val g = Guide(drive(KITCHENER, HAMILTON), true)
        assertTrue(g.moved(KITCHENER, 5.0, 10.0))
        val away = Spot(KITCHENER.x + 3000, KITCHENER.y - 3000)
        assertTrue(g.moved(away, 5.0, 10.0))
        assertTrue(g.moved(away, 5.0, 10.0))
        assertFalse(g.moved(away, 5.0, 10.0))
    }

    @Test fun startingInAParkingLotIsNotLeavingTheRoute() {
        val r = drive(KITCHENER, HAMILTON)
        val g = Guide(r, true)
        val lot = Spot(r.shape[0] - 500, r.shape[1]) // about 100 m from the road
        repeat(6) { assertTrue(g.moved(lot, 5.0, 0.0)) }
        assertTrue(g.moved(Spot(r.shape[0], r.shape[1]), 5.0, 5.0))
        val away = Spot(r.shape[0] + 3000, r.shape[1] - 3000)
        assertEquals(listOf(true, true, false), List(3) { g.moved(away, 5.0, 10.0) })
    }

    @Test fun streetsAndTownsAreFound() {
        fun show(q: String, near: Spot) = finder.streets(q, near).also { l -> println("$q -> ${l.take(4).map { "${it.name}, ${it.detail}" }}") }
        assertTrue(show("king st w kitchener", TORONTO).first().let { it.name == "King Street West" && it.detail == "Kitchener" })
        assertTrue(show("yonge", TORONTO).first().name.startsWith("Yonge Street"))
        assertTrue(show("bloor st w toronto", OTTAWA).first().name == "Bloor Street West")
        // Toronto City Hall is 100 Queen Street West.
        val hall = show("100 queen st w toronto", TORONTO).first()
        assertEquals("100 Queen Street West", hall.name)
        assertTrue(Units.metres(hall.spot, Units.spot(43.6534, -79.3841)) < 250)
        assertTrue(show("zzqx", TORONTO).isEmpty())
        assertEquals("Stratford", finder.towns("stratf", TORONTO).first().name)
        val queen = finder.streets("yonge toronto", TORONTO).first().street
        val cross = finder.crossStreets(queen)
        println("Yonge crosses ${cross.size}, e.g. ${cross.take(5).map { it.name }}")
        // Not Queen: it is closed at Yonge for subway construction.
        assertTrue(cross.any { "Dundas Street West" in it.name })
        assertNotNull(map.nearestPois(0, TORONTO, 5).firstOrNull())
    }

    @Test fun sameNamedStreetsInMergedCitiesStayApart() {
        val all = finder.streets("100 king st w hamilton", HAMILTON).filter { it.name == "100 King Street West" }
        println(all.map { "${it.name}, ${it.detail}: ${Units.metres(HAMILTON, it.spot).toInt()} m from downtown" })
        assertTrue("downtown", all.any { Units.metres(HAMILTON, it.spot) < 600 })
        assertTrue("Stoney Creek", all.any { "Stoney Creek" in it.detail && Units.metres(HAMILTON, it.spot) > 5000 })
    }

    @Test fun aboutPageCoversEveryArea() {
        val about = File("src/main/assets/about.tsv").useLines { About(it) }
        val files = File("../directory").listFiles { f -> f.extension == "tsv" }!!
        assertEquals(files.size, about.areas.size)
        assertEquals(File("src/main/assets/emergency.tsv").useLines { Directory(it) }.entries.size, about.areas.sumOf { it.places })
        println(about.checked.joinToString("\n"))
        for (a in about.areas) assertEquals(a.name, 1, about.checked.count { a.name in it.substringAfter(": ").split(", ") })
        val credits = files.flatMap { f -> f.readLines().filter { it.startsWith("# Credit:") }.map { it.substringAfter(":").trim() } }.toSet()
        assertEquals(credits, about.credits.toSet())
        assertEquals("no repeats", credits.size, about.credits.size)
        val two = About(sequenceOf("Area\tB\t2026-12\t3", "Area\tC\t2027-01\t1", "Area\tA\t2026-12\t2", "Credit\tSomeone"))
        assertEquals(listOf("January 2027: C", "December 2026: A, B"), two.checked)
    }

    @Test fun everyEmergencyPlaceCanBeReached() {
        val d = File("src/main/assets/emergency.tsv").useLines { Directory(it) }
        // Every place with a position in the area files is in the app. A new category needs adding to FIRST.
        val areas = File("../directory").listFiles { f -> f.extension == "tsv" }!!.associate { f ->
            f.name to f.readLines().count { l -> l.split('\t').let { it.size == 13 && it[5].toDoubleOrNull() != null } }
        }
        println("places in each area: $areas")
        assertTrue("$areas", areas.size >= 3 && areas.values.all { it > 0 })
        assertEquals(areas.values.sum(), d.entries.size)
        assertEquals(emptyList<String>(), d.categories - Directory.FIRST.toSet())
        val known = setOf("DO NOT DRINK", "TREAT FIRST", "NOT PUBLIC", "PUBLIC 24/7", "EMERGENCY 24/7", "PUBLIC HOURS", "BUSINESS",
            "SEASONAL", "RULES APPLY", "ONLY IF OPENED")
        assertEquals(emptyList<String>(), d.entries.map { it.access }.distinct() - known)
        assertEquals(d.entries.size, d.categories.sumOf { d.nearest(it, HAMILTON).size })
        // The Toronto Islands have no roads for cars, and their entries say so.
        // Landmarks and parks are all over Canada. Those the map does not cover say so, and get no directions.
        val unmapped = d.entries.filter { "Not on this app's map" in it.notes }.toSet()
        val noRoad = d.entries.filter { it.category in setOf("Landmarks", "Parks and campgrounds") && router.snap(it.spot) == null }.toSet()
        for (e in noRoad) println("NOROAD\t${e.name}")
        assertEquals((noRoad - unmapped).map { it.name } to (unmapped - noRoad).map { it.name }, emptyList<String>() to emptyList<String>())
        val far = d.entries.filter { it !in unmapped && "reached by ferry" !in it.notes && "Directions stop at the nearest mapped road" !in it.notes && (router.snap(it.spot)?.metres ?: 9999.0) > 600 }
        println("more than 600 m from a road: ${far.map { "${it.name}, ${it.town}" }}")
        assertTrue("${far.size}", far.size < 10)
        for (e in d.entries) {
            assertTrue(e.name, e.access.isNotEmpty())
            if ("DRINK" in e.access || "TREAT" in e.access || "NOT" in e.access) assertEquals(Entry.Level.DANGER, e.level)
        }
        // Warnings must survive a place being saved and opened again without them.
        val spring = d.entries.first { it.access == "TREAT FIRST" }
        assertEquals("TREAT FIRST", d.at(Found(spring.name, "", spring.spot))?.access)
    }

    @Test fun emergencyListsCanBeLimited() {
        val d = File("src/main/assets/emergency.tsv").useLines { Directory(it) }
        val all = d.nearest("Pharmacies", KITCHENER)
        val close = d.nearest("Pharmacies", KITCHENER, Only(metres = 5000.0))
        assertTrue("${close.size}", close.size in 10..all.size / 2)
        assertEquals(all.take(close.size).map { it.spot }, close.map { it.spot }) // the near end of the whole list
        assertTrue(Units.metres(KITCHENER, close.last().spot) <= 5000 && Units.metres(KITCHENER, all[close.size].spot) > 5000)
        for (c in d.categories) assertEquals(c, d.nearest(c, KITCHENER).size, d.towns.sumOf { d.nearest(c, KITCHENER, Only(town = it)).size })
        assertEquals("Hamilton", d.townsNear(HAMILTON, 8).first())
        assertEquals(8, d.townsNear(KENORA, 8).distinct().size)
        // Every part of the province has a hospital listed within a few hours' drive.
        for (c in listOf(THUNDER_BAY, KENORA, SAULT, TIMMINS)) assertTrue(Units.metres(c, d.nearest("Hospitals and urgent care", c).first().spot) < 12_000)
        assertTrue(d.nearest("Pharmacies", HAMILTON, Only(town = "Cambridge")).all { it.info!!.town == "Cambridge" })
    }

    @Test fun privateAddressesAreFoundExactlyOrNotAtAll() {
        fun away(address: String, from: Spot) = finder.address(address)?.let { Units.metres(it, from) }
        assertTrue(away("100 King St W, Hamilton", HAMILTON)!! < 600) // not the ones in Dundas or Stoney Creek
        assertTrue(away("100 King Street West, Stoney Creek, Hamilton", HAMILTON)!! > 5000)
        assertTrue(away("100 Queen St W, Toronto", Units.spot(43.6534, -79.3841))!! < 250)
        for (bad in listOf("100 King St W", "King St W Hamilton", "99999 King St W Hamilton", "100 Kin St W Hamilton", "")) {
            assertNull(bad, finder.address(bad))
        }
    }

    @Test fun privateHouseNumbersMissingFromTheMapAreWorkedOut() {
        val street = finder.streets("king st w kitchener", KITCHENER).first().street
        val known = map.houses(street).map { it.first }
        val missing = (known.first()..known.last()).first { it !in known && finder.house(street, it) != null }
        val typed = "$missing King St W, Kitchener, ON"
        assertNull(typed, finder.address(typed))
        assertEquals(typed, finder.house(street, missing)!!.first, finder.address(typed, guess = true))
        assertNull(finder.address("99999 King St W, Kitchener, ON", guess = true)) // nowhere near any known number
        assertNull(finder.address("101 King St W", guess = true))
    }

    @Test fun privateFilesAreReadAndMistakesExplained() {
        val good = PrivatePlaces.read(File("../tools/private_places.example.json").readText())
        assertEquals(listOf("Home", "Mom and Dad", "Meetup 1"), good.map { it.name })
        for (p in good) assertNotNull(p.name, p.spot ?: finder.address(p.address))
        fun wrong(json: String) = try { PrivatePlaces.read(json); "" } catch (e: IllegalArgumentException) { e.message!! }
        assertTrue(wrong("hello").startsWith("Not a private places file"))
        assertTrue("name" in wrong("""{"places":[{"address":"1 A St"}]}"""))
        assertTrue("not in Ontario" in wrong("""{"places":[{"name":"X","lat":-79.8,"lon":43.2}]}"""))
        assertTrue("not in Ontario" in wrong("""{"places":[{"name":"X","lat":43.2}]}"""))
        assertTrue("address" in wrong("""{"places":[{"name":"X"}]}"""))
    }

    @Test fun coordinatesCanBeTypedInManyWays() {
        val king = Units.spot(43.4516, -80.4925)
        for (s in listOf(
            "43.4516, -80.4925", "43.4516 -80.4925", "43.4516,80.4925", "43.4516 N 80.4925 W", "N 43 27.096 W 80 29.550",
            "43°27'05.8\"N 80°29'33.0\"W", "43 27 05.8 N 80 29 33.0 W", "W 80 29.550 N 43 27.096",
        )) assertTrue(s, Units.metres(king, spotFrom(s) ?: throw AssertionError(s)) < 3)
        for (s in listOf("", "43.4516", "-80.4925, 43.4516", "45, 9", "100 king st", "240 5", "51.5, -0.1")) {
            assertNull(s, spotFrom(s))
        }
        assertTrue(Units.metres(king, spotFrom(coordinates(king))!!) < 2)
    }

    @Test fun anyCoordinatesArePutWhereTheySay() {
        fun check(s: String, lat: Double, lon: Double) =
            assertTrue(s, Units.metres(Units.spot(lat, lon), anySpotFrom(s) ?: throw AssertionError(s)) < 3)
        check("43.6, -78.5", 43.6, -78.5) // middle of Lake Ontario
        check("(43.4516, 80.4925)", 43.4516, -80.4925)
        check("43.4516 N 80.4925 E", 43.4516, 80.4925)
        check("51.5, -0.1", 51.5, -0.1)
        for (s in listOf(
            "43.589-79.6441", "43.589 - 79.6441", "43.589, - 79.6441", "43.589 N, -79.6441 W", "43.589, 79.6441 W", "43.589/-79.6441",
            "lat 43.589 lon -79.6441", "Latitude: 43.589, Longitude: -79.6441", "lng=-79.6441 lat=43.589", "43,589 -79,6441",
            "43.589.-79.6441", "43.589,,-79.6441", "43.589 north 79.6441 west", "geo:43.589,-79.6441", "43.589, -79.6441, 120",
            "43.589° N, 79.6441° W", "43.589\n-79.6441", "43.589 — 79.6441", "43-35-20.4 N 79-38-38.76 W", "79.6441 W 43.589 N",
        )) check(s, 43.589, -79.6441)
        check("33.8568 S 151.2153 E", -33.8568, 151.2153)
        check(".5, .5", 0.5, 0.5)
        val random = java.util.Random(1)
        repeat(5000) {
            val lat = random.nextInt(1_600_000) / 10_000.0 - 80
            val lon = random.nextInt(3_600_000) / 10_000.0 - 180
            // A plus sign or E is how to say east where west would be on this map.
            if (lat !in 41.6..56.9 || lon !in 74.2..95.2) check("%.4f, %.4f".format(java.util.Locale.US, lat, lon), lat, lon)
        }
        check("-33.8568, 151.2153", -33.8568, 151.2153)
        for (s in listOf("", "43.4516", "100 king st", "95, 10")) assertNull(s, anySpotFrom(s))
        for (s in listOf("51.5, -0.1", "-33.8568, 151.2153", "90, 180", "-90, -180")) assertNull(s, router.snap(anySpotFrom(s)!!))
    }

    @Test fun typedDigitsAreNeverRounded() {
        for ((typed, shown) in listOf(
            "43.451234,-80.492567" to "43.451234, -80.492567", "43.45123456789012 80.49256789012345" to "43.45123456789012, -80.49256789012345",
            "43.6, -78.5" to "43.6, -78.5", "-33.856784, 151.215296" to "-33.856784, 151.215296", "0.00012, 10" to "0.00012, 10",
            "43 27 05.76 N 80 29 33.0 W" to "43.4516, -80.4925",
        )) {
            assertEquals(shown, exactly(typed))
            assertEquals(anySpotFrom(typed), anySpotFrom(shown))
        }
        assertNull(exactly("100 king st"))
        val p = PrivatePlaces.read("""{"places":[{"name":"X","lat":43.451234,"lon":-80.492567}]}""").single()
        assertEquals("43.451234, -80.492567", p.at)
    }

    @Test fun addressesThatDoNotMatchInFullStillLandNearby() {
        fun first(q: String) = finder.streets(q, TORONTO).ifEmpty { finder.closest(q, TORONTO) }.firstOrNull()
            .also { println("$q -> ${it?.name}, ${it?.detail}") }
        for (q in listOf(
            "100 King St W, Hamilton, ON L8P 1A2", "100 King Street West, Hamilton, Ontario, Canada", "5-100 King St W, Hamilton ON",
            "100 King St W Unit 5, Hamilton", "100A King St W Hamilton",
        )) first(q)!!.let { assertEquals(q, "100 King Street West", it.name); assertTrue(q, Units.metres(HAMILTON, it.spot) < 12_000) }
        first("12 Zzqx Ave, Kitchener, ON")!!.let { assertEquals("Kitchener", it.name); assertTrue("not found" in it.detail) }
        assertNull(first("12 zzqx ave"))
    }

    @Test fun nowhereNearARoadGivesNoRoute() {
        assertNull(router.route(Units.spot(43.6, -78.5), TORONTO, "x")) // middle of Lake Ontario
    }

    @Test fun everyDrawingSquareCanBeRead() {
        for (l in map.levels) for (row in 0 until l.rows) for (col in 0 until l.cols) {
            val r = l.tile(col, row) ?: continue
            repeat(r.number()) { repeat(r.number()) { repeat(r.number()) { r.signed(); r.signed() } } }
            repeat(r.number()) {
                assertTrue(r.number() and 15 <= RoadClass.RIVER)
                assertTrue(r.number() < map.stringCount && r.number() < map.stringCount)
                repeat(r.number()) { r.signed(); r.signed() }
            }
        }
    }
}
