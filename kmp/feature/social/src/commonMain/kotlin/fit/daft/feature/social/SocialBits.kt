package fit.daft.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import fit.daft.ui.designsystem.i18n.daftString
import fit.daft.ui.designsystem.icons.DaftIcons
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.sync.social.MemberName
import fit.daft.training.model.TrackCoord
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.DaftUnits
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/** Read again on every change of the circles or follows. */
@Composable
fun <T> CirclesController.reading(vararg keys: Any?, read: CirclesController.() -> T): T {
    val at by revision.collectAsState()
    return remember(this, at, *keys) { read() }
}

@Composable
internal fun PrimaryAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = colors.accentFill, contentColor = colors.onAccentFill),
    ) { Text(text) }
}

@Composable
internal fun SecondaryAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    FilledTonalButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
    ) { Text(text, color = if (enabled) colors.ink else colors.muted) }
}

/** A "New …" button of the circle feed: its full name, and a shorter one behind a plus. */
internal class NewAction(val name: String, val short: String, val onClick: () -> Unit)

/** The feed's "New …" buttons on one line: by their full names where those fit, else "+ Post", "+ Group ride". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewActions(actions: List<NewAction>, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints(modifier) {
        val names = with(LocalDensity.current) { actions.sumOf { measurer.measure(it.name, style, maxLines = 1).size.width }.toDp() }
        val full = names + NEW_PAD * 2 * actions.size + 8.dp * (actions.size - 1) <= maxWidth
        // More than one line only for text enlarged so far that the short names don't fit either.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEach { a ->
                FilledTonalButton(
                    onClick = a.onClick,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { if (!full) contentDescription = a.name },
                    contentPadding = PaddingValues(horizontal = NEW_PAD),
                ) {
                    if (!full) Icon(DaftIcons.Add, contentDescription = null, tint = colors.ink, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                    Text(if (full) a.name else a.short, color = colors.ink, style = style, maxLines = 1)
                }
            }
        }
    }
}

private val NEW_PAD = 12.dp

@Composable
internal fun QuietAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    val colors = DaftThemeTokens.colors
    TextButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp)) {
        Text(text, color = if (!enabled) colors.muted else if (danger) colors.danger else colors.accent)
    }
}

@Composable
internal fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = DaftThemeTokens.colors.muted)
}

@Composable
internal fun Tag(text: String) {
    val colors = DaftThemeTokens.colors
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = colors.ink, maxLines = 1,
        modifier = Modifier.background(colors.surface2, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
internal fun Field(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    readOnly: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) {
    val colors = DaftThemeTokens.colors
    OutlinedTextField(
        value = value, onValueChange = onValue, modifier = modifier.fillMaxWidth(), singleLine = singleLine, readOnly = readOnly,
        label = { Text(label) }, placeholder = placeholder?.let { { Text(it, color = colors.muted) } }, keyboardOptions = keyboard,
        colors = fieldColors(),
    )
}

@Composable
private fun fieldColors() = DaftThemeTokens.colors.let { colors ->
    OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.ink, unfocusedTextColor = colors.ink, focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.borderControl, focusedLabelColor = colors.accent, unfocusedLabelColor = colors.muted,
    )
}

// --- pictures --------------------------------------------------------------------------------

@Composable
internal fun rememberPicture(controller: CirclesController, sha256: String?, key: String?): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, controller, sha256) { value = if (sha256 != null && key != null) controller.picture(sha256, key) else null }
    return picture
}

/** Opens a rider's profile from their photo or name; null where there is nowhere to go. */
val LocalOpenRider = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** Makes a rider's photo or name open their profile, except the user's own. */
@Composable
internal fun Modifier.opensRider(controller: CirclesController, author: String): Modifier {
    val open = LocalOpenRider.current
    return if (open == null || author == controller.myKey()) this else clickable(onClickLabel = daftString("kmp.rider.open"), role = Role.Button) { open(author) }
}

/** A member's photo from the circle, the rider's own on their posts, else the first letter. */
@Composable
internal fun MemberAvatar(controller: CirclesController, author: String, who: String, ownPhoto: ImageBitmap?, size: Dp = 32.dp) {
    val colors = DaftThemeTokens.colors
    val mine = author == controller.myKey()
    val file = controller.reading(author) { if (mine) null else avatarOf(author) }
    val photo = if (mine) ownPhoto else rememberPicture(controller, file?.sha256, file?.key)
    Box(Modifier.size(size).clip(CircleShape).background(colors.surface2).opensRider(controller, author), contentAlignment = Alignment.Center) {
        if (photo != null) {
            Image(photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(who.take(1).uppercase(), color = colors.ink, fontWeight = FontWeight.Bold, fontSize = maxOf(14f, size.value * 0.42f).sp)
        }
    }
}

/** The route with its height profile under it, without a basemap: for a tile. */
@Composable
internal fun TrackThumbnail(track: List<TrackCoord>, modifier: Modifier = Modifier) {
    val colors = DaftThemeTokens.colors
    Canvas(modifier.background(colors.surface2)) {
        if (track.size < 2) return@Canvas
        val heights = track.mapNotNull { it.altitude }.takeIf { it.size >= 2 }
        val foot = if (heights != null) size.height * 0.3f else 0f
        // Web Mercator, so the route keeps its shape
        fun mx(lon: Double) = (lon + 180.0) / 360.0
        fun my(lat: Double): Double = sin(lat.coerceIn(-85.0, 85.0) * PI / 180.0).let { 0.5 - ln((1 + it) / (1 - it)) / (4 * PI) }
        val xs = track.map { mx(it.lon) }
        val ys = track.map { my(it.lat) }
        val pad = 8.dp.toPx()
        val area = Size((size.width - 2 * pad).coerceAtLeast(1f), (size.height - foot - 2 * pad).coerceAtLeast(1f))
        val scale = minOf(area.width / (xs.max() - xs.min()).coerceAtLeast(1e-9), area.height / (ys.max() - ys.min()).coerceAtLeast(1e-9))
        val ox = pad + (area.width - (xs.max() - xs.min()) * scale) / 2
        val oy = pad + (area.height - (ys.max() - ys.min()) * scale) / 2
        val line = Path()
        for (i in track.indices) {
            val x = (ox + (xs[i] - xs.min()) * scale).toFloat()
            val y = (oy + (ys[i] - ys.min()) * scale).toFloat()
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        drawPath(line, colors.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (heights == null) return@Canvas
        val low = heights.min()
        val span = (heights.max() - low).coerceAtLeast(20.0)
        val profile = Path().apply { moveTo(0f, size.height) }
        heights.forEachIndexed { i, h -> profile.lineTo(i * size.width / (heights.size - 1), size.height - ((h - low) / span * foot * 0.9).toFloat()) }
        profile.lineTo(size.width, size.height)
        profile.close()
        drawPath(profile, colors.good.copy(alpha = 0.35f))
    }
}

// --- words -----------------------------------------------------------------------------------

/** The text with each named member's @Name marked. */
@Composable
internal fun mentionText(controller: CirclesController, text: String, mentions: List<String>, circle: String): AnnotatedString {
    if (mentions.isEmpty()) return AnnotatedString(text)
    val names = controller.reading(circle, mentions) {
        circles.memberNames(circle, all = true).filter { it.pubkey in mentions }.map { "@${it.name}" }.distinct().sortedByDescending { it.length }
    }
    return markMentions(text, names, DaftThemeTokens.colors.accent)
}

internal fun markMentions(text: String, names: List<String>, color: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val hit = names.firstOrNull { text.startsWith(it, i) }
        if (hit == null) {
            append(text[i++])
        } else {
            pushStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold))
            append(hit)
            pop()
            i += hit.length
        }
    }
}

/** The `@word` being typed just before the caret: its words and where the @ is. */
internal fun mentionBeingTyped(value: TextFieldValue): Pair<String, Int>? {
    val before = value.text.take(value.selection.start)
    val m = Regex("(^|\\s)@([^\\s@]{0,30})$").find(before) ?: return null
    val query = m.groupValues[2]
    return query to before.length - query.length - 1
}

/** What the rider writes, and the members picked while typing @. */
class MentionInput(text: String = "", picked: List<MemberName> = emptyList()) {
    var value by mutableStateOf(TextFieldValue(text))
    private val names = mutableStateMapOf<String, String>().apply { picked.forEach { put(it.name, it.pubkey) } }

    fun pick(m: MemberName) {
        val (query, at) = mentionBeingTyped(value) ?: return
        val end = at + 1 + query.length
        val text = "${value.text.take(at)}@${m.name} ${value.text.drop(end)}"
        value = TextFieldValue(text, TextRange(at + m.name.length + 2))
        names[m.name] = m.pubkey
    }

    /** The members still named in [text]: picked, and their @Name still there. */
    fun named(text: String = value.text): List<String> = names.filterKeys { "@$it" in text }.values.distinct()
    fun clear() {
        value = TextFieldValue("")
        names.clear()
    }
}

/** A text box where @ offers the members of [circle]. */
@Composable
internal fun MentionField(
    controller: CirclesController,
    input: MentionInput,
    circle: String,
    label: String,
    modifier: Modifier = Modifier,
    minLines: Int = 3,
    max: Int = 4000,
) {
    val colors = DaftThemeTokens.colors
    val members = controller.reading(circle) { circles.memberNames(circle) }
    val typed = mentionBeingTyped(input.value)?.first?.lowercase()
    val offered = if (typed == null) emptyList() else members.filter { it.name.lowercase().let { n -> n.startsWith(typed) || " $typed" in n } }.take(6)
    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = input.value, onValueChange = { if (it.text.length <= max) input.value = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text(label) }, minLines = minLines, colors = fieldColors(),
        )
        if (offered.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(colors.surface2)) {
                offered.forEach { m ->
                    Text(
                        m.name, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { input.pick(m) }.padding(12.dp),
                    )
                }
            }
        }
    }
}

// --- figures ---------------------------------------------------------------------------------

internal fun DaftUnits.fmtDistance(m: Double): String {
    val v = ofMeters(m)
    val tenth = (v * 10).roundToInt()
    return "${tenth / 10}.${tenth % 10} $distance"
}

internal fun DaftUnits.fmtHeight(m: Double): String = "${ofHeight(m).roundToInt()} $height"

internal fun fmtDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
}

@Composable
internal fun sportName(sport: String): String {
    val key = "sport.${sport.lowercase()}"
    return daftString(key).takeIf { it != key } ?: sport.replaceFirstChar { it.uppercase() }
}
