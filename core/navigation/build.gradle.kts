plugins {
    alias(konex.plugins.android.library)
    alias(konex.plugins.compose)
    alias(konex.plugins.spotless)

    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "kone.core.navigation"
}

dependencies {
    implementation(projects.presentationCore)
    implementation(libs.bundles.androidx.navigation3)

    api(libs.composeMaterialMotion)
    api(libs.androidx.compose.ui)
}
