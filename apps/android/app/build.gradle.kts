plugins {
    id("com.android.application") version "9.1.1"
}

android {
    namespace = "dev.nuvora.player"
    sourceSets.getByName("main").kotlin.srcDirs("../../../core/kotlin", "../../../packages/metadata/kotlin")
    compileSdk = 36
    buildFeatures { buildConfig = true }
    val catalogKey = providers.environmentVariable("NUVORA_CATALOG_PUBLIC_KEY").orElse("").get()
    require(catalogKey.matches(Regex("[A-Za-z0-9+/=]*")))
    testOptions.unitTests.isIncludeAndroidResources = true
    defaultConfig {
        applicationId = providers.gradleProperty("nuvoraId").orElse("dev.nuvora.player").get()
        minSdk = 24
        targetSdk = 36
        versionCode = 6
        versionName = "0.2.0-beta.5"
        buildConfigField("int", "CONNECT_PROTOCOL", "4")
        buildConfigField("String", "CATALOG_PUBLIC_KEY", "\"$catalogKey\"")
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.applicationId.set("io.github.nuvoraclient.nuvora")
    }
}

// Exercise the streaming benchmark with a fixed heap, including Robolectric itself.
if (!System.getenv("NUVORA_CATALOG_SIZE").isNullOrEmpty()) {
    tasks.withType<Test>().configureEach { maxHeapSize = "160m" }
}

dependencies {
    implementation("com.hierynomus:smbj:0.15.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.recyclerview:recyclerview:1.3.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16.1")
    implementation("androidx.core:core:1.17.0")
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
}
