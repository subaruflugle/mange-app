plugins {
    alias(konex.plugins.android.library)
    alias(konex.plugins.spotless)

    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "kone.core.archive"
}

dependencies {
    implementation(libs.jsoup)
    implementation(libs.archive)
    implementation(libs.unifile)
}
