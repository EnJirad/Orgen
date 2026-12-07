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
import com.orqen.harness.model.WorkspaceEntry
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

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

/** Grey used for rows whose modification time is unknown. */
internal val FRESHNESS_UNKNOWN_ARGB = 0xFF9CA3AF.toInt()

/**
 * Age of [modifiedAtMillis] relative to [nowMillis], or `-1` when no timestamp is known. Kept
 * free of Android types so the ramp below stays unit-testable.
 */
internal fun freshnessAgeMillis(modifiedAtMillis: Long, nowMillis: Long): Long {
    if (modifiedAtMillis <= 0L) return -1L
    return (nowMillis - modifiedAtMillis).coerceAtLeast(0L)
}

/** Pure threshold mapping, kept free of Android types so it stays unit-testable. */
internal fun freshnessTier(modifiedAtMillis: Long, nowMillis: Long): FreshnessTier {
    val age = freshnessAgeMillis(modifiedAtMillis, nowMillis)
    if (age < 0L) return FreshnessTier.UNKNOWN
    return when {
        age <= FRESHNESS_LIVE_MS -> FreshnessTier.LIVE
        age <= FRESHNESS_RECENT_MS -> FreshnessTier.RECENT
        age <= FRESHNESS_TODAY_MS -> FreshnessTier.TODAY
        age <= FRESHNESS_OLD_MS -> FreshnessTier.OLD
        else -> FreshnessTier.STALE
    }
}

/** Ages where the status ramp changes colour, from "just saved" to "forgotten". */
private val FRESHNESS_HEAT_AGES = longArrayOf(
    0L,
    FRESHNESS_LIVE_MS,
    FRESHNESS_RECENT_MS,
    FRESHNESS_TODAY_MS,
    FRESHNESS_OLD_MS,
)

/** Green → lime → yellow → orange → red, one step per [FRESHNESS_HEAT_AGES] entry. */
private val FRESHNESS_HEAT_COLORS = intArrayOf(
    0xFF22C55E.toInt(),
    0xFF84CC16.toInt(),
    0xFFEAB308.toInt(),
    0xFFF97316.toInt(),
    0xFFEF4444.toInt(),
)

/** Linear blend between two packed ARGB colours. */
internal fun blendArgb(fromArgb: Int, toArgb: Int, fraction: Float): Int {
    val amount = fraction.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val start = (fromArgb shr shift) and 0xFF
        val end = (toArgb shr shift) and 0xFF
        return (start + (end - start) * amount).roundToInt().coerceIn(0, 0xFF)
    }
    return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/**
 * Continuous status colour for [ageMillis]: freshly edited files are green, files edited earlier
 * today drift through yellow, and anything untouched for a week lands on red. Interpolating (rather
 * than snapping to five buckets) is what makes a folder list readable as a heat map.
 */
internal fun freshnessHeatArgb(ageMillis: Long): Int {
    val age = ageMillis.coerceAtLeast(0L)
    if (age >= FRESHNESS_HEAT_AGES.last()) return FRESHNESS_HEAT_COLORS.last()
    var index = 0
    while (index < FRESHNESS_HEAT_AGES.lastIndex && age > FRESHNESS_HEAT_AGES[index + 1]) {
        index++
    }
    val startAge = FRESHNESS_HEAT_AGES[index]
    val endAge = FRESHNESS_HEAT_AGES[index + 1]
    val span = (endAge - startAge).coerceAtLeast(1L)
    val fraction = (age - startAge).toFloat() / span.toFloat()
    return blendArgb(FRESHNESS_HEAT_COLORS[index], FRESHNESS_HEAT_COLORS[index + 1], fraction)
}

/** The gradient colour for one entry, or grey when its timestamp is unknown. */
internal fun freshnessHeatColor(modifiedAtMillis: Long, nowMillis: Long): Color {
    val age = freshnessAgeMillis(modifiedAtMillis, nowMillis)
    if (age < 0L) return Color(FRESHNESS_UNKNOWN_ARGB)
    return Color(freshnessHeatArgb(age))
}

/** Representative age of a tier, used for chips that only know the bucket. */
private fun freshnessTierAgeMillis(tier: FreshnessTier): Long = when (tier) {
    FreshnessTier.LIVE -> 0L
    FreshnessTier.RECENT -> (FRESHNESS_LIVE_MS + FRESHNESS_RECENT_MS) / 2L
    FreshnessTier.TODAY -> (FRESHNESS_RECENT_MS + FRESHNESS_TODAY_MS) / 2L
    FreshnessTier.OLD -> (FRESHNESS_TODAY_MS + FRESHNESS_OLD_MS) / 2L
    FreshnessTier.STALE -> FRESHNESS_OLD_MS
    FreshnessTier.UNKNOWN -> -1L
}

/** Green → yellow → orange → red ramp, readable on both the light and the dark theme. */
internal fun freshnessColor(tier: FreshnessTier): Color {
    val age = freshnessTierAgeMillis(tier)
    if (age < 0L) return Color(FRESHNESS_UNKNOWN_ARGB)
    return Color(freshnessHeatArgb(age))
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

/**
 * Re-orders a flattened tree so the most recently changed sibling comes first, while every parent
 * still appears above its own children. Used by the "recently edited" sort, which is what makes the
 * folder at the top of the panel the one that changed last.
 */
internal fun orderEntriesByRecency(entries: List<WorkspaceEntry>): List<WorkspaceEntry> {
    if (entries.size < 2) return entries
    val childrenByParent = entries.groupBy { entry -> entry.path.substringBeforeLast('/', "") }
    val siblingOrder = compareByDescending<WorkspaceEntry> { it.modifiedAtMillis }
        .thenByDescending { it.isDirectory }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        .thenBy { it.name }
    val ordered = ArrayList<WorkspaceEntry>(entries.size)
    fun appendChildren(parentPath: String, depth: Int) {
        // Pathological input (a cycle or a duplicate path) must not spin forever.
        if (depth > entries.size) return
        childrenByParent[parentPath].orEmpty().sortedWith(siblingOrder).forEach { entry ->
            ordered += entry
            appendChildren(entry.path, depth + 1)
        }
    }
    appendChildren("", 0)
    return ordered
}
