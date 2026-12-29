// Same toolchain as Bonsai Bench and ListenAndLearn, so the build works offline.
plugins {
    id("com.android.application") version "9.4.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
}
