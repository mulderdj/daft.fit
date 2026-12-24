package fit.daft.feature.social

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.sync.social.CircleComment
import fit.daft.sync.social.CircleItem
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.CircleRide
import fit.daft.training.model.TrackCoord
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftSectionHeader
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.daftPageInsets
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import fit.daft.ui.maps.RouteMapPanel
import fit.daft.ui.maps.RouteMapStyle
import fit.daft.ui.maps.RouteMetric
import fit.daft.ui.maps.RouteProfileChart
import fit.daft.ui.maps.RouteTrack
import fit.daft.ui.maps.RouteTrackPoint

/** The file of a shared ride, as the page has it. */
private sealed interface Loaded {
    data object Busy : Loaded
    data object None : Loaded
    data object Failed : Loaded
    class Ready(val bytes: ByteArray) : Loaded
}

/**
 * A ride or post from a circle, read-only: what was shared, the ride's own analysis as far as its
 * file goes ([analysis], from the analysis feature), and the circle's comments.
 * Ported from `views/analysis/circle-ride.js`.
 */
@Composable
fun CirclePostPage(
    controller: CirclesController,
    id: String,
    ownPhoto: ImageBitmap?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    preferNativeMap: Boolean = true,
    analysis: @Composable (CircleRide, ByteArray) -> Unit,
) {
    val colors = DaftThemeTokens.colors
    val x = controller.reading(id) { find(id) }
    LaunchedEffect(id) { controller.refresh() }
    LaunchedEffect(x) { x?.let { controller.seen(it) } }
    Column(
        modifier.fillMaxSize().background(colors.bg).verticalScroll(rememberScrollState()).daftPageInsets().padding(DaftThemeTokens.spacing.s3),
        verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3),
    ) {
        PostHead(controller, x, onBack)
        when (x) {
            null -> Note(daftString("cride.notFound"))
            is CircleRide -> RideBody(controller, x, analysis)
            is CircleNote -> NoteBody(controller, x, preferNativeMap)
        }
        if (x == null) return@Column
        Column(Modifier.feedWidth(), verticalArrangement = Arrangement.spacedBy(DaftThemeTokens.spacing.s3)) {
            ReactionBar(controller, x, comments = 0, onOpen = null)
            Comments(controller, x, ownPhoto)
            if (controller.circles.isMine(x)) {
                ConfirmAction(daftString("share.takeBack"), daftString("cride.takeBackTitle"), daftString("cride.takeBackMsg")) {
                    controller.takeBack(x)
                    onBack()
                }
            }
        }
    }
}

@Composable
private fun PostHead(controller: CirclesController, x: CircleItem?, onBack: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconButton(onClick = onBack) { Icon(DaftIcons.ArrowBack, contentDescription = daftString("analysis.back"), tint = colors.ink) }
        Column(Modifier.weight(1f).padding(top = 8.dp)) {
            val title = when (x) {
                null -> daftString("analysis.notFoundTitle")
                is CircleRide -> controller.titleOf(x)
                is CircleNote -> daftString(
                    when (x.type) {
                        "announce" -> "cpost.announcement"
                        "ride" -> "cgroup.ride"
                        "challenge" -> "ccha.challenge"
                        else -> "cpost.post"
                    },
                )
            }
            Text(title, style = MaterialTheme.typography.titleLarge, color = colors.ink)
            if (x == null) return@Column
            val where = if (controller.circles.get(x.circle)?.hidden != null) daftString("follow.mutual") else controller.circleName(x.circle)
            Note(listOf(x.who, where).filter { it.isNotBlank() }.joinToString(" · "))
            Note(
                when (x) {
                    is CircleRide -> listOf(controller.dates.dayTimeLong(x.summary.startMs), sportName(x.summary.sport)).joinToString(" · ")
                    is CircleNote -> controller.dates.dayTimeLong(x.writtenAtMs)
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RideBody(controller: CirclesController, r: CircleRide, analysis: @Composable (CircleRide, ByteArray) -> Unit) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val s = r.summary
    val run = s.sport.contains("run", ignoreCase = true)
    val facts = listOfNotNull(
        s.distanceM?.takeIf { it > 0 }?.let { "cfeed.distance" to units.fmtDistance(it.toDouble()) },
        "cfeed.time" to fmtDuration(s.durationS),
        s.distanceM?.takeIf { run && it > 0 && s.durationS > 0 }?.let { "analysis.pace" to units.fmtPace(it.toDouble() / s.durationS) },
        s.elevationGainM?.takeIf { it > 0 }?.let { "cfeed.climb" to units.fmtHeight(it.toDouble()) },
        s.avgPowerW?.let { "cfeed.avgPower" to "$it W" },
        s.normalizedPowerW?.let { "cfeed.np" to "$it W" },
        s.avgHrBpm?.let { "cfeed.avgHr" to "$it bpm" },
        s.maxHrBpm?.let { "cfeed.maxHr" to "$it bpm" },
        s.tss?.let { "cfeed.load" to "$it TSS" },
    )
    DaftCard {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            facts.forEach { (key, value) ->
                Column(Modifier.widthIn(min = 72.dp)) {
                    Note(daftString(key))
                    Text(value, style = MaterialTheme.typography.titleMedium, color = colors.ink)
                }
            }
        }
        s.gear?.let { Note(daftString(if (run) "cride.shoes" else "cride.bike", mapOf("name" to it)), Modifier.padding(top = 8.dp)) }
    }
    s.notes?.takeIf { it.isNotBlank() }?.let {
        DaftCard {
            DaftSectionHeader(daftString("cride.notes", mapOf("who" to r.who)))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
    }
    Gallery(controller, r, from = 0)

    var attempt by remember(r.eventId) { mutableIntStateOf(0) }
    val file by produceState<Loaded>(if (r.file == null) Loaded.None else Loaded.Busy, r.file?.sha256, attempt) {
        if (r.file == null) return@produceState
        value = Loaded.Busy
        value = controller.rideFile(r).getOrNull()?.let { Loaded.Ready(it) } ?: Loaded.Failed
    }
    when (val f = file) {
        Loaded.None -> Note(daftString("cride.noFile"))
        Loaded.Busy -> Note(daftString("cride.loading"))
        Loaded.Failed -> Problem(daftString("cride.failed", mapOf("who" to r.who))) { attempt++ }
        is Loaded.Ready -> analysis(r, f.bytes)
    }
}

@Composable
private fun NoteBody(controller: CirclesController, n: CircleNote, preferNativeMap: Boolean) {
    val colors = DaftThemeTokens.colors
    var viewing by remember { mutableStateOf(false) }
    DaftCard(Modifier.feedWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteWords(controller, n, short = false)
            n.pictures.firstOrNull()?.let { p ->
                val ratio = if (p.w > 0 && p.h > 0) (p.w.toFloat() / p.h).coerceIn(0.5f, 2.5f) else 1.5f
                PhotoBox(
                    controller, p, daftString("cpost.photoBy", mapOf("who" to n.who)),
                    Modifier.fillMaxWidth().heightIn(max = 480.dp).aspectRatio(ratio, matchHeightConstraintsFirst = false)
                        .clip(RoundedCornerShape(DaftThemeTokens.radii.small)).background(colors.surface2).clickable { viewing = true },
                    ContentScale.Fit,
                )
            }
            Gallery(controller, n, from = 1)
        }
    }
    if (viewing) PhotoViewer(controller, n.pictures, 0) { viewing = false }
    if (n.challenge != null) ChallengeBody(n)
    if (n.ride?.route == null) return
    var attempt by remember(n.eventId) { mutableIntStateOf(0) }
    val track by produceState<Pair<Boolean, List<TrackCoord>?>>(false to null, n.eventId, attempt) {
        value = false to null
        value = true to controller.trackOf(n)
    }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("analysis.route"))
            val points = track.second
            when {
                !track.first -> Note(daftString("cride.loading"))
                points == null || points.size < 2 -> Problem(daftString("cgroup.routeFailed")) { attempt++ }
                else -> {
                    val line = remember(points) { RouteTrack(points.mapIndexed { i, p -> RouteTrackPoint(p.lat, p.lon, altitudeM = p.altitude, sampleIndex = i) }) }
                    RouteMapPanel(
                        line, if (colors.bg.red < 0.5f) RouteMapStyle.DARK else RouteMapStyle.LIGHT, Modifier.fillMaxWidth().height(280.dp),
                        preferNativeMap = preferNativeMap,
                    )
                    if (points.any { it.altitude != null && it.altitude != points.first().altitude }) {
                        RouteProfileChart(line, setOf(RouteMetric.ELEVATION), Modifier.fillMaxWidth(), height = 90.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Problem(text: String, onRetry: () -> Unit) {
    Column {
        Note(text)
        SecondaryAction(daftString("analysis.tryAgain"), onClick = onRetry)
    }
}

/** Thumbnails of the photos from [from] on, each opening full screen. */
@Composable
private fun Gallery(controller: CirclesController, x: CircleItem, from: Int) {
    val photos = x.pictures
    if (photos.size <= from) return
    var viewing by remember { mutableStateOf<Int?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.drop(from).forEachIndexed { k, p ->
            PhotoBox(
                controller, p, daftString("media.photoOf", mapOf("n" to "${from + k + 1}", "of" to "${photos.size}")),
                Modifier.size(120.dp).clip(RoundedCornerShape(DaftThemeTokens.radii.small)).background(DaftThemeTokens.colors.surface2).clickable { viewing = from + k },
                ContentScale.Crop,
            )
        }
    }
    viewing?.let { PhotoViewer(controller, photos, it) { viewing = null } }
}

@Composable
private fun Comments(controller: CirclesController, x: CircleItem, ownPhoto: ImageBitmap?) {
    val list = controller.reading(x) { circles.comments()[x.coordinate].orEmpty() }
    val input = remember(x.coordinate) { MentionInput() }
    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DaftSectionHeader(daftString("dialog.comments"))
            if (list.isEmpty()) Note(daftString("cride.noComments"))
            list.forEach { CommentRow(controller, x, it, ownPhoto) }
            MentionField(controller, input, x.circle, daftString("cride.commentHint", mapOf("circle" to controller.circleName(x.circle))), minLines = 2, max = 1000)
            PrimaryAction(daftString("dialog.send"), enabled = input.value.text.isNotBlank()) {
                controller.comment(x, input.value.text.trim(), input.named())
                input.clear()
            }
        }
    }
}

@Composable
private fun CommentRow(controller: CirclesController, x: CircleItem, c: CircleComment, ownPhoto: ImageBitmap?) {
    val colors = DaftThemeTokens.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MemberAvatar(controller, c.author, c.who, ownPhoto, 28.dp)
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.who, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = colors.ink)
                Note(controller.dates.dayTime(c.createdAt * 1000))
            }
            Text(mentionText(controller, c.text, c.mentions, x.circle), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
        if (c.author == controller.myKey()) {
            IconButton(onClick = { controller.removeComment(c) }) {
                Icon(DaftIcons.Delete, contentDescription = daftString("dd.deleteComment"), tint = colors.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
}
