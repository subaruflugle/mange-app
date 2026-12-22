package kone.feature.community

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.i18n.MR
import java.io.IOException
import java.time.LocalDate

/**
 * The day's chapter downloads: 70 of them, twice that on a monthly plan, ten times on a yearly one, and no limit
 * for the admin.
 *
 * The count lives on the account, so it cannot be reset by reinstalling the app, and the same count is what Koma
 * spends. When the server cannot be reached the count kept on the device holds the line until it can.
 */
@Inject
@SingleIn(AppScope::class)
class CommunityQuota(
    private val context: Context,
    private val api: CommunityApi,
    preferenceStore: PreferenceStore,
) {

    private val dayPref = preferenceStore.getString(Preference.privateKey("community_quota_day"), "")
    private val countPref = preferenceStore.getInt(Preference.privateKey("community_quota_count"), 0)

    /** The limit the server last reported, so the message names the plan's number and not a guess. */
    private var serverLimit: Int? = null

    /**
     * How many of [count] chapters may be downloaded now. What does not fit is left for tomorrow.
     */
    suspend fun take(count: Int): Int {
        if (count <= 0) return 0
        if (api.isSignedIn) {
            try {
                val quota = api.takeQuota(count)
                quota.limit?.let { serverLimit = it }
                return quota.granted
            } catch (_: IOException) {
                // Offline: fall back to the count on this device rather than letting the download through unchecked.
            }
        }
        return takeFromDevice(count)
    }

    /** Tells the reader what the limit did to the download they asked for. */
    fun tellCut(taken: Int, asked: Int) {
        val limit = limit()
        val text = if (taken == 0) {
            context.stringResource(MR.strings.community_download_limit, limit)
        } else {
            context.stringResource(MR.strings.community_download_limit_partial, taken)
        }
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }

    /** The plan's daily limit, or [UNLIMITED] for the admin. */
    private fun limit(): Int = serverLimit ?: when {
        api.cachedAdmin -> UNLIMITED
        api.cachedPlan == YEARLY && api.cachedPlanUntil > System.currentTimeMillis() -> YEARLY_LIMIT
        api.cachedPlan == MONTHLY && api.cachedPlanUntil > System.currentTimeMillis() -> MONTHLY_LIMIT
        else -> BASE_LIMIT
    }

    private fun takeFromDevice(count: Int): Int {
        val limit = limit()
        if (limit == UNLIMITED) return count
        val take = minOf(count, (limit - usedToday()).coerceAtLeast(0))
        if (take > 0) addToday(take)
        return take
    }

    private fun usedToday(): Int = if (dayPref.get() == LocalDate.now().toString()) countPref.get() else 0

    private fun addToday(chapters: Int) {
        val today = LocalDate.now().toString()
        val count = usedToday()
        dayPref.set(today)
        countPref.set(count + chapters)
    }

    private companion object {
        const val BASE_LIMIT = 70
        const val MONTHLY_LIMIT = BASE_LIMIT * 2
        const val YEARLY_LIMIT = BASE_LIMIT * 10
        const val UNLIMITED = Int.MAX_VALUE
        const val MONTHLY = "monthly"
        const val YEARLY = "yearly"
    }
}
