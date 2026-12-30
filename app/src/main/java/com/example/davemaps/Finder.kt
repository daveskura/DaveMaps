package com.example.davemaps

/** Something the driver can go to. */
class Found(val name: String, val detail: String, val spot: Spot, val street: Int = -1, val info: Entry? = null, val note: String = "")

/** Looks up streets, addresses and towns by name. */
class Finder(private val map: MapFile) {
    private val names: Array<String> by lazy { Array(map.streetCount) { plain(map.string(map.streetNameId(it))) } }
    private val towns: Array<String> by lazy {
        val seen = HashMap<Int, String>()
        Array(map.streetCount) { i -> map.streetTownId(i).let { id -> seen.getOrPut(id) { plain(map.string(id)) } } }
    }

    /**
     * Streets matching every word typed, in any order; a word may match the town instead of the
     * street. A leading number is taken as a house number: "240 king st w kitchener".
     */
    fun streets(typed: String, near: Spot, limit: Int = 60): List<Found> {
        var words = plain(typed).split(' ').filter { it.isNotEmpty() }
        val house = words.firstOrNull()?.toIntOrNull()?.takeIf { words.size > 1 }
        val found = match(words, near, null, limit)
        if (house != null) {
            words = words.drop(1)
            return match(words, near, house, limit) + found
        }
        return found
    }

    private fun match(words: List<String>, near: Spot, house: Int?, limit: Int): List<Found> {
        if (words.none { it.length >= 2 } && words.none { it.toIntOrNull() != null }) return emptyList()
        val options = words.map { w -> listOfNotNull(w, SHORT[w]) }
        class Hit(val street: Int, val spot: Spot, val rank: Double)
        val hits = ArrayList<Hit>()
        for (s in names.indices) {
            var inName = 0
            var whole = 0
            val ok = options.all { o ->
                val n = o.any { startsWord(names[s], it) }
                if (n) { inName++; if (o.any { hasWord(names[s], it) }) whole++ }
                n || o.any { startsWord(towns[s], it) }
            }
            if (!ok || inName == 0) continue
            val spot = middle(s)
            // Nearest first, but let a full match beat a part of a longer name.
            val extra = names[s].count { it == ' ' } + 1 - inName
            hits.add(Hit(s, spot, Units.metres(near, spot) / 1000 + extra * 15 - whole * 10))
        }
        hits.sortBy { it.rank }
        return hits.take(limit).map { h ->
            val name = map.string(map.streetNameId(h.street))
            val town = map.string(map.streetTownId(h.street))
            if (house == null) Found(name, town, h.spot, h.street)
            else {
                val (spot, exact) = house(h.street, house) ?: return@map Found(name, "$town (no house numbers)", h.spot, h.street)
                Found("$house $name", if (exact) town else "$town (approx.)", spot, h.street)
            }
        }
    }

    /**
     * The one house an address means, or null if it is unknown or could be more than one. Every word
     * of the street and town must have been given, so a family member is never put on the wrong street.
     */
    fun address(typed: String): Spot? {
        val words = plain(typed).split(' ').filter { it.isNotEmpty() }
        val number = words.firstOrNull()?.toIntOrNull() ?: return null
        val given = words.drop(1).flatMap { listOfNotNull(it, SHORT[it], EXACT[it]) }.toSet()
        var best = 0
        var spots = emptyList<Spot>()
        for (s in names.indices) {
            val town = towns[s].split(' ').filter { it.isNotEmpty() }
            if (town.isEmpty() || !given.containsAll(town) || !given.containsAll(names[s].split(' '))) continue
            // "King Street West" is a better reading of "King St W" than a plain "King Street".
            val score = (names[s].split(' ') + town).toSet().size
            if (score < best) continue
            val spot = map.houses(s).find { it.first == number }?.second ?: continue
            if (score > best) { best = score; spots = emptyList() }
            spots = spots + spot
        }
        return spots.singleOrNull()
    }

    /** Where a house is, and whether that is its own position or a guess from its neighbours. */
    fun house(street: Int, number: Int): Pair<Spot, Boolean>? {
        val all = map.houses(street)
        if (all.isEmpty()) return null
        all.find { it.first == number }?.let { return it.second to true }
        val side = all.filter { it.first % 2 == number % 2 }.ifEmpty { all }
        val below = side.lastOrNull { it.first < number }
        val above = side.firstOrNull { it.first > number }
        if (below == null || above == null) {
            val end = (below ?: above)!!
            return if (kotlin.math.abs(end.first - number) <= 40) end.second to false else null
        }
        val t = (number - below.first).toDouble() / (above.first - below.first)
        val (a, b) = below.second to above.second
        if (Units.metres(a, b) > 1500) return null
        return Spot((a.x + (b.x - a.x) * t).toInt(), (a.y + (b.y - a.y) * t).toInt()) to false
    }

    private fun middle(street: Int): Spot {
        val e = map.streetEdges(street)
        return map.node(map.tail(e[e.size / 2] * 2))
    }

    /** Every street that meets this one, in alphabetical order. */
    fun crossStreets(street: Int): List<Found> {
        val own = map.streetNameId(street)
        val out = HashMap<Int, Spot>()
        for (e in map.streetEdges(street)) for (n in intArrayOf(map.tail(e * 2), map.head(e * 2))) {
            for (i in map.leavingFrom(n) until map.leavingTo(n)) {
                val other = map.leaving(i) shr 1
                if (map.has(other, EdgeFlag.LINK) || map.nameId(other) == own || map.nameId(other) == 0) continue
                out.getOrPut(map.nameId(other)) { map.node(n) }
            }
        }
        val name = map.string(own)
        val town = map.string(map.streetTownId(street))
        return out.map { (id, spot) -> Found("$name & ${map.string(id)}", town, spot) }.sortedBy { it.name }
    }

    fun towns(typed: String, near: Spot, limit: Int = 60): List<Found> {
        val words = plain(typed).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return map.places.filter { p -> plain(p.name).let { n -> words.all { startsWord(n, it) } } }
            .sortedBy { it.rank * 40 + Units.metres(near, it.spot) / 1000 }
            .take(limit)
            .map { Found(it.name, RANKS[it.rank], it.spot) }
    }

    companion object {
        private val RANKS = listOf("City", "Town", "Village", "Suburb", "Hamlet", "Neighbourhood", "Locality")
        private val SHORT = mapOf(
            "rd" to "road", "blvd" to "boulevard", "dr" to "drive", "ct" to "court", "crt" to "court", "ln" to "lane",
            "pkwy" to "parkway", "hwy" to "highway", "sq" to "square", "trl" to "trail", "mt" to "mount",
            "saint" to "st", "conc" to "concession", "rr" to "regional",
        )

        // Only for addresses written out in full; while searching, "w" may be the start of anything.
        private val EXACT = mapOf(
            "st" to "street", "ave" to "avenue", "av" to "avenue", "cres" to "crescent", "cr" to "crescent", "pl" to "place",
            "n" to "north", "s" to "south", "e" to "east", "w" to "west", "terr" to "terrace", "cir" to "circle", "tr" to "trail",
        )

        fun plain(s: String): String {
            val out = StringBuilder()
            for (c in java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)) when {
                c.isLetterOrDigit() -> out.append(c.lowercaseChar())
                (c == ' ' || c == '-' || c == '/') && out.isNotEmpty() && out.last() != ' ' -> out.append(' ')
            }
            return out.trimEnd().toString()
        }

        private fun startsWord(text: String, w: String): Boolean {
            var i = text.indexOf(w)
            while (i > 0 && text[i - 1] != ' ') i = text.indexOf(w, i + 1)
            return i >= 0
        }

        private fun hasWord(text: String, w: String): Boolean {
            var i = text.indexOf(w)
            while (i >= 0) {
                if ((i == 0 || text[i - 1] == ' ') && (i + w.length == text.length || text[i + w.length] == ' ')) return true
                i = text.indexOf(w, i + 1)
            }
            return false
        }
    }
}
