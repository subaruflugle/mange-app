package kone.domain.extension.model

data class ExtensionStore(
    val indexUrl: String,
    val name: String,
    val badgeLabel: String,
    val signingKey: String,
    val contact: Contact,
    val isLegacy: Boolean,
    val extensionListUrl: String?,
    val iconUrl: String?,
) {
    data class Contact(
        val website: String,
        val discord: String?,
    )

    companion object {
        /** The store every install comes with, which can't be removed. */
        const val FIXED_INDEX_URL = "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.pb"
    }
}
