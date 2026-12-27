package fit.daft.feature.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.DaftCard
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.LocalDaftUnits
import fit.daft.ui.designsystem.i18n.daftString
import kotlin.math.roundToLong

/** The public rides of the riders followed, and what mutual followers shared. From `views/training/following-feed.js`. */
@Composable
fun FollowingFeed(controller: CirclesController, onOpen: (String) -> Unit, modifier: Modifier = Modifier, header: @Composable () -> Unit = {}) {
    val public by controller.publicRides.collectAsState()
    val who = controller.reading { followed().map { it.pubkey } }
    LaunchedEffect(controller, who) {
        controller.refresh()
        controller.loadPublic()
    }
    val items = controller.reading(public) { following(public.orEmpty()) }
    val pad = DaftThemeTokens.spacing.s3
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = pad), verticalArrangement = Arrangement.spacedBy(pad)) {
        item("header") { header() }
        if (items.isEmpty()) item("none") { Note(daftString(if (public == null) "follow.loading" else "follow.nothing")) }
        items(items) { x -> FollowingTile(controller, x, onOpen) }
        item("end") { Spacer(Modifier.size(pad)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FollowingTile(controller: CirclesController, x: FollowingItem, onOpen: (String) -> Unit, showWho: Boolean = true) {
    val colors = DaftThemeTokens.colors
    val units = LocalDaftUnits.current
    val mutual = (x as? FollowingItem.Mutual)?.ride
    val post = (x as? FollowingItem.Public)?.post
    val s = mutual?.summary
    val stats = listOfNotNull(
        (s?.distanceM?.toDouble() ?: post?.distanceM?.toDouble())?.takeIf { it > 0 }?.let { units.fmtDistance(it) },
        (s?.durationS ?: post?.durationS)?.takeIf { it > 0 }?.let { fmtDuration(it) },
        (s?.elevationGainM?.toDouble() ?: post?.elevationGainM?.toDouble())?.takeIf { it > 0 }?.let { "+${units.fmtHeight(it)}" },
        (s?.avgPowerW ?: post?.avgPowerW?.roundToLong())?.let { "$it W" },
        (s?.avgHrBpm ?: post?.avgHrBpm?.roundToLong())?.let { "$it bpm" },
    )
    val open = if (mutual != null) Modifier.feedWidth().clickable(role = Role.Button) { onOpen(controller.idOf(mutual)) } else Modifier.feedWidth()
    DaftCard(open) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (showWho) {
                    val author = mutual?.author ?: (x as FollowingItem.Public).post.pubkey
                    Text(mutual?.who ?: (x as FollowingItem.Public).who, Modifier.opensRider(controller, author), color = colors.ink, fontWeight = FontWeight.SemiBold)
                }
                Note(controller.dates.day(x.at))
                if (mutual != null && showWho) Tag(daftString("follow.mutual"))
            }
            Text((s?.name ?: post?.title).orEmpty().ifBlank { daftString("follow.ride") }, color = colors.ink, fontWeight = FontWeight.Bold)
            if (stats.isNotEmpty()) Text(stats.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.ink)
        }
    }
}
