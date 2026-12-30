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
        versionCode = 3
        versionName = "1.2"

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
tasks.named("preBuild") { dependsOn(unpackMap) }

// The tests read the map and directory directly, so they must run again when either changes.
tasks.withType<Test>().configureEach { inputs.dir("src/main/assets").withPropertyName("maps") }
