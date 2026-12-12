pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "8.7.3"
        id("org.jetbrains.kotlin.android") version "2.0.21"
        id("org.jetbrains.kotlin.jvm") version "2.0.21"
        id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
        id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21"
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "RK-Film"

// filmcore: čista Kotlin obrada slike (LUT, zrno, halacija...) – radi i bez Android SDK-a.
include(":filmcore")
// filmcli: alat za računalo koji primjenjuje film na JPEG (za testiranje profila).
include(":filmcli")
// app: Android aplikacija. Gradi se samo kad je Android SDK dostupan.
if (System.getenv("RKFILM_SKIP_ANDROID") == null) {
    include(":app")
}
