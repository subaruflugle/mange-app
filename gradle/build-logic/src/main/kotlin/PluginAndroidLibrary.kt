import kone.gradle.extensions.alias
import kone.gradle.extensions.konex
import kone.gradle.extensions.libs
import kone.gradle.extensions.plugins
import org.gradle.api.Plugin
import org.gradle.api.Project

@Suppress("UNUSED")
class PluginAndroidLibrary : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        plugins {
            alias(libs.plugins.android.library)
            alias(konex.plugins.android.base)
        }
    }
}
