import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    id("org.jetbrains.compose") version "1.10.0"
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":tidalsync"))
    implementation(project(":spotifycore"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // Decodificadores para javax.sound (FLAC, MP3); WAV já é nativo.
    implementation("org.jflac:jflac-codec:1.5.2")
    implementation("com.googlecode.soundlibs:mp3spi:1.9.5.4")
    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "com.zeroplayer.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Dmg)
            packageName = "ZeroPlayer"
            packageVersion = "1.0.0"
            description = "Zero Player para computador"
            vendor = "Zero"
            windows {
                menuGroup = "Zero Player"
                shortcut = true
            }
        }
    }
}
