package eu.kanade.domain.base

import eu.kanade.domain.base.BasePreferences.ExtensionInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum

/**
 * Extensions are always installed inside the app, so a value stored by an older build is ignored.
 */
class ExtensionInstallerPreference(
    preferenceStore: PreferenceStore,
) : Preference<ExtensionInstaller> {

    private val basePref = preferenceStore.getEnum(key(), defaultValue())

    override fun key() = "extension_installer"

    override fun defaultValue() = ExtensionInstaller.PRIVATE

    override fun get() = ExtensionInstaller.PRIVATE

    override fun set(value: ExtensionInstaller) = basePref.set(value)

    override fun isSet() = basePref.isSet()

    override fun delete() = basePref.delete()

    override fun changes() = basePref.changes().map { ExtensionInstaller.PRIVATE }

    override fun stateIn(scope: CoroutineScope) =
        changes().stateIn(scope, SharingStarted.Eagerly, ExtensionInstaller.PRIVATE)
}
