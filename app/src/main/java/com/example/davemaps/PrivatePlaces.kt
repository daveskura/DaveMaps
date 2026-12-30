package com.example.davemaps

import org.json.JSONException
import org.json.JSONObject

/** The owner's own list. It lives in this phone's private storage and is never part of the app. */
object PrivatePlaces {
    const val FILE = "private_places.json"

    class Place(val name: String, val address: String, val phone: String, val note: String, val spot: Spot?, val at: String? = null)

    /** Throws [IllegalArgumentException] with a message for the owner if something is wrong. */
    fun read(text: String): List<Place> {
        val all = try {
            JSONObject(text.removePrefix("\uFEFF")).getJSONArray("places")
        } catch (e: JSONException) {
            throw IllegalArgumentException("Not a private places file: ${e.message}")
        }
        return List(all.length()) { i ->
            val p = all.optJSONObject(i) ?: throw IllegalArgumentException("Place ${i + 1} is not in { }")
            fun word(key: String) = if (p.isNull(key)) "" else p.optString(key).replace(Regex("\\s+"), " ").trim()
            val name = word("name")
            require(name.isNotEmpty()) { "Place ${i + 1} has no name" }
            var at: String? = null
            val spot = if (p.has("lat") || p.has("lon")) {
                val lat = p.optDouble("lat")
                val lon = p.optDouble("lon")
                require(lat in 41.6..46.65 && lon in -83.3..-74.2) { "$name: lat and lon are not in southern Ontario" }
                at = exactly(lat, lon)
                Units.spot(lat, lon)
            } else null
            require(spot != null || word("address").isNotEmpty()) { "$name needs an address, or lat and lon" }
            Place(name, word("address"), word("phone"), word("note"), spot, at)
        }
    }
}
