package fit.daft.feature.social

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.protocol.Circles
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.GroupRideDraft
import fit.daft.sync.social.PhotoUpload
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftChipSelect
import fit.daft.ui.designsystem.DaftDateField
import fit.daft.ui.designsystem.DaftSwitchRow
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.decodeToImageBitmap

/** What the box above the circle feed is for. */
internal sealed interface Compose {
    data object Post : Compose
    data object Ride : Compose
    data class Edit(val note: CircleNote) : Compose
    data object NewChallenge : Compose

    /** The Challenge Studio, for a new challenge or one of the rider's own. */
    data class Studio(val edit: String?) : Compose
    data object Classic : Compose
}

private const val DAY_MS = 86_400_000L

/** A new post, a group ride, or an edit of one of the rider's own posts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComposeBox(controller: CirclesController, kind: Compose, pickers: SocialPickers, onClose: () -> Unit) {
    val colors = DaftThemeTokens.colors
    val ui = rememberCoroutineScope()
    val note = (kind as? Compose.Edit)?.note
    val isRide = kind is Compose.Ride || note?.ride != null
    val plain = !isRide && note?.type != "challenge"
    val options = controller.reading(kind) { if (note != null) emptyList() else if (isRide) mayIn("rides") else active() }
    val feedCircle = controller.reading { feedCircle() }
    var circle by remember(kind) { mutableStateOf(note?.circle ?: options.firstOrNull { it.id == feedCircle }?.id ?: options.firstOrNull()?.id.orEmpty()) }

    val words = remember(kind) { note?.let { if (plain) splitTitle(it) else "" to it.text } ?: ("" to "") }
    var title by remember(kind) { mutableStateOf(note?.ride?.title ?: words.first) }
    val text = remember(kind) {
        MentionInput(words.second, note?.let { n -> controller.circles.memberNames(n.circle).filter { it.pubkey in n.mentions } }.orEmpty())
    }
    var announce by remember(kind) { mutableStateOf(false) }
    val start = remember(kind) { note?.ride?.startAt }
    var day by remember(kind) { mutableLongStateOf(controller.dates.epochDay(start ?: (controller.now() + DAY_MS))) }
    var clock by remember(kind) { mutableStateOf(start?.let(controller.dates::time) ?: "09:00") }
    var place by remember(kind) { mutableStateOf(note?.ride?.place.orEmpty()) }
    var route by remember(kind) { mutableStateOf<PickedRoute?>(null) }
    val photos = remember(kind) { mutableStateListOf<PhotoUpload>() }
    val keep = remember(kind) { mutableStateListOf<String>().apply { note?.pictures?.forEach { add(it.sha256) } } }
    var status by remember(kind) { mutableStateOf<String?>(null) }
    var sending by remember(kind) { mutableStateOf(false) }

    val needs = daftString("cgroup.needs")
    val empty = daftString("cpost.empty")
    val busyText = daftString("cpost.sending")
    val busyPhoto = daftString("cpost.sendingPhoto")
    val busyRoute = daftString("cgroup.sendingRoute")

    fun send() {
        val body = text.value.text.trim()
        val whole = if (plain) joinTitle(title.trim(), body) else body
        val startAt = if (isRide) controller.dates.moment(day, clock) else null
        if (isRide && (title.isBlank() || startAt == null)) {
            status = needs
            return
        }
        if (plain && whole.isEmpty() && photos.isEmpty() && keep.isEmpty()) {
            status = empty
            return
        }
        sending = true
        status = if (route != null) busyRoute else if (photos.isNotEmpty()) busyPhoto else busyText
        val named = text.named(whole)
        ui.launch {
            val result = when {
                note != null -> controller.edit(note, whole, startAt?.let { GroupRideDraft(title.trim(), it, place.trim()) }, keep.toList(), photos.toList(), named)
                startAt != null -> controller.postRide(circle, title.trim(), startAt, place.trim(), body, route, named)
                else -> controller.post(circle, whole, photos.toList(), announce, named)
            }
            sending = false
            result.onSuccess { onClose() }.onFailure { status = it.message ?: it.toString() }
        }
    }

    DaftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                daftString(if (note != null) "cpost.editTitle" else if (isRide) "cgroup.new" else "cpost.new"),
                style = MaterialTheme.typography.titleMedium, color = colors.ink, fontWeight = FontWeight.Bold,
            )
            if (note == null && options.size > 1 && feedCircle == CirclesController.ALL) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(daftString("cpost.circle"), color = colors.ink)
                    DaftChipSelect(options.map { it.id }, circle, { circle = it }, { id -> options.firstOrNull { it.id == id }?.name.orEmpty() }, daftString("cpost.circle"))
                }
            } else {
                Note(daftString("cpost.inCircle", mapOf("circle" to controller.circleName(circle))))
            }
            if (isRide) {
                Field(title, { title = it.take(120) }, daftString("cgroup.title"))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
                    val shown = controller.dates.moment(day, "12:00")?.let(controller.dates::day).orEmpty()
                    DaftDateField(daftString("cgroup.start"), shown, day, { day = it })
                    Field(clock, { clock = it.take(5) }, daftString("kmp.social.time"), Modifier.width(110.dp), placeholder = "09:00")
                }
                Field(place, { place = it.take(200) }, daftString("cgroup.place"))
            } else if (plain) {
                Field(title, { title = it.take(TITLE_CHARS) }, daftString("cpost.title"))
            }
            MentionField(controller, text, circle, daftString(if (isRide) "cgroup.note" else "cpost.text"), minLines = if (isRide) 2 else 3, max = Circles.CIRCLE_NOTE_MAX)

            if (note == null && isRide) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    SecondaryAction(daftString("cgroup.route")) { ui.launch { pickers.file()?.let { (name, bytes) -> route = controller.readRoute(name, bytes) } } }
                    route?.let {
                        val units = LocalDaftUnits.current
                        Text("${it.route.name.ifBlank { it.fileName }} · ${units.fmtDistance(it.route.distanceM.toDouble())}", color = colors.ink)
                        QuietAction(daftString("share.remove")) { route = null }
                    }
                }
            } else {
                PhotoRow(controller, note, keep, photos, pickers)
            }
            if (note?.ride?.route != null || note?.challenge != null) Note(daftString("cpost.editKeeps"))
            if (note == null && plain && controller.reading(circle) { circles.mayI(circle, "announce") }) {
                DaftSwitchRow(daftString("cpost.pin"), announce, { announce = it })
            }
            status?.let { Text(it, color = colors.ink) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryAction(daftString(if (note != null) "cpost.save" else if (isRide) "cgroup.send" else "cpost.send"), enabled = !sending && circle.isNotEmpty()) { send() }
                QuietAction(daftString("common.cancel"), onClick = onClose)
            }
        }
    }
}

/** The photos that stay, the new ones, and a button for more. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoRow(controller: CirclesController, note: CircleNote?, keep: MutableList<String>, photos: MutableList<PhotoUpload>, pickers: SocialPickers) {
    val had = note?.pictures.orEmpty()
    if (keep.isNotEmpty() || photos.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            had.filter { it.sha256 in keep }.forEach { p ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PhotoBox(controller, p, daftString("cpost.photo"), Modifier.size(96.dp), ContentScale.Crop)
                    QuietAction(daftString("share.remove")) { keep -= p.sha256 }
                }
            }
            PickedPhotos(photos)
        }
    }
    AddPhotos(daftString(if (note == null) "cpost.photo" else "cpost.addPhotos"), Circles.CIRCLE_PHOTOS_MAX - keep.size - photos.size, pickers) { photos += it }
}

@Composable
internal fun PickedPhotos(photos: MutableList<PhotoUpload>) {
    photos.toList().forEach { p ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val picture = remember(p) { runCatching { p.bytes.decodeToImageBitmap() }.getOrNull() }
            if (picture != null) Image(picture, contentDescription = daftString("cpost.photo"), contentScale = ContentScale.Crop, modifier = Modifier.size(96.dp))
            QuietAction(daftString("share.remove")) { photos -= p }
        }
    }
}

@Composable
internal fun AddPhotos(label: String, room: Int, pickers: SocialPickers, onPicked: (List<PhotoUpload>) -> Unit) {
    val ui = rememberCoroutineScope()
    SecondaryAction(label, enabled = room > 0) { ui.launch { onPicked(pickers.photos(room).take(room)) } }
}
