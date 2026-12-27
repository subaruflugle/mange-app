package kone.feature.translate

import android.graphics.Rect

/** A run of text on a page: what it says, and the box it sits in. */
data class PageBlock(val id: Int, val text: String, val box: Rect)

/** The script a page is written in, which is also the language it is read as. */
enum class PageScript(val language: String) {
    LATIN("en"),
    JAPANESE("ja"),
    KOREAN("ko"),
    CHINESE("zh"),
}
