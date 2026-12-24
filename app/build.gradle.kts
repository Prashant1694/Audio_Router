import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The app's name, on the home screen and in all its texts: this is the only place to change it.
// (The web page behind an invitation link has its own: APP_NAME in server/worker/src/index.js.)
val appName = "Taillight"

// Must match the Android app registered in Firebase (see server/README.md). It stays as it is even
// if the name changes: with another one, phones would take an update for a different app.
val appPackage = "com.audiorouter.com"

// Firebase settings (used only for ringing) come from app/google-services.json, downloaded from
// the Firebase console. We read it here instead of using the google-services plugin, so the app
// still builds without it and simply shows the setup screen until it's there.
val firebaseValues: Map<String, String> = file("google-services.json").let { json ->
    if (json.exists()) readGoogleServices(json, appPackage) else emptyMap()
}

// The Cloudflare Worker URL, set in gradle.properties after deploying the server.
val serverUrl: String = (findProperty("audioRouter.serverUrl") as String?).orEmpty().trim().trimEnd('/')

android {
    namespace = "com.audiorouter"
    compileSdk = 37

    defaultConfig {
        applicationId = appPackage
        // Android 8.0+. Android 12+ uses the modern call-routing API, older versions the legacy one.
        minSdk = 26
        targetSdk = 36
        versionCode = 8
        versionName = "0.7.0"

        // Real phones only; leaves out the x86 emulator builds of WebRTC (~30 MB).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        firebaseValues.forEach { (name, value) -> resValue("string", name, value) }
        resValue("string", "app_name", appName)
        buildConfigField("String", "APP_NAME", "\"$appName\"")
        buildConfigField("String", "SERVER_URL", "\"$serverUrl\"")
    }

    buildTypes {
        // The debug build is the one that goes on phones (it's signed with this computer's own key),
        // so it isn't "debuggable": that would make it start half as fast, and let anyone with a USB
        // cable and an unlocked phone read the chats.
        configureEach {
            isDebuggable = false
            // Leaves out library code the app never uses (about 15 MB); see proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests {
            // Robolectric (screenshot tests) needs the app's resources: fonts, icons, colours.
            isIncludeAndroidResources = true
        }
    }
}

// Screenshots of the design, in app/build/outputs/roborazzi:
//   .\gradlew.bat testDebugUnitTest -Pscreenshots=true --tests "*DesignGallery*"
// They only run on request, so the normal unit tests stay quick.
tasks.withType<Test>().configureEach {
    val shots = providers.gradleProperty("screenshots").orNull == "true"
    systemProperty("screenshots", shots.toString())
    if (shots) {
        systemProperty("roborazzi.test.record", "true")
        // Real (GPU-style) drawing, so blur and shadows show up.
        systemProperty("robolectric.pixelCopyRenderMode", "hardware")
        maxHeapSize = "3g"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.play.services.code.scanner)
    implementation(libs.okhttp)

    implementation(libs.webrtc.android)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.container)
    implementation(libs.earcut4j)

    testImplementation(libs.junit)
    testImplementation(libs.orgjson.tests)
    testImplementation(libs.zxing.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
}

/** The string resources Firebase reads at startup, taken from google-services.json. */
fun readGoogleServices(json: File, packageName: String): Map<String, String> {
    @Suppress("UNCHECKED_CAST")
    val root = JsonSlurper().parse(json) as Map<String, Any?>
    val project = root["project_info"] as Map<*, *>
    val clients = root["client"] as List<*>
    val client = clients.map { it as Map<*, *> }.firstOrNull { c ->
        val info = c["client_info"] as Map<*, *>
        (info["android_client_info"] as Map<*, *>)["package_name"] == packageName
    } ?: throw GradleException(
        "app/google-services.json has no Android app with package name $packageName. " +
            "Add one in the Firebase console and download the file again.",
    )
    val apiKey = (client["api_key"] as List<*>?)?.map { it as Map<*, *> }?.firstOrNull()?.get("current_key") as String?
    return buildMap {
        put("google_app_id", (client["client_info"] as Map<*, *>)["mobilesdk_app_id"] as String)
        put("gcm_defaultSenderId", project["project_number"] as String)
        put("project_id", project["project_id"] as String)
        apiKey?.let {
            put("google_api_key", it)
            put("google_crash_reporting_api_key", it)
        }
        (project["storage_bucket"] as String?)?.let { put("google_storage_bucket", it) }
    }
}
