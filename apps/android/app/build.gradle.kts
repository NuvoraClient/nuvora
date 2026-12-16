plugins {
    id("com.android.application") version "9.1.1"
}

android {
    namespace = "dev.nuvora.player"
    compileSdk = 36
    defaultConfig {
        applicationId = providers.gradleProperty("nuvoraId").orElse("dev.nuvora.player").get()
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation("androidx.core:core:1.17.0")
    val media3 = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
}
