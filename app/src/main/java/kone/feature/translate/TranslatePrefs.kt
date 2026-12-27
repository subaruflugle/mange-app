package kone.feature.translate

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * What the reader remembers about translating: whether the button is shown at all, and which language the
 * translation is written in. Both are private, so they stay out of backups and the saved copy.
 */
@Inject
@SingleIn(AppScope::class)
class TranslatePrefs(preferenceStore: PreferenceStore) {

    /** Whether the reader offers the translate button. On until it is turned off in the settings. */
    val button: Preference<Boolean> = preferenceStore.getBoolean(Preference.privateKey("translate_button"), true)

    /** Whether a language was ever picked, so the first press can ask for one before it translates. */
    val languageChosen: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.privateKey("translate_language_chosen"),
        false,
    )

    /** The language the translation is written in. */
    val language: Preference<String> = preferenceStore.getString(Preference.privateKey("translate_language"), "ar")
}
