plugins { id("com.android.application") }

// The default APK does not depend on Play services or contain Firebase configuration.
val fcm = providers.gradleProperty("simlink.fcm").orNull == "true"
android {
    namespace = "dev.simlink.client"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.simlink.client"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.8.0"
    }
    sourceSets.named("main") {
        if (fcm) {
            kotlin.srcDir("src/fcm/java")
            res.srcDir("src/fcm/res")
        } else kotlin.srcDir("src/standalone/java")
    }
    if (fcm) listOf("debug", "release").forEach { variant ->
        sourceSets.named(variant) { manifest.srcFile("src/fcm/AndroidManifest.xml") }
    }
    sourceSets.named("test") { resources.srcDir("../../../packages/contracts/fixtures") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    lint { abortOnError = true }
}
dependencies {
    implementation("androidx.activity:activity:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.6.2")
    implementation("androidx.lifecycle:lifecycle-livedata-core:2.6.2")
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    if (fcm) {
        implementation("com.google.firebase:firebase-messaging:25.0.1")
        // Play services can request a Fragment version predating Activity Result contracts.
        constraints { implementation("androidx.fragment:fragment:1.8.9") }
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260719")
}
