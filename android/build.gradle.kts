plugins {
    id("com.android.application") version "9.5.0" apply false
    // Compose compiler plugin - version MUST match the Kotlin version AGP's
    // built-in Kotlin aligns to (declared here with apply false so Gradle
    // aligns KGP to 2.4.21; see developer.android.com built-in Kotlin guide).
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
