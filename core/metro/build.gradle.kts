plugins {
    alias(konex.plugins.android.library)
    alias(konex.plugins.spotless)

    alias(libs.plugins.metro)
}

android {
    namespace = "kone.core.metro"
}

dependencies {
    implementation(libs.metro.runtime)
}
