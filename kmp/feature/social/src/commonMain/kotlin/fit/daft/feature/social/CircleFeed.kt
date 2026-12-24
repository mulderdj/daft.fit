package fit.daft.feature.social

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fit.daft.protocol.Circles
import fit.daft.protocol.ParsedCirclePhoto
import fit.daft.sync.social.CircleComment
import fit.daft.sync.social.CircleItem
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.CircleRide
import fit.daft.sync.social.PhotoUpload
import fit.daft.training.model.TrackCoord
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftMenuItem
import fit.daft.ui.designsystem.DaftOverflowMenu
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.OnBack
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Photos (made small already) and files the rider picks. */
class SocialPickers(
    val photos: suspend (max: Int) -> List<PhotoUpload> = { emptyList() },
    val file: suspend () -> Pair<String, ByteArray>? = { null },
)

private const val PAGE = 20
private const val PREVIEW_CHARS = 220
internal const val TITLE_CHARS = 80

internal val REACT_EMOJI: Map<String, String> = mapOf("like" to "👍", "heart" to "❤️", "fire" to "🔥", "clap" to "👏", "strong" to "💪")

/** A plain post with more than one line takes its first short line as the title; a single line is all text. */
internal fun splitTitle(n: CircleNote): Pair<String, String> {
    val text = n.text.trim()
    val first = text.substringBefore('\n').trim()
    val rest = text.substringAfter('\n', "").trim()
    val titled = (n.type == "post" || n.type == "announce") && rest.isNotEmpty() && first.length <= TITLE_CHARS
    return if (titled) first to rest else "" to text
}

internal fun joinTitle(title: String, body: String): String = if (title.isNotEmpty() && body.isNotEmpty()) "$title\n$body" else title.ifEmpty { body }

internal fun previewOf(body: String): Pair<String, Boolean> {
    if (body.length <= PREVIEW_CHARS) return body to false
    val cut = body.take(PREVIEW_CHARS)
    val space = cut.lastIndexOf(' ')
    return (if (space > PREVIEW_CHARS * 0.6) cut.take(space) else cut).trimEnd() to true
}

/**
 * The circle feed: what the rider's circles shared and posted, their own too. A tap opens the post.
 * Ported from `views/training/circle-feed.js`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CircleFeed(
    controller: CirclesController,
    pickers: SocialPickers,
    ownPhoto: ImageBitmap?,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
) {
    val feed = controller.reading { feed() }
    val chosen = controller.reading { feedCircle() }
    val comments = controller.reading { circles.comments() }
    var shown by remember(chosen) { mutableIntStateOf(PAGE) }
    var writing by remember { mutableStateOf<Compose?>(null) }
    OnBack(writing != null) { writing = null }
    val kit = LocalChallenges.current
    LaunchedEffect(controller) { controller.refresh() }
    val count = maxOf(shown, feed.pinned + PAGE)
    val pad = DaftThemeTokens.spacing.s3
    fun open(x: CircleItem) {
        controller.seen(x)
        onOpen(controller.idOf(x))
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = pad, vertical = 0.dp), verticalArrangement = Arrangement.spacedBy(pad)) {
        item("header") { header() }
        item("compose") {
            Column(Modifier.feedWidth()) {
                when (val w = writing) {
                    null -> {
                        val here = controller.reading(chosen) { active().filter { chosen == CirclesController.ALL || it.id == chosen } }
                        val rides = controller.reading(here) { mayIn("rides", here) }.isNotEmpty()
                        val challenges = kit != null && controller.reading(here) { mayIn("challenges", here) }.isNotEmpty()
                        NewActions(
                            buildList {
                                add(NewAction(daftString("cpost.new"), daftString("kmp.social.post")) { writing = Compose.Post })
                                if (rides) add(NewAction(daftString("cgroup.new"), daftString("kmp.social.groupRide")) { writing = Compose.Ride })
                                if (challenges) add(NewAction(daftString("ccha.new"), daftString("kmp.social.challenge")) { writing = Compose.NewChallenge })
                            },
                        )
                    }
                    Compose.NewChallenge -> kit?.let { k -> ChallengePostBox(k, onStudio = { writing = Compose.Studio(null) }) { writing = null } }
                    is Compose.Studio -> kit?.let { k ->
                        ChallengeStudio(k.controller, k.actions, w.edit, onClassic = { writing = Compose.Classic }, onClose = { writing = null }, circle = chosen)
                    }
                    Compose.Classic -> kit?.let { k -> ChallengeBuilder(k.controller, k.actions) { writing = Compose.NewChallenge } }
                    else -> ComposeBox(controller, w, pickers) { writing = null }
                }
            }
        }
        if (feed.items.isEmpty()) item("none") { Note(daftString("cfeed.none")) }
        itemsIndexed(feed.items.take(count), key = { _, x -> controller.idOf(x) }) { _, x ->
            CircleTile(
                controller, x, comments[x.coordinate].orEmpty(), ownPhoto, Modifier.feedWidth(), onOpen = { open(x) },
                onEdit = (x as? CircleNote)?.takeIf { controller.circles.isMine(it) }?.let { n -> { writing = Compose.Edit(n) } },
                onEditChallenge = { writing = Compose.Studio(it) },
            )
        }
        val left = feed.items.size - count
        if (left > 0) item("more") { SecondaryAction(daftString("feed.showMore", mapOf("count" to "$left"))) { shown += PAGE } }
        item("end") { Spacer(Modifier.size(pad)) }
    }
}

@Composable
internal fun Modifier.feedWidth(): Modifier = this.fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = DaftThemeTokens.sizes.formMax)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CircleTile(
    controller: CirclesController,
    x: CircleItem,
    comments: List<CircleComment>,
    ownPhoto: ImageBitmap?,
    modifier: Modifier,
    onOpen: () -> Unit,
    onEdit: (() -> Unit)?,
    onEditChallenge: (String) -> Unit = {},
) {
    val colors = DaftThemeTokens.colors
    val note = x as? CircleNote
    val label = daftString("cfeed.openAria", mapOf("who" to x.who, "name" to controller.titleOf(x), "date" to controller.dates.day(controller.timeOf(x))))
    DaftCard(
        modifier.clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = label },
        accentStripeColor = if (note?.type == "announce" || note?.type == "ride") colors.accent else null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TileHead(controller, x, ownPhoto, onEdit, onEditChallenge)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (x.pictures.isNotEmpty() || controller.hasTrack(x)) {
                    MediaSquare(controller, x, onOpen, Modifier.size(120.dp))
                } else if (note?.challenge != null) {
                    ChallengeArt(note, Modifier.size(120.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (x is CircleRide) RideWords(controller, x) else if (note != null) NoteWords(controller, note, short = true)
                }
            }
            if (note?.challenge != null) ChallengeTop(note)
            comments.lastOrNull()?.let { c ->
                Text(
                    buildAnnotatedString {
                        append("${c.who}: ")
                        append(mentionText(controller, c.text, c.mentions, x.circle))
                    },
                    style = MaterialTheme.typography.bodySmall, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            ReactionBar(controller, x, comments.size, onOpen)
        }
    }
}

/** Who, what kind of post, which circle, and for the rider's own: edit, pin or unpin. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TileHead(controller: CirclesController, x: CircleItem, ownPhoto: ImageBitmap?, onEdit: (() -> Unit)?, onEditChallenge: (String) -> Unit = {}) {
    val colors = DaftThemeTokens.colors
    val note = x as? CircleNote
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MemberAvatar(controller, x.author, x.who, ownPhoto)
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(x.who, color = colors.ink, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (note?.type) {
                "announce" -> Tag(daftString("cpost.announcement"))
                "ride" -> Tag(daftString("cgroup.ride"))
                "challenge" -> Tag(daftString("ccha.challenge"))
            }
            Note(if (controller.circles.get(x.circle)?.hidden != null) daftString("follow.mutual") else controller.circleName(x.circle))
            if (controller.reading(x) { circles.isMentioned(x) }) {
                val named = daftString("mention.marker")
                Text("@", color = colors.accent, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { contentDescription = named })
            }
            if (note != null && controller.reading(x) { circles.isUpdated(x) }) {
                Text(daftString("cpost.updated"), style = MaterialTheme.typography.labelSmall, color = colors.accent)
            } else if (note?.postedAt != null) {
                Note(daftString("cpost.edited"))
            }
        }
        if (note != null && onEdit != null) {
            val pinned = note.type == "announce"
            val canPin = (pinned || note.type == "post") && controller.circles.mayI(note.circle, "announce")
            val challenge = ownChallenge(note)
            DaftOverflowMenu(
                items = buildList {
                    add(DaftMenuItem(daftString("cpost.edit"), icon = DaftIcons.Edit, onClick = onEdit))
                    if (challenge != null) add(DaftMenuItem(daftString("ch.edit.title"), icon = DaftIcons.Edit) { onEditChallenge(challenge) })
                    if (canPin) add(DaftMenuItem(daftString(if (pinned) "cpost.unpin" else "cpost.pinIt"), icon = if (pinned) DaftIcons.KeepOff else DaftIcons.Keep) { controller.pin(note, !pinned) })
                },
                contentDescription = daftString("cpost.options"),
            )
        }
    }
}

@Composable
private fun RideWords(controller: CirclesController, r: CircleRide) {
    val colors = DaftThemeTokens.colors
    val s = r.summary
    val units = LocalDaftUnits.current
    Text(controller.titleOf(r), color = colors.ink, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Note(controller.dates.day(s.startMs))
    Text(
        listOfNotNull(sportName(s.sport), s.distanceM?.takeIf { it > 0 }?.let { units.fmtDistance(it.toDouble()) }, fmtDuration(s.durationS), s.tss?.let { "$it TSS" }).joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium, color = colors.ink,
    )
    val more = listOfNotNull(s.normalizedPowerW?.let { "$it W NP" }, s.avgHrBpm?.let { "$it bpm" })
    if (more.isNotEmpty()) Note(more.joinToString(" · "))
}

/** A note's words: the start of them on a tile ([short]), all of them on its page. */
@Composable
internal fun NoteWords(controller: CirclesController, n: CircleNote, short: Boolean) {
    val colors = DaftThemeTokens.colors
    if (n.ride != null) GroupRideWords(controller, n, short)
    if (n.challenge != null) ChallengeWords(n, short)
    val (title, body) = splitTitle(n)
    if (title.isNotEmpty()) Text(title, color = colors.ink, fontWeight = FontWeight.Bold)
    if (n.ride == null) Note(controller.dates.dayTime(n.writtenAtMs))
    if (body.isEmpty()) return
    val (start, more) = if (short) previewOf(body) else body to false
    val words = mentionText(controller, start, n.mentions, n.circle)
    val readMore = daftString("cpost.readMore")
    Text(
        buildAnnotatedString {
            append(words)
            if (more) {
                append("… ")
                pushStyle(androidx.compose.ui.text.SpanStyle(color = colors.accent))
                append(readMore)
                pop()
            }
        },
        style = MaterialTheme.typography.bodyMedium, color = colors.ink,
    )
}

/** When, where, the route's figures and who comes. */
@Composable
private fun GroupRideWords(controller: CirclesController, n: CircleNote, short: Boolean) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val r = n.ride ?: return
    val going = controller.reading(n) { goingTo(n) }.going
    Text(r.title, color = colors.ink, fontWeight = FontWeight.Bold)
    Text(controller.dates.dayTimeLong(r.startAt), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
    if (r.place.isNotBlank()) Text(daftString("cgroup.meet", mapOf("place" to r.place)), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
    r.route?.let { route ->
        Note(listOfNotNull(route.name.ifBlank { null }, units.fmtDistance(route.distanceM.toDouble()), route.climbM?.takeIf { it > 0 }?.let { "↑ ${units.fmtHeight(it.toDouble())}" }).joinToString(" · "))
    }
    val count = daftString(if (going.size == 1) "cgroup.oneGoing" else "cgroup.nGoing", mapOf("n" to "${going.size}"))
    Note(if (short || going.isEmpty()) count else "$count: ${going.joinToString(", ")}")
}

/** Reactions with a picker, comments, and for a group ride still to come: going or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReactionBar(controller: CirclesController, x: CircleItem, comments: Int, onOpen: (() -> Unit)?) {
    val colors = DaftThemeTokens.colors
    var picking by remember(x.coordinate) { mutableStateOf(false) }
    val all = controller.reading(x) { circles.reactions()[x.coordinate].orEmpty() }
    val mine = all.firstOrNull { it.author == controller.myKey() }?.answer
    val counts = all.groupingBy { it.answer }.eachCount()
    val pick = daftString("cbar.react")
    val given = daftString("cbar.reactions", mapOf("n" to "${all.size}"))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        BarButton(if (all.isEmpty()) pick else given, on = mine != null, onClick = { picking = !picking }) {
            if (all.isEmpty()) {
                Icon(DaftIcons.ThumbUp, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
            } else {
                Text(Circles.CIRCLE_REACTIONS.filter { it in counts }.sortedByDescending { counts.getValue(it) }.joinToString("") { REACT_EMOJI.getValue(it) }, fontSize = 15.sp)
                Text("${all.size}", color = colors.ink, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (onOpen != null) {
            BarButton(daftString("cbar.comments", mapOf("n" to "$comments")), on = false, onClick = onOpen) {
                Icon(DaftIcons.ChatBubble, contentDescription = null, tint = colors.muted, modifier = Modifier.size(18.dp))
                if (comments > 0) Text("$comments", color = colors.ink, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (x is CircleNote && x.challenge != null) ChallengeJoin(x)
        val ride = (x as? CircleNote)?.ride
        if (ride != null && ride.startAt > controller.now()) {
            val answer = controller.reading(x) { goingTo(x) }.mine
            if (answer == "going") PrimaryAction(daftString("cgroup.going")) { controller.answer(x, true) } else SecondaryAction(daftString("cgroup.going")) { controller.answer(x, true) }
            if (answer == "no") PrimaryAction(daftString("cgroup.notGoing")) { controller.answer(x, false) } else SecondaryAction(daftString("cgroup.notGoing")) { controller.answer(x, false) }
        }
    }
    if (picking) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Circles.CIRCLE_REACTIONS.forEach { k ->
                BarButton(daftString("cbar.reactWith", mapOf("name" to daftString("cbar.react.$k"))), on = mine == k, onClick = {
                    picking = false
                    controller.react(x, k)
                }) {
                    Text(REACT_EMOJI.getValue(k), fontSize = 20.sp)
                    counts[k]?.let { Text("$it", color = colors.ink, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun BarButton(label: String, on: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    val colors = DaftThemeTokens.colors
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(CircleShape)
            .background(if (on) colors.surface2 else Color.Transparent).clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                selected = on
            }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) { content() }
}

/** The photos first, then the route with its height profile; swipe sideways for more. */
@Composable
internal fun MediaSquare(controller: CirclesController, x: CircleItem, onOpen: () -> Unit, modifier: Modifier) {
    val colors = DaftThemeTokens.colors
    var viewing by remember { mutableStateOf<Int?>(null) }
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    val pictures = x.pictures
    Box(modifier.clip(shape).background(colors.surface2)) {
        Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
            pictures.forEachIndexed { i, p ->
                PhotoBox(controller, p, daftString("media.photoOf", mapOf("n" to "${i + 1}", "of" to "${pictures.size}")), Modifier.size(120.dp).clickable { viewing = i }, ContentScale.Crop)
            }
            if (controller.hasTrack(x)) {
                val track by produceState<List<TrackCoord>?>(null, controller, x.eventId) { value = controller.trackOf(x) }
                val route = daftString("media.route")
                TrackThumbnail(track.orEmpty(), Modifier.size(120.dp).clickable(onClick = onOpen).semantics { contentDescription = route })
            }
        }
        val n = pictures.size + if (controller.hasTrack(x)) 1 else 0
        if (n > 1) {
            Text(
                "$n", Modifier.align(Alignment.BottomEnd).padding(4.dp).background(colors.surface, CircleShape).padding(horizontal = 6.dp),
                style = MaterialTheme.typography.labelSmall, color = colors.ink,
            )
        }
    }
    viewing?.let { PhotoViewer(controller, pictures, it) { viewing = null } }
}

@Composable
internal fun PhotoBox(controller: CirclesController, p: ParsedCirclePhoto, label: String, modifier: Modifier, scale: ContentScale) {
    // null: still loading; a failed photo says so
    val state by produceState<Pair<Boolean, ImageBitmap?>>(false to null, controller, p.sha256) { value = true to controller.picture(p.sha256, p.key) }
    Box(modifier, contentAlignment = Alignment.Center) {
        val picture = state.second
        when {
            picture != null -> Image(picture, contentDescription = label, contentScale = scale, modifier = Modifier.fillMaxSize())
            state.first -> Note(daftString("cpost.photoFailed"), Modifier.padding(8.dp))
            else -> CircularProgressIndicator(Modifier.size(20.dp), color = DaftThemeTokens.colors.accent, strokeWidth = 2.dp)
        }
    }
}

/** The photos full screen, one at a time. */
@Composable
internal fun PhotoViewer(controller: CirclesController, photos: List<ParsedCirclePhoto>, start: Int, onClose: () -> Unit) {
    var at by remember { mutableIntStateOf(start.coerceIn(photos.indices)) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            PhotoBox(controller, photos[at], daftString("media.photoOf", mapOf("n" to "${at + 1}", "of" to "${photos.size}")), Modifier.fillMaxSize(), ContentScale.Fit)
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Icon(DaftIcons.Close, contentDescription = daftString("common.close"), tint = Color.White)
            }
            if (photos.size > 1) {
                Row(Modifier.align(Alignment.BottomCenter).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { at = (at + photos.size - 1) % photos.size }) { Icon(DaftIcons.ChevronLeft, contentDescription = daftString("media.prev"), tint = Color.White) }
                    Text("${at + 1} / ${photos.size}", color = Color.White, modifier = Modifier.width(56.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    IconButton(onClick = { at = (at + 1) % photos.size }) { Icon(DaftIcons.ChevronRight, contentDescription = daftString("media.next"), tint = Color.White) }
                }
            }
        }
    }
}
