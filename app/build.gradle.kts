import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Properties
import java.util.zip.GZIPInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release key lives outside the project. Without it the release build is simply left unsigned.
val signingDir = File(System.getProperty("user.home"), "DaveMaps-signing")
val signingFile = File(signingDir, "keystore.properties")
val signing = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }

android {
    namespace = "com.example.davemaps"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.daveskura.davemaps"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "1.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signingFile.exists()) create("release") {
            storeFile = File(signingDir, signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    androidResources {
        noCompress += "map" // so the map can be read straight out of the installed app
    }
}

// Names the release APK after its version, such as DaveMaps-1.1.apk.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { it.outputFileName.set(it.versionName.map { v -> "DaveMaps-$v.apk" }) }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    testImplementation(libs.json) // Android's own is only a stub in PC tests
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// The map is kept compressed, because GitHub refuses files over 100 MB, and unpacked here.
val unpackMap = tasks.register("unpackMap") {
    val packed = rootProject.layout.projectDirectory.file("map/southern_ontario.map.gz").asFile
    val map = layout.projectDirectory.file("src/main/assets/southern_ontario.map").asFile
    inputs.file(packed)
    outputs.file(map)
    doLast {
        GZIPInputStream(packed.inputStream().buffered()).use { i -> map.outputStream().use { i.copyTo(it) } }
    }
}

// Joins the area files in directory/ into the list inside the app and the GPS file for iPhone. Also collects their
// checked dates and credits for the About page.
// Any mistake in them stops the build. Places without a position are checked but left out.
val joinDirectory = tasks.register("joinDirectory") {
    val folder = rootProject.layout.projectDirectory.dir("directory")
    val areas = folder.asFileTree.matching { include("*.tsv") }
    val list = layout.projectDirectory.file("src/main/assets/emergency.tsv").asFile
    val about = layout.projectDirectory.file("src/main/assets/about.tsv").asFile
    val gpx = folder.file("Emergency_Directory.gpx").asFile
    inputs.files(areas).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.files(list, about, gpx)
    doLast {
        val columns = listOf("ID", "Municipality", "Category", "Name", "Address", "Latitude", "Longitude", "Phone",
            "Usual hours", "Access", "What to know", "Source", "Confidence")
        val required = listOf(0, 1, 2, 3, 9, 11, 12)
        val forApp = listOf(2, 3, 4, 1, 5, 6, 7, 8, 9, 10, 11, 12)
        val wrong = mutableListOf<String>()
        val ids = HashMap<String, String>()
        val places = HashMap<List<String>, String>()
        val lines = StringBuilder()
        val points = StringBuilder()
        val checks = StringBuilder()
        val credits = LinkedHashSet<String>()
        fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        for (file in areas.files.sortedBy { it.name }) {
            val text = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.readBytes())).toString()
            } catch (_: CharacterCodingException) {
                wrong += "${file.name}: not saved as UTF-8 text"
                continue
            }
            val top = HashMap<String, String>()
            var box: List<Double>? = null
            var headed = false
            var kept = 0
            val left = mutableListOf<String>()
            text.removePrefix("\uFEFF").lines().forEachIndexed { i, line ->
                val where = "${file.name} line ${i + 1}"
                // Excel puts quotes round some cells when it saves.
                val c = line.split('\t').map { cell ->
                    val t = cell.trim()
                    if (t.length > 1 && t.startsWith('"') && t.endsWith('"')) t.substring(1, t.length - 1).replace("\"\"", "\"").trim() else t
                }
                if (c.all { it.isEmpty() }) return@forEachIndexed
                if (c[0].startsWith("#")) {
                    val key = c[0].removePrefix("#").substringBefore(":").trim()
                    top[key] = c[0].substringAfter(":", "").trim()
                    if (key == "Credit") credits += top.getValue(key)
                    return@forEachIndexed
                }
                if (!headed) {
                    headed = true
                    for (k in listOf("Area", "Checked", "Bounds", "Credit")) if (top[k].isNullOrEmpty()) wrong += "${file.name}: no \"# $k:\" line at the top"
                    if (top["Checked"]?.matches(Regex("""20\d\d-(0[1-9]|1[0-2])""")) == false) wrong += "${file.name}: Checked must be a year and month, like 2027-01"
                    box = top["Bounds"]?.split(' ')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 && it[0] < it[2] && it[1] < it[3] }
                    if (box == null) wrong += "${file.name}: Bounds must be south, west, north and east, with spaces between"
                    if (c != columns) wrong += "$where: the column headings must be ${columns.joinToString()}"
                    return@forEachIndexed
                }
                if (c.size != columns.size) {
                    wrong += "$where: ${c.size} columns instead of ${columns.size}"
                    return@forEachIndexed
                }
                for (r in required) if (c[r].isEmpty()) wrong += "$where: no ${columns[r]}"
                ids.put(c[0], where)?.let { wrong += "$where: ID ${c[0]} is already used at $it" }
                if (c[5].isEmpty() && c[6].isEmpty()) {
                    left += "${c[0]} ${c[3]}"
                    return@forEachIndexed
                }
                val lat = c[5].toDoubleOrNull()
                val lon = c[6].toDoubleOrNull()
                if (lat == null || lon == null) {
                    wrong += "$where: bad position ${c[5]}, ${c[6]}"
                    return@forEachIndexed
                }
                box?.let { b -> if (lat !in b[0]..b[2] || lon !in b[1]..b[3]) wrong += "$where: ${c[3]} at $lat, $lon is outside the area" }
                places.put(listOf(c[2], c[3].lowercase(), "$lat", "$lon"), where)?.let { wrong += "$where: ${c[3]} is already listed at $it" }
                kept++
                lines.append(forApp.joinToString("\t") { c[it] }).append('\n')
                val details = listOf(4, 7, 8, 9, 10).map { c[it] }.filter { it.isNotEmpty() }.joinToString("; ")
                points.append("<wpt lat=\"${c[5]}\" lon=\"${c[6]}\"><name>${xml("${c[0]} ${c[3]}")}</name><desc>${xml(details)}</desc><type>${xml(c[2])}</type></wpt>\n")
            }
            if (kept == 0) wrong += "${file.name}: no places"
            checks.append("Area\t${top["Area"]}\t${top["Checked"]}\t$kept\n")
            println("${top["Area"]}: $kept places, checked ${top["Checked"]}" + if (left.isEmpty()) "" else "; no position, so left out: ${left.joinToString()}")
        }
        if (lines.isEmpty() && wrong.isEmpty()) wrong += "no area files found"
        if (wrong.isNotEmpty()) throw GradleException("Mistakes in the emergency directory:\n" + wrong.joinToString("\n") { "  $it" })
        list.writeText(lines.toString())
        about.writeText(checks.toString() + credits.joinToString("") { "Credit\t$it\n" })
        gpx.writeText("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.1\" creator=\"DaveMaps emergency directory\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n$points</gpx>\n")
    }
}
tasks.named("preBuild") { dependsOn(unpackMap, joinDirectory) }

// The tests read the map and directory directly, so they must run again when either changes.
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets").withPropertyName("maps")
    inputs.files(rootProject.fileTree("directory") { include("*.tsv") }).withPropertyName("areas")
}
