buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // https://developer.android.com/build/releases/agp-9-0-0-release-notes
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
    }
}

plugins {
    id("com.android.application") version "9.4.1" apply false
    // версия = KGP из buildscript выше; лаунчер Headswap Desktop на Compose
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
}
