package com.novcloud.echo.ui.stats

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.novcloud.echo.EchoApp
import com.novcloud.echo.R
import com.novcloud.echo.data.displayArtist
import com.novcloud.echo.domain.Ranked
import com.novcloud.echo.domain.Stats
import com.novcloud.echo.domain.StatsEngine
import com.novcloud.echo.domain.StatsRange
import com.novcloud.echo.diag.DiagLog
import com.novcloud.echo.domain.TrendPoint
import com.novcloud.echo.ui.components.AnimatedNumber
import com.novcloud.echo.ui.components.ArtistNameMark
import com.novcloud.echo.ui.components.ArtistThumb
import com.novcloud.echo.ui.components.Artwork
import com.novcloud.echo.ui.components.EchoMark
import com.novcloud.echo.ui.components.EmptyState
import com.novcloud.echo.ui.components.Eyebrow
import com.novcloud.echo.ui.components.LocalActions
import com.novcloud.echo.ui.components.LocalBottomInset
import com.novcloud.echo.ui.components.LogoScrim
import com.novcloud.echo.ui.components.count
import com.novcloud.echo.ui.components.echoClick
import com.novcloud.echo.ui.components.formatDate
import com.novcloud.echo.ui.components.locale
import com.novcloud.echo.ui.components.number
import com.novcloud.echo.ui.components.rememberArtistLogo
import com.novcloud.echo.ui.components.rememberArtistPoster
import com.novcloud.echo.ui.components.reveal
import com.novcloud.echo.ui.theme.Cobalt
import com.novcloud.echo.ui.theme.EchoShape
import com.novcloud.echo.ui.theme.EchoType
import com.novcloud.echo.ui.theme.Ink
import com.novcloud.echo.ui.theme.Paper
import com.novcloud.echo.ui.theme.Sand
import com.novcloud.echo.ui.theme.Vermilion
import com.novcloud.echo.ui.theme.palette
import com.novcloud.echo.ui.theme.seededColor
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val riso = listOf(Vermilion, Cobalt, Sand, Color(0xFFE8B931), Color(0xFF2E8B6E), Color(0xFFD9475E))

@Composable
fun StatsScreen() {
    val container = (LocalContext.current.applicationContext as EchoApp).container
    val events by container.allEvents.collectAsState()
    val lib by container.library.library.collectAsState()
    val activity = LocalContext.current.findActivity()
    var range by remember { mutableStateOf(StatsTabSelection.open()) }
    DisposableEffect(Unit) { onDispose { StatsTabSelection.close(range, activity?.isChangingConfigurations == true) } }
    val minute by produceState(System.currentTimeMillis() / 60_000) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            value = System.currentTimeMillis() / 60_000
        }
    }
    // The periods run up to now: the minute moves the current hour/day, the comparison point and the day/week/month/year boundaries.
    val clock = if (range != StatsRange.All) minute else 0L
    val stats by produceState<Stats?>(null, events, lib, range, clock) {
        value = DiagLog.guard("stats ($range, ${events.size} plays)") { withContext(Dispatchers.Default) { StatsEngine.compute(events, lib, range) } } ?: value
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    com.novcloud.echo.ui.components.OnTabReselect("stats") { list.animateScrollToItem(0) }
    StatsReport(stats, range, list = list) { range = it }
}

/**
 * The stats page opens on Today every time it is opened afresh (leaving the tab or the app forgets the choice); a configuration change
 * that recreates the activity (language) keeps it. Rotation and dark mode do not recreate it, so composition keeps it then.
 */
object StatsTabSelection {
    private var kept: StatsRange? = null

    fun open(): StatsRange = (kept ?: StatsRange.Today).also { kept = null }

    fun close(range: StatsRange, changingConfigurations: Boolean) {
        kept = if (changingConfigurations) range else null
    }
}

private fun android.content.Context.findActivity(): android.app.Activity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c
        c = c.baseContext
    }
    return null
}

@Composable
fun StatsReport(
    stats: Stats?,
    range: StatsRange,
    list: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    onRange: (StatsRange) -> Unit,
) {
    val p = palette
    val date = stats?.date ?: LocalDate.now()
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = LocalBottomInset.current + 28.dp)) {
        item(key = "mast") {
            Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 20.dp, top = 16.dp).reveal(0)) {
                Eyebrow(rangeLine(range, date))
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.stats_title), maxLines = 1, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 34.sp, lineHeight = 40.sp))
                Spacer(Modifier.height(14.dp))
                RangeTabs(range, onRange)
            }
        }
        val s = stats ?: return@LazyColumn
        val today = s.range == StatsRange.Today
        if (s.empty && s.range == StatsRange.All) {
            item { EmptyState(null, stringResource(R.string.stats_empty), Modifier.padding(top = 40.dp)) }
            return@LazyColumn
        }
        item(key = "poster") { Box(Modifier.reveal(2)) { ReportPoster(s, s.date) } }
        var chapter = 0
        // Today's columns are already its 24 hours, so the dial would only repeat them.
        if (!s.empty && !today) {
            val n = ++chapter
            item(key = "rhythm") {
                Chapter(n, stringResource(R.string.stats_rhythm)) {
                    // On a 320dp screen a full-size dial left the peak hour about 90dp, and "12:00" was cut to "12:0": the
                    // dial takes at most half the row and the hour shrinks to fit what is left.
                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val dial = minOf(168.dp, maxWidth * 0.5f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            HourDial(s.hourly, Vermilion, Cobalt, p.rule, MaterialTheme.colorScheme.onSurface, Modifier.size(dial))
                            Spacer(Modifier.width(18.dp))
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.stats_peak_hour), style = MaterialTheme.typography.labelMedium, color = p.muted)
                                val ink = androidx.compose.material3.LocalContentColor.current
                                androidx.compose.foundation.text.BasicText(
                                    formatDate(java.time.LocalTime.of(s.peakHour, 0), R.string.time_peak_hour),
                                    style = EchoType.poster(48.sp), maxLines = 1, softWrap = false, color = { ink },
                                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 24.sp, maxFontSize = 48.sp, stepSize = 1.sp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(periodName(s.peakHour), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black))
                                Text(stringArrayResource(R.array.stats_peak_weekday)[s.peakWeekday], style = MaterialTheme.typography.bodyMedium, color = p.muted)
                            }
                        }
                    }
                }
            }
        }
        val trendIndex = ++chapter
        item(key = "trend") {
            Chapter(trendIndex, stringResource(R.string.stats_trend)) {
                if (s.range != StatsRange.All) PeriodChart(s)
                else RidgeChart(s.trend, trendLabels(s.trend, s.range), Vermilion, Cobalt, p.muted, MaterialTheme.colorScheme.onSurface)
            }
        }
        if (s.empty) return@LazyColumn
        if (s.range != StatsRange.Today && s.range != StatsRange.Week) {
            val n = ++chapter
            item(key = "week") {
                Chapter(n, stringResource(R.string.stats_week)) {
                    TallyWeek(s.weekday, stringArrayResource(R.array.weekdays_short).toList(), p.signal, p.card, p.muted)
                }
            }
        }
        if (s.topArtists.isNotEmpty()) { val n = ++chapter; item(key = "artists") { Chapter(n, stringResource(R.string.stats_top_artists)) { TopArtists(s.topArtists) } } }
        if (s.topSongs.isNotEmpty()) { val n = ++chapter; item(key = "songs") { Chapter(n, stringResource(R.string.stats_on_repeat)) { TopSongs(s.topSongs) } } }
        if (s.topAlbums.isNotEmpty()) { val n = ++chapter; item(key = "albums") { TopAlbums(n, s.topAlbums) } }
        if (s.topGenres.isNotEmpty()) { val n = ++chapter; item(key = "genres") { Chapter(n, stringResource(R.string.stats_genres)) { Genres(s.topGenres) } } }
        val habits = ++chapter
        item(key = "habit") { Chapter(habits, stringResource(R.string.stats_habits)) { Habits(s) } }
    }
}

/**
 * The period so far as columns: Today by clock hour, the week by day (Monday first), the month by day, the year by month.
 * Now's column is vermilion; columns still to come are a faint tick.
 */
@Composable
private fun PeriodChart(s: Stats) {
    val p = palette
    val res = LocalContext.current.resources
    val weekdays = stringArrayResource(R.array.weekdays_short)
    val values = if (s.range == StatsRange.Today) s.hourly else s.trend.map { it.ms }
    val labels = remember(s.range, s.trend, res.locale, weekdays.toList()) {
        when (s.range) {
            StatsRange.Today -> listOf(0, 6, 12, 18).map { it to "%02d".format(it) }
            StatsRange.Week -> s.trend.indices.map { it to weekdays[it] }
            StatsRange.Month -> s.trend.indices.filter { it % 7 == 0 }.map { it to res.formatDate(s.trend[it].date, R.string.date_trend_day) }
            else -> s.trend.indices.filter { it % 3 == 0 }.map { it to res.formatDate(s.trend[it].date, R.string.date_trend_month) }
        }
    }
    PeriodBars(values, s.current, labels, s.range, Cobalt, Vermilion, p.rule, p.muted, Modifier.fillMaxWidth().height(156.dp))
}

@Composable
private fun rangeLine(range: StatsRange, today: LocalDate): String {
    val from = com.novcloud.echo.domain.StatsPeriods.start(range, today) ?: return stringResource(R.string.stats_all_time)
    if (from == today) return formatDate(today, R.string.date_home)
    // The year range names its year once, on its first day.
    val first = if (range == StatsRange.Year) R.string.date_range_day_year else R.string.date_range_day
    return stringResource(R.string.date_range, formatDate(from, first), formatDate(today, R.string.date_range_day))
}

@Composable
private fun periodName(h: Int): String = stringArrayResource(R.array.stats_periods)[
    when (h) {
        in 5..8 -> 0
        in 9..11 -> 1
        in 12..13 -> 2
        in 14..17 -> 3
        in 18..22 -> 4
        else -> 5
    }
]

@Composable
private fun trendLabels(points: List<TrendPoint>, range: StatsRange): List<String> {
    val res = LocalContext.current.resources
    return remember(points, range, res.locale) {
        points.map { pt ->
            when {
                pt.monthly -> res.formatDate(pt.date, R.string.date_trend_month)
                else -> res.formatDate(pt.date, R.string.date_trend_day)
            }
        }
    }
}

@Composable
private fun rangeLabel(r: StatsRange): String = stringResource(
    when (r) {
        StatsRange.Today -> R.string.stats_range_today
        StatsRange.Week -> R.string.stats_range_week
        StatsRange.Month -> R.string.stats_range_month
        StatsRange.Year -> R.string.stats_range_year
        StatsRange.All -> R.string.stats_range_all
    },
)

@Composable
private fun RangeTabs(range: StatsRange, onChange: (StatsRange) -> Unit) {
    val p = palette
    BoxWithConstraints(Modifier.fillMaxWidth().height(40.dp)) {
        val w = maxWidth / StatsRange.entries.size
        val x by animateDpAsState(w * range.ordinal, spring(dampingRatio = 0.7f, stiffness = 480f), label = "seg")
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp).background(p.rule))
        Box(Modifier.align(Alignment.BottomStart).offset(x = x).width(w).height(3.dp).background(p.signal))
        Row(Modifier.fillMaxSize()) {
            StatsRange.entries.forEach { r ->
                val c by animateColorAsState(if (r == range) MaterialTheme.colorScheme.onSurface else p.faint, label = "rc")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null) { onChange(r) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(rangeLabel(r), maxLines = 1, style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (r == range) FontWeight.Black else FontWeight.Medium), color = c)
                }
            }
        }
    }
}

@Composable
private fun ReportPoster(s: Stats, today: LocalDate) {
    val range = s.range
    val minutes = s.totalMs / 60_000
    val hours = minutes / 60
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 18.dp).fillMaxWidth().clip(EchoShape.card).background(Ink).padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EchoMark(Modifier.size(18.dp), color = Paper, core = Vermilion)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Black), color = Paper)
            Spacer(Modifier.weight(1f))
            Text(rangeLine(range, today), style = EchoType.label, color = Paper.copy(alpha = 0.55f))
        }
        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Paper.copy(alpha = 0.14f)))
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            AnimatedNumber(if (hours > 0) hours else minutes, style = EchoType.poster(132.sp), color = Paper)
            Column(Modifier.padding(start = 10.dp, bottom = 18.dp)) {
                Text(
                    if (hours > 0) pluralStringResource(R.plurals.label_hours, hours.toInt()) else pluralStringResource(R.plurals.label_minutes, minutes.toInt()),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black), color = Paper,
                )
                if (hours > 0) Text(stringResource(R.string.duration_minutes, number((minutes % 60).toInt())), style = MaterialTheme.typography.bodyMedium, color = Paper.copy(alpha = 0.6f))
            }
            Spacer(Modifier.weight(1f))
            if (s.comparable) {
                // Minutes, not percent: early in a period the previous one's few minutes make percentages swing wildly.
                val diff = (s.totalMs - s.previousMs) / 60_000
                Column(Modifier.padding(start = 12.dp, bottom = 18.dp), horizontalAlignment = Alignment.End) {
                    Stamp((if (diff >= 0) "+" else "−") + durationText(kotlin.math.abs(diff)), diff >= 0)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(compareCaption(range)), Modifier.widthIn(max = 112.dp), style = EchoType.label,
                        color = Paper.copy(alpha = 0.55f), textAlign = TextAlign.End, maxLines = 2,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            PosterFigure(s.plays.toLong(), pluralStringResource(R.plurals.label_plays, s.plays), Modifier.weight(1f))
            Box(Modifier.width(1.dp).fillMaxHeight().background(Paper.copy(alpha = 0.14f)))
            PosterFigure(s.songs.toLong(), pluralStringResource(R.plurals.label_songs_poster, s.songs), Modifier.weight(1f).padding(start = 14.dp))
            Box(Modifier.width(1.dp).fillMaxHeight().background(Paper.copy(alpha = 0.14f)))
            PosterFigure(s.artists.toLong(), pluralStringResource(R.plurals.label_artists, s.artists), Modifier.weight(1f).padding(start = 14.dp))
        }
        Spacer(Modifier.height(18.dp))
        DayStrip(s.strip, Vermilion, Paper.copy(alpha = 0.08f))
        Spacer(Modifier.height(8.dp))
        Row {
            Text(stripLabel(range, today), style = EchoType.label, color = Paper.copy(alpha = 0.45f))
            Spacer(Modifier.weight(1f))
            Text(count(R.plurals.stats_days_with_music, s.stripDays), style = EchoType.label, color = Paper.copy(alpha = 0.45f))
        }
    }
}

private fun compareCaption(range: StatsRange): Int = when (range) {
    StatsRange.Today -> R.string.stats_vs_yesterday
    StatsRange.Week -> R.string.stats_vs_last_week
    StatsRange.Month -> R.string.stats_vs_last_month
    else -> R.string.stats_vs_last_year
}

/** What the poster's strip shows: the last 28 days (Today, All), Monday to Sunday, the month's days, the year's months. */
@Composable
private fun stripLabel(range: StatsRange, today: LocalDate): String = when (range) {
    StatsRange.Week -> stringResource(R.string.stats_strip_week)
    StatsRange.Month -> formatDate(today, R.string.date_strip_month)
    StatsRange.Year -> formatDate(today, R.string.date_strip_year)
    else -> stringResource(R.string.stats_last_28_days)
}

@Composable
private fun Stamp(text: String, up: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.graphicsLayer { rotationZ = -6f }.background(if (up) Vermilion else Cobalt).padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, style = EchoType.numeral(15.sp), color = Ink, maxLines = 1)
    }
}

@Composable
private fun PosterFigure(value: Long, label: String, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.TextUnit = 34.sp) {
    Column(modifier) {
        AnimatedNumber(value, style = EchoType.poster(size), color = Paper)
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Paper.copy(alpha = 0.55f), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Chapter(index: Int, title: String, content: @Composable ColumnScope.() -> Unit) {
    val p = palette
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 26.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("%02d".format(index), style = EchoType.poster(30.sp), color = p.signal)
            Spacer(Modifier.width(10.dp))
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black), modifier = Modifier.padding(bottom = 2.dp))
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).background(MaterialTheme.colorScheme.onSurface))
        Spacer(Modifier.height(16.dp))
        content()
    }
}

@Composable
private fun TopArtists(list: List<Ranked>) {
    val actions = LocalActions.current
    val p = palette
    val first = list.first()
    val poster = rememberArtistPoster(first.key)
    val logo = rememberArtistLogo(first.key)
    val max = first.ms.coerceAtLeast(1)
    BoxWithConstraints(
        Modifier.fillMaxWidth().aspectRatio(1.25f).echoClick { actions.openArtist(first.key) }
            .clip(EchoShape.card).background(lerp(seededColor(first.key), Ink, 0.5f)),
    ) {
        if (poster != null) AsyncImage(poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Ink.copy(alpha = 0.35f), 0.35f to Color.Transparent, 0.6f to Color.Transparent, 1f to Ink.copy(alpha = 0.9f))))
        Box(Modifier.align(Alignment.Center).fillMaxWidth().height(maxHeight * 0.5f)) { LogoScrim(logo, 0.8f) }
        Text(stringResource(R.string.stats_number_one), Modifier.align(Alignment.TopStart).padding(16.dp), style = EchoType.poster(40.sp), color = Vermilion)
        ArtistNameMark(first.key, logo, maxWidth - 48.dp, maxHeight * 0.3f, Modifier.align(Alignment.Center), textSize = 52.sp, minTextSize = 22.sp)
        Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.Bottom) {
            Text(shortDuration(first.ms), style = EchoType.poster(30.sp), color = Paper)
            Spacer(Modifier.width(10.dp))
            Text(count(R.plurals.plays_count_long, first.plays), style = MaterialTheme.typography.labelMedium, color = Paper.copy(alpha = 0.7f), modifier = Modifier.padding(bottom = 4.dp))
        }
    }
    Spacer(Modifier.height(8.dp))
    list.drop(1).take(5).forEachIndexed { i, r ->
        Row(
            Modifier.fillMaxWidth().clickable { actions.openArtist(r.key) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${i + 2}", Modifier.width(30.dp), style = EchoType.poster(24.sp), color = p.faint)
            ArtistThumb(rememberArtistPoster(r.key), r.key, Modifier.size(42.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(displayArtist(r.title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(shortDuration(r.ms), style = EchoType.numeral(12.sp), color = p.muted)
                }
                Spacer(Modifier.height(6.dp))
                val grow = rememberGrow(r.key, 200 + i * 80)
                Box(Modifier.fillMaxWidth().height(3.dp).background(p.card)) {
                    Box(Modifier.fillMaxWidth(r.ms.toFloat() / max * grow).height(3.dp).background(p.signal.copy(alpha = 0.85f - i * 0.1f)))
                }
            }
        }
    }
}

@Composable
private fun TopSongs(list: List<Ranked>) {
    val actions = LocalActions.current
    val lib by actions.repo.library.collectAsState()
    val p = palette
    list.take(8).forEachIndexed { i, r ->
        val song = r.key.toLongOrNull()?.let { lib.songById[it] }
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = song != null) { song?.let { actions.player.playSong(it, list.mapNotNull { x -> x.key.toLongOrNull()?.let { id -> lib.songById[id] } }) } }
                .padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("%02d".format(i + 1), Modifier.width(44.dp), style = EchoType.poster(if (i == 0) 34.sp else 26.sp), color = if (i < 3) p.signal else p.faint)
            Artwork(r.art, Modifier.size(if (i == 0) 58.dp else 46.dp), EchoShape.cover, r.title)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, style = (if (i == 0) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge).copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(displayArtist(r.subtitle), style = MaterialTheme.typography.bodySmall, color = p.muted, maxLines = 1)
            }
            Text(number(r.plays), style = EchoType.numeral(16.sp))
            Text(pluralStringResource(R.plurals.unit_plays, r.plays), style = MaterialTheme.typography.labelSmall, color = p.muted)
        }
    }
}

@Composable
private fun TopAlbums(index: Int, list: List<Ranked>) {
    val actions = LocalActions.current
    Column(Modifier.padding(top = 26.dp)) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("%02d".format(index), style = EchoType.poster(30.sp), color = palette.signal)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.stats_shelf), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Black), modifier = Modifier.padding(bottom = 2.dp))
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(2.dp).background(MaterialTheme.colorScheme.onSurface))
            Spacer(Modifier.height(16.dp))
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(list, key = { _, r -> r.key }) { i, r ->
                Column(Modifier.width(136.dp).echoClick(corner = 4.dp) { r.key.toLongOrNull()?.let(actions::openAlbum) }) {
                    Box {
                        Artwork(r.art, Modifier.size(136.dp), EchoShape.cover, r.title)
                        Text(
                            "${i + 1}", Modifier.align(Alignment.BottomStart).offset(x = (-2).dp, y = 14.dp).padding(start = 8.dp),
                            style = EchoType.poster(56.sp).copy(shadow = androidx.compose.ui.graphics.Shadow(Ink.copy(alpha = 0.6f), blurRadius = 16f)), color = Paper,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(r.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(shortDuration(r.ms), style = EchoType.numeral(12.sp), color = palette.muted)
                }
            }
        }
    }
}

@Composable
private fun Genres(list: List<Ranked>) {
    val total = list.sumOf { it.ms }.coerceAtLeast(1)
    val p = palette
    GenreBand(list.map { it.ms }, riso, p.card)
    Spacer(Modifier.height(14.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        list.forEachIndexed { i, g ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(riso[i % riso.size]))
                Spacer(Modifier.width(6.dp))
                Text(g.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Text("${g.ms * 100 / total}%", style = EchoType.numeral(12.sp), color = p.muted)
            }
        }
    }
}

@Composable
private fun Habits(s: Stats) {
    val p = palette
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                AnimatedNumber(s.currentStreak.toLong(), style = EchoType.poster(56.sp))
                Text(pluralStringResource(R.plurals.unit_days, s.currentStreak), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black), modifier = Modifier.padding(bottom = 8.dp))
            }
            Text(stringResource(R.string.stats_streak), style = MaterialTheme.typography.labelMedium, color = p.muted)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(minOf(s.longestStreak, 14)) { i ->
                    Box(Modifier.size(width = 6.dp, height = 18.dp).background(if (i < s.currentStreak) p.signal else p.card))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(count(R.plurals.stats_longest_streak, s.longestStreak), style = EchoType.label, color = p.faint)
        }
        Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
            SquareGauge(s.completionRate, Cobalt, p.card, Modifier.fillMaxSize())
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedNumber((s.completionRate * 100).toLong(), format = { "$it%" }, style = EchoType.poster(30.sp))
                Text(stringResource(R.string.stats_completion), style = MaterialTheme.typography.labelSmall, color = p.muted)
            }
        }
    }
}

@Composable
private fun durationText(minutes: Long): String =
    if (minutes >= 60) stringResource(R.string.duration_hours_minutes, number((minutes / 60).toInt()), number((minutes % 60).toInt()))
    else stringResource(R.string.duration_minutes, number(minutes.toInt()))
