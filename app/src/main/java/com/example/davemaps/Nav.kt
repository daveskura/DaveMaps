package com.example.davemaps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The navigator: position, route and voice. Everything here runs on the main thread except the
 * searching, which happens on [worker]. [version] changes whenever there is something new to draw.
 */
@SuppressLint("StaticFieldLeak") // holds only the application context
object Nav {
    private const val TAG = "DaveMaps"

    var version by mutableIntStateOf(0)
        private set

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var locations: LocationManager
    lateinit var map: MapFile
        private set
    lateinit var router: Router
        private set
    lateinit var finder: Finder
        private set
    lateinit var painter: Painter
        private set
    lateinit var emergency: Directory
        private set
    lateinit var about: About
        private set
    var appVersion = ""
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var opened = false

    // ---- where we are -------------------------------------------------------------------------

    /** Last known position, which may be from the previous trip until the satellites are found. */
    var position = Units.spot(43.6532, -79.3832)
        private set
    var hasPosition = false
        private set
    var heading = 0.0
        private set
    var speed = 0.0
        private set
    var accuracy = 0.0
        private set
    private var fixAt = -100_000L
    var satellites = 0
        private set
    var satellitesUsed = 0
        private set
    var road = ""
        private set
    var speedLimit = 0
        private set
    private var matching = false

    val live get() = demo || SystemClock.elapsedRealtime() - fixAt < 6000

    // ---- where we are going -------------------------------------------------------------------

    var guide: Guide? = null
        private set
    var goal: Found? = null
        private set
    var status = ""
        private set
    private var routing = false
    private var trip = 0 // goes up whenever the destination changes, so late answers can be ignored
    var demo = false
        private set
    private var demoAt = 0.0

    fun changed() { version++ }

    /** Reading a stored value through this makes whatever shows it redraw when it changes. */
    private inline fun <T> watched(read: () -> T): T { version; return read() }

    fun open(c: Context) {
        if (opened) return
        opened = true
        context = c.applicationContext
        prefs = context.getSharedPreferences("davemaps", Context.MODE_PRIVATE)
        locations = context.getSystemService(LocationManager::class.java)
        context.assets.openFd("southern_ontario.map").use { fd ->
            FileInputStream(fd.fileDescriptor).use {
                map = MapFile(it.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength))
            }
        }
        router = Router(map)
        finder = Finder(map)
        painter = Painter(map)
        emergency = context.assets.open("emergency.tsv").bufferedReader().useLines { Directory(it) }
        about = context.assets.open("about.tsv").bufferedReader().useLines { About(it) }
        appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        prefs.getString("last", null)?.let(::parse)?.let { position = it.spot; hasPosition = true }
        // The first search has to index the roads; do it before anybody is waiting.
        worker.execute { router.snap(position); finder.streets("zz", position) }
        loadPrivate(null)
    }

    // ---- settings -----------------------------------------------------------------------------

    class Setting(val key: String, val label: String, val on: String, val off: String, private val normally: Boolean) {
        val value get() = watched { prefs.getBoolean(key, normally) }
        fun flip() { prefs.edit { putBoolean(key, !value) }; changed() }
    }

    val metric = Setting("metric", "Units", "KM", "MILES", true)
    val night = Setting("night", "Colours", "NIGHT", "DAY", false)
    val headingUp = Setting("headingUp", "Map points", "AHEAD", "NORTH", true)
    val voice = Setting("voice", "Voice", "ON", "OFF", true)
    val tolls = Setting("noTolls", "Toll roads (407)", "AVOID", "ALLOW", true)
    val highways = Setting("noHighways", "Highways", "AVOID", "ALLOW", false)
    val ferries = Setting("noFerries", "Ferries", "AVOID", "ALLOW", false)
    val classic = Setting("classic", "Screen", "CLASSIC", "SHARP", true)
    val settings = listOf(metric, night, headingUp, voice, tolls, highways, ferries, classic)

    var zoom: Int
        get() = watched { prefs.getInt("zoom", 4) }.coerceIn(Painter.SCALES.indices)
        set(v) { prefs.edit { putInt("zoom", v.coerceIn(Painter.SCALES.indices)) }; changed() }

    // ---- saved places -------------------------------------------------------------------------

    private fun format(f: Found) = listOf(f.name, f.detail, f.spot.x, f.spot.y, f.at).joinToString("\t")
    private fun parse(s: String): Found? {
        val p = s.split('\t')
        if (p.size !in 4..5) return null // four in lists saved before coordinates were kept in full
        val spot = Spot(p[2].toIntOrNull() ?: return null, p[3].toIntOrNull() ?: return null)
        return Found(p[0], p[1], spot, at = p.getOrNull(4) ?: coordinates(spot))
    }

    private fun list(key: String) = watched { prefs.getString(key, "")!! }.lines().mapNotNull(::parse)
    private fun store(key: String, all: List<Found>) = prefs.edit { putString(key, all.joinToString("\n", transform = ::format)) }

    val saved get() = list("saved")
    val recent get() = list("recent")
    var home: Found?
        get() = watched { prefs.getString("home", null) }?.let(::parse)
        set(v) { prefs.edit { putString("home", v?.let(::format)) }; changed() }

    fun save(f: Found, name: String) {
        val clean = name.replace(Regex("\\s+"), " ").trim().ifEmpty { f.name }
        store("saved", listOf(Found(clean, f.detail.ifEmpty { f.name }, f.spot, at = f.at)) + saved.filter { it.spot != f.spot })
        changed()
    }

    fun forget(f: Found) { store("saved", saved.filter { it.spot != f.spot }); changed() }

    // ---- private places -----------------------------------------------------------------------

    /** Places that could not be put on the map have no [Found]. */
    class Private(val place: PrivatePlaces.Place, val found: Found?)

    var privatePlaces: List<Private> = emptyList()
        get() = watched { field }
        private set
    var privateTrouble = ""
        get() = watched { field }
        private set

    /** Reads a list the owner has chosen, or with null the one already on this phone. A bad file changes nothing. */
    fun loadPrivate(read: (() -> String)?) = worker.execute {
        val file = File(context.filesDir, PrivatePlaces.FILE)
        val result = runCatching {
            if (read == null && !file.exists()) return@runCatching emptyList()
            val text = read?.invoke() ?: file.readText()
            val all = PrivatePlaces.read(text).map { p ->
                val exact = p.spot ?: anySpotFrom(p.address) ?: finder.address(p.address)
                val spot = exact ?: finder.address(p.address, guess = true)
                val approx = "Approximate: this house number is not on the map".takeIf { exact == null }
                val note = listOf(approx, "Phone: ${p.phone}".takeIf { p.phone.isNotEmpty() }, p.note.ifEmpty { null })
                Private(p, spot?.let { Found(p.name, p.address, it, note = note.filterNotNull().joinToString("\n"), at = p.at ?: exactly(p.address) ?: coordinates(it)) })
            }
            if (read != null) AtomicFile(file).let { a ->
                val out = a.startWrite()
                try { out.write(text.toByteArray()); a.finishWrite(out) } catch (e: IOException) { a.failWrite(out); throw e }
            }
            all
        }
        main.post {
            result.onSuccess { privatePlaces = it; privateTrouble = "" }
            result.onFailure { privateTrouble = it.message ?: "Could not read the file" }
            changed()
        }
    }

    fun forgetPrivate() {
        val spots = privatePlaces.mapNotNull { it.found?.spot }.toSet()
        AtomicFile(File(context.filesDir, PrivatePlaces.FILE)).delete()
        store("recent", recent.filter { it.spot !in spots })
        privatePlaces = emptyList()
        privateTrouble = ""
        changed()
    }

    // ---- receiver -----------------------------------------------------------------------------

    val hasPermission get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasReceiver get() = LocationManager.GPS_PROVIDER in locations.allProviders
    val switchedOn get() = hasReceiver && locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
    private var listening = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) = fix(l)
        override fun onProviderEnabled(provider: String) = changed()
        override fun onProviderDisabled(provider: String) = changed()

        @Deprecated("Needed on Android 9 and older, which crash without it")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private val sky = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            satellites = s.satelliteCount
            satellitesUsed = (0 until s.satelliteCount).count { s.usedInFix(it) }
            changed()
        }
    }

    @SuppressLint("MissingPermission") // checked by hasPermission
    fun start() {
        if (!listening && hasPermission && hasReceiver) {
            listening = true
            // The satellites only: no Wi-Fi, no cell towers, no Google services.
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            locations.registerGnssStatusCallback(sky, main)
        }
        if (voice.value) speaker()
        main.removeCallbacks(tick)
        main.post(tick)
        changed()
    }

    fun stop() {
        main.removeCallbacks(tick)
        if (listening) {
            listening = false
            locations.removeUpdates(listener)
            locations.unregisterGnssStatusCallback(sky)
        }
        if (hasPosition && !demo) prefs.edit { putString("last", format(Found("last", "", position))) }
        talker?.shutdown()
        talker = null
        canTalk = false
    }

    private val tick = object : Runnable {
        override fun run() {
            if (demo) demoStep()
            changed() // moves the clock on, and notices when the signal has gone
            main.postDelayed(this, 1000)
        }
    }

    private fun fix(l: Location) {
        if (demo) return
        fixAt = SystemClock.elapsedRealtime()
        accuracy = if (l.hasAccuracy()) l.accuracy.toDouble() else 20.0
        speed = if (l.hasSpeed()) l.speed.toDouble() else 0.0
        // Bearings wander while standing still, so keep the last good one.
        if (l.hasBearing() && speed > 1.5) heading = l.bearing.toDouble()
        moved(Units.spot(l.latitude, l.longitude))
    }

    private fun moved(p: Spot) {
        position = p
        hasPosition = true
        val g = guide
        if (g != null) {
            val onRoute = g.moved(p, accuracy, speed)
            if (!g.offRoad) {
                position = g.onRoad
                if (speed > 1.5) heading = g.bearing
            }
            if (!onRoute && !routing) {
                say("Recalculating.")
                calculate("RECALCULATING...")
            } else g.speech(speed)?.let(::say)
            if (g.arrived) { status = "ARRIVED"; guide = null; goal = null; demo = false; trip++ }
        }
        match(p)
        changed()
    }

    /** Works out which road we are on, for its name and speed limit. */
    private fun match(p: Spot) {
        if (matching) return
        matching = true
        val h = heading.takeIf { speed > 1.5 }
        val on = guide?.takeIf { !it.offRoad }?.let { it.route.edges[it.point] }
        worker.execute {
            val e = on ?: map.nearestRoad(p, 40.0) { e, ax, ay, bx, by ->
                when {
                    map.roadClass(e) == RoadClass.FERRY -> null
                    h != null -> router.across(e, h, ax, ay, bx, by)
                    else -> 0.0
                }
            }?.edge
            val name = e?.let(map::label) ?: ""
            val limit = e?.takeIf { map.has(it, EdgeFlag.POSTED) }?.let(map::speed) ?: 0
            main.post { matching = false; road = name; speedLimit = limit; changed() }
        }
    }

    // ---- routes -------------------------------------------------------------------------------

    fun go(f: Found) {
        trip++
        guide = null
        demo = false
        goal = f
        store("recent", (listOf(f) + recent.filter { it.spot != f.spot }).take(20))
        calculate("CALCULATING...")
    }

    fun cancel() {
        trip++
        guide = null
        goal = null
        demo = false
        status = ""
        routing = false
        changed()
    }

    private fun calculate(message: String) {
        val to = goal ?: return
        val from = position
        val h = heading.takeIf { speed > 3 }
        val avoid = Avoid(tolls.value, highways.value, ferries.value)
        val id = trip
        val km = metric.value
        routing = true
        status = message
        changed()
        worker.execute {
            val r = try {
                router.route(from, to.spot, to.name, h, avoid)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Not enough memory for the route", e)
                null
            }
            main.post {
                if (id == trip) {
                    routing = false
                    status = if (r == null) "NO ROUTE FOUND" else ""
                    guide = r?.let { Guide(it, km) }
                    demoAt = 0.0
                    if (r != null && message.startsWith("CALC")) say(r.steps.first().text + ".")
                    changed()
                }
            }
        }
    }

    // ---- demo drive: runs the route without moving, as the old units did in the shop ----------

    fun toggleDemo() {
        if (guide == null) return
        demo = !demo
        demoAt = guide!!.along
        if (!demo) speed = 0.0
        changed()
    }

    private fun demoStep() {
        val g = guide ?: return
        val r = g.route
        val i = g.point
        val pace = (r.metres.getOrElse(i + 1) { r.length } - r.metres[i]) /
            (r.seconds.getOrElse(i + 1) { r.duration } - r.seconds[i]).coerceAtLeast(0.01)
        speed = pace.coerceIn(5.0, 33.0)
        demoAt = minOf(demoAt + speed, r.length)
        var k = r.metres.binarySearch(demoAt).let { if (it < 0) -it - 2 else it }.coerceIn(0, r.metres.size - 2)
        while (k < r.metres.size - 2 && r.metres[k + 1] <= demoAt) k++
        val step = r.metres[k + 1] - r.metres[k]
        val t = if (step > 0) ((demoAt - r.metres[k]) / step).coerceIn(0.0, 1.0) else 1.0
        accuracy = 5.0
        moved(
            Spot(
                (r.shape[k * 2] + (r.shape[k * 2 + 2] - r.shape[k * 2]) * t).toInt(),
                (r.shape[k * 2 + 1] + (r.shape[k * 2 + 3] - r.shape[k * 2 + 1]) * t).toInt(),
            )
        )
    }

    // ---- searching ----------------------------------------------------------------------------

    fun <T> search(find: () -> T, then: (T) -> Unit) = worker.execute {
        val r = find()
        main.post { then(r) }
    }

    // ---- voice --------------------------------------------------------------------------------

    private var talker: TextToSpeech? = null
    private var canTalk = false

    private fun speaker() {
        if (talker != null) return
        talker = TextToSpeech(context) { result ->
            val t = talker ?: return@TextToSpeech
            if (result != TextToSpeech.SUCCESS) return@TextToSpeech
            t.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            // Only a voice stored on the phone will still work with no network.
            val voices = try { t.voices.orEmpty() } catch (_: Exception) { emptySet() }
            val local = voices.filter {
                it.locale.language == "en" && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
            }.sortedByDescending { it.locale == Locale.CANADA }.firstOrNull()
            canTalk = local != null && t.setVoice(local) == TextToSpeech.SUCCESS
        }
    }

    fun say(s: String) {
        if (!voice.value) return
        speaker()
        val spoken = s.replace(Regex("(\\d)0(\\d)\\b"), "$1 oh $2").replace("&", "and")
        if (canTalk) talker?.speak(spoken, TextToSpeech.QUEUE_ADD, null, spoken)
        else try { // no voice installed: beep like it's 1999
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250)
            main.postDelayed({ tone.release() }, 500)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not beep", e)
        }
    }
}
