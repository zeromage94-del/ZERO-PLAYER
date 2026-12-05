plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Conversão Spotify -> TIDAL por ISRC usando somente a API oficial do TIDAL
// (openapi.tidal.com/v2, login OAuth 2.1 com PKCE). Não acessa streams de áudio.
kotlin {
    jvmToolchain(21)
    sourceSets {
        main {
            kotlin.srcDir("src")
        }
        test {
            kotlin.srcDir("test")
        }
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
