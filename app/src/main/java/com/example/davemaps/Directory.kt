package com.example.davemaps

/** One line of the emergency directory. */
class Entry(
    val category: String, val name: String, val address: String, val town: String, val spot: Spot,
    val phone: String, val hours: String, val access: String, val notes: String, val source: String, val confidence: String,
) {
    enum class Level { DANGER, CAUTION, FINE }

    /** How loudly [access] should be shown. Anything unfamiliar gets a caution. */
    val level: Level
        get() = when (access) {
            "DO NOT DRINK", "TREAT FIRST", "NOT PUBLIC" -> Level.DANGER
            "PUBLIC 24/7", "EMERGENCY 24/7", "PUBLIC HOURS", "BUSINESS" -> Level.FINE
            else -> Level.CAUTION
        }
    val unconfirmed get() = confidence.startsWith("Weaker")
    fun found() = Found(name, "$address, $town", spot, info = this)
}

/** Which places to list: those within [metres] of the car, those in [town], or with neither, all of them. */
class Only(val metres: Double? = null, val town: String? = null) {
    fun has(e: Entry, from: Spot) = (metres == null || Units.metres(from, e.spot) <= metres) && (town == null || e.town == town)
}

/** What the About page says about the emergency directory, collected by the build from the top of each area file. */
class About(lines: Sequence<String>) {
    /** One area file: its name, the year and month it was last checked, and how many places it has. */
    class Area(val name: String, val checked: String, val places: Int)

    val areas = mutableListOf<Area>()
    val credits = mutableListOf<String>()

    init {
        for (c in lines.filter { it.isNotBlank() }.map { it.split('\t') }) when (c[0]) {
            "Area" -> areas += Area(c[1], c[2], c[3].toInt())
            else -> credits += c[1]
        }
    }

    /** The areas by when they were checked, newest first, such as "January 2027: Barrie, London". */
    val checked: List<String>
        get() = areas.groupBy { it.checked }.toSortedMap(reverseOrder()).map { (at, l) ->
            MONTHS[at.takeLast(2).toInt() - 1] + " " + at.take(4) + ": " + l.map { it.name }.sorted().joinToString()
        }

    private companion object {
        val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September",
            "October", "November", "December")
    }
}

/** The emergency directory joined by the build from the area files in directory/. */
class Directory(lines: Sequence<String>) {
    val entries: List<Entry> = lines.filter { it.isNotBlank() }.map { line ->
        val c = line.split('\t')
        require(c.size == 12) { "Bad line in the emergency directory: $line" }
        Entry(c[0], c[1], c[2], c[3], Units.spot(c[4].toDouble(), c[5].toDouble()), c[6], c[7], c[8], c[9], c[10], c[11])
    }.toList()

    val categories: List<String> = entries.map { it.category }.distinct()
        .sortedBy { c -> FIRST.indexOf(c).let { if (it < 0) FIRST.size else it } }

    val towns: List<String> = entries.map { it.town }.distinct().sorted()

    /** The towns with something listed closest to [from], nearest first. */
    fun townsNear(from: Spot, count: Int): List<String> =
        entries.groupBy { it.town }.mapValues { (_, l) -> l.minOf { Units.metres(from, it.spot) } }.entries
            .sortedBy { it.value }.take(count).map { it.key }

    fun nearest(category: String, from: Spot, only: Only = Only()): List<Found> =
        entries.filter { it.category == category && only.has(it, from) }.sortedBy { Units.metres(from, it.spot) }.map { it.found() }

    /** The entry for a place chosen earlier, so its warnings are still shown from SAVED or RECENT. */
    fun at(f: Found): Entry? = entries.filter { it.spot == f.spot }.let { l -> l.find { it.name == f.name } ?: l.firstOrNull() }

    companion object {
        /** Every category, in the order shown. */
        val FIRST = listOf(
            "Hospitals and urgent care", "Paramedic vestibules, open 24/7", "Police stations", "Fire stations",
            "Paramedic stations", "Places that may open as emergency centres", "Homeless shelters",
            "Food banks and meals", "Drinking water", "Lakes, rivers and springs (untreated water)", "Public washrooms",
            "Pharmacies", "Community health and dialysis", "Home oxygen suppliers", "Gas stations", "Propane",
            "Libraries", "Community and recreation centres", "Amateur radio groups", "Government and Red Cross offices",
            "Hardware, tools and general supplies", "Camping, stoves and firewood", "Bike shops and repair", "Vets",
            "MP and MPP offices", "Landmarks", "Parks and campgrounds",
        )
    }
}
