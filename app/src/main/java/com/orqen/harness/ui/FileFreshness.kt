package com.orqen.harness.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.orqen.harness.R
import kotlinx.coroutines.delay

/**
 * How stale a workspace entry (or chat) is. The file panel paints one coloured dot per row so a
 * whole tree can be read at a glance: green means touched moments ago, red means untouched for a
 * long time.
 */
internal enum class FreshnessTier {
    /** Changed within [FRESHNESS_LIVE_MS]. */
    LIVE,

    /** Changed within [FRESHNESS_RECENT_MS]. */
    RECENT,

    /** Changed within [FRESHNESS_TODAY_MS]. */
    TODAY,

    /** Changed within [FRESHNESS_OLD_MS]. */
    OLD,

    /** Older than [FRESHNESS_OLD_MS]. */
    STALE,

    /** No timestamp available. */
    UNKNOWN,
}

internal const val FRESHNESS_LIVE_MS = 10L * 60L * 1_000L
internal const val FRESHNESS_RECENT_MS = 3L * 60L * 60L * 1_000L
internal const val FRESHNESS_TODAY_MS = 24L * 60L * 60L * 1_000L
internal const val FRESHNESS_OLD_MS = 7L * 24L * 60L * 60L * 1_000L

/** Pure threshold mapping, kept free of Android types so it stays unit-testable. */
internal fun freshnessTier(modifiedAtMillis: Long, nowMillis: Long): FreshnessTier {
    if (modifiedAtMillis <= 0L) return FreshnessTier.UNKNOWN
    val age = (nowMillis - modifiedAtMillis).coerceAtLeast(0L)
    return when {
        age <= FRESHNESS_LIVE_MS -> FreshnessTier.LIVE
        age <= FRESHNESS_RECENT_MS -> FreshnessTier.RECENT
        age <= FRESHNESS_TODAY_MS -> FreshnessTier.TODAY
        age <= FRESHNESS_OLD_MS -> FreshnessTier.OLD
        else -> FreshnessTier.STALE
    }
}

/** Green → yellow → orange → red ramp, readable on both the light and the dark theme. */
internal fun freshnessColor(tier: FreshnessTier): Color = when (tier) {
    FreshnessTier.LIVE -> Color(0xFF22C55E)
    FreshnessTier.RECENT -> Color(0xFF84CC16)
    FreshnessTier.TODAY -> Color(0xFFEAB308)
    FreshnessTier.OLD -> Color(0xFFF97316)
    FreshnessTier.STALE -> Color(0xFFEF4444)
    FreshnessTier.UNKNOWN -> Color(0xFF9CA3AF)
}

@Composable
internal fun freshnessTierLabel(tier: FreshnessTier): String = stringResource(
    when (tier) {
        FreshnessTier.LIVE -> R.string.fm_freshness_live
        FreshnessTier.RECENT -> R.string.fm_freshness_recent
        FreshnessTier.TODAY -> R.string.fm_freshness_today
        FreshnessTier.OLD -> R.string.fm_freshness_old
        FreshnessTier.STALE -> R.string.fm_freshness_stale
        FreshnessTier.UNKNOWN -> R.string.fm_freshness_unknown
    },
)

/**
 * Shared clock for relative labels. Ticking once a minute keeps "3 นาทีที่แล้ว" honest without
 * recomposing the whole list on every frame.
 */
@Composable
internal fun rememberFreshnessClock(intervalMillis: Long = 60_000L): Long {
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(intervalMillis) {
        while (true) {
            delay(intervalMillis)
            nowMillis = System.currentTimeMillis()
        }
    }
    return nowMillis
}

/** "เมื่อสักครู่" for the first minute, then Android's localized relative span. */
internal fun relativeTimeLabel(context: Context, modifiedAtMillis: Long, nowMillis: Long): String {
    if (modifiedAtMillis <= 0L) return context.getString(R.string.fm_never_modified)
    val age = (nowMillis - modifiedAtMillis).coerceAtLeast(0L)
    if (age < 60_000L) return context.getString(R.string.fm_just_now)
    return DateUtils.getRelativeTimeSpanString(
        modifiedAtMillis,
        nowMillis,
        DateUtils.MINUTE_IN_MILLIS,
        0,
    ).toString()
}
