plugins {
    id("com.android.application") apply false
    // Newer Kotlin than the Android plugin's built-in one; GeckoView ships Kotlin 2.4 libraries.
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}
