plugins {
    alias(konex.plugins.android.library)
    alias(konex.plugins.compose)

    alias(konex.plugins.spotless)

    alias(libs.plugins.valkyrie)
}

android {
    namespace = "kone.icons.simpleicons"
}

spotless {
    format("svg") {
        target("src/**/*.svg")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

valkyrie {
    packageName = "kone.icons.simpleicons"
    generateAtSync = true

    imageVector {
        suppressUnusedReceiverWarning = true
    }

    iconPack {
        name = "SimpleIcons"
        targetSourceSet = "main"
    }
}

dependencies {
    api(libs.androidx.compose.ui)
}
