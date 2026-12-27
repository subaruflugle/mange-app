package kone.feature.translate

import android.graphics.Rect

/** A run of text on a page: what it says, the box it sits in, and how tall its letters were. */
data class PageBlock(val id: Int, val text: String, val box: Rect, val lineHeight: Int = 0)

/** The script a page is written in, which is also the language it is read as. */
enum class PageScript(val language: String) {
    LATIN("en"),
    JAPANESE("ja"),
    KOREAN("ko"),
    CHINESE("zh"),
}
