package kone.feature.community

import eu.kanade.tachiyomi.source.Source
import tachiyomi.domain.manga.model.Manga
import java.util.Locale
import kotlin.time.Instant

/**
 * One reading position on its way into the device's own history, from the account's records or from the backup
 * Koma left on the account.
 *
 * A record from the account knows the work's title and what the reader got to; a record read out of Koma's backup
 * also knows the work's page at its source, its cover, its author and its tags. Neither knows what the chapter is
 * called: Koma saves the row it kept that chapter in, never the chapter's name or number.
 */
data class ImportedHistory(
    val workId: String,
    val title: String,
    /** The name of the source that carries the work, when one is known. */
    val sourceName: String? = null,
    val mangaUrl: String? = null,
    val cover: String? = null,
    val author: String? = null,
    val genre: List<String> = emptyList(),
    val chapterName: String? = null,
    val chapterNumber: String? = null,
    val chapterUrl: String? = null,
    val page: Int? = null,
    val percent: Double? = null,
    val readAt: Long,
)

/**
 * The source of a work whose own source is not installed here. Nothing can be read from it, which is why the
 * screens send it to a search instead, but the work still lists in the library and in the history.
 */
const val KOMA_STUB_SOURCE = -1L

/** The source id a work from the other app belongs to here, or [KOMA_STUB_SOURCE] when it is not installed. */
fun sourceIdOf(name: String?, sources: Map<String, Source>): Long {
    val key = name?.trim()?.lowercase(Locale.ROOT) ?: return KOMA_STUB_SOURCE
    return sources[key]?.id ?: KOMA_STUB_SOURCE
}

/**
 * A work as this device can hold it before its source has ever answered: everything the other app knew about it,
 * and nothing invented.
 *
 * @param favoriteAt when the work belongs in the library, or null when it is only known from a reading position.
 */
fun ImportedHistory.toStubManga(sourceId: Long, favoriteAt: Instant?): Manga = Manga.create().copy(
    source = sourceId,
    url = mangaUrl?.takeIf { it.isNotBlank() } ?: "kone-koma://$workId",
    title = title,
    thumbnailUrl = cover?.takeIf { it.isNotBlank() },
    author = author?.takeIf { it.isNotBlank() },
    genre = genre.takeIf { it.isNotEmpty() },
    favoriteAt = favoriteAt,
    initialized = false,
)
