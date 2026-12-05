@file:Suppress("UnstableApiUsage")

// Build independente do desktop: não mexe no build do Android.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "ZeroPlayerDesktop"

// Módulos JVM puros compartilhados com o app Android.
include(":tidalsync")
project(":tidalsync").projectDir = file("../tidalsync")
include(":spotifycore")
project(":spotifycore").projectDir = file("../spotifycore")
