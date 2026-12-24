package fit.daft.ui.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.icons.DaftIcons
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemRenderSmokeTest {

    private fun renderOffscreen(width: Int = 800, height: Int = 600, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width = width, height = height) {
            content()
        }
        try {
            val image = scene.render(nanoTime = 1_000_000L)
            assertTrue("Rendered image width must be > 0", image.width == width)
            assertTrue("Rendered image height must be > 0", image.height == height)
        } finally {
            scene.close()
        }
    }

    @Test
    fun rendersAllThemeModesAndMaterialKolorSeedAndPrimitives() {
        val modes = listOf(
            DaftThemeMode.DARK to null,
            DaftThemeMode.LIGHT to null,
            DaftThemeMode.OUTDOOR to null,
            DaftThemeMode.DARK to Color(0xFFE11D48),
            DaftThemeMode.LIGHT to Color(0xFFE11D48),
        )
        for ((mode, seed) in modes) {
            renderOffscreen {
                DaftTheme(mode = mode, seedColor = seed, locale = DaftLocale.FR) {
                    val dests = listOf(
                        DaftNavDestination("ride", "Ride", DaftIcons.DirectionsBike),
                        DaftNavDestination("train", "Plan", DaftIcons.CalendarMonth),
                        DaftNavDestination("stats", "Stats", DaftIcons.TrendingUp),
                    )
                    DaftNavigationShell(
                        destinations = dests,
                        selectedId = "ride",
                        onSelect = {},
                        forcedSizeClass = DaftWindowSizeClass.EXPANDED,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            DaftSectionHeader(title = "Telemetry")
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DaftMetricTile(
                                    label = "Power",
                                    value = "284",
                                    unit = "W",
                                    accentColor = DaftThemeTokens.zones.fillColor(4),
                                    modifier = Modifier.weight(1f),
                                )
                                DaftMetricTile(
                                    label = "HR",
                                    value = "162",
                                    unit = "BPM",
                                    accentColor = DaftThemeTokens.colors.hr,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                (1..7).forEach { z -> DaftZoneBadge(zone = z) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DaftPillToggle(label = "ERG", selected = true, onClick = {}, icon = DaftIcons.Bolt)
                                DaftPillToggle(label = "SIM", selected = false, onClick = {}, icon = DaftIcons.Speed)
                            }
                            DaftSegmentedControl(
                                options = listOf("EN", "FR", "NL"),
                                selected = "FR",
                                onSelect = {},
                                labelOf = { it },
                            )
                            DaftCard(accentStripeColor = DaftThemeTokens.colors.accent) {
                                Text("Card body")
                                Icon(DaftIcons.Df, contentDescription = null)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun rendersCompactAndMediumNavShells() {
        val dests = listOf(
            DaftNavDestination("home", "Home", DaftIcons.Home),
            DaftNavDestination("ride", "Ride", DaftIcons.DirectionsBike),
        )
        renderOffscreen(width = 390, height = 844) {
            DaftTheme(mode = DaftThemeMode.DARK) {
                DaftNavigationShell(dests, "ride", {}, forcedSizeClass = DaftWindowSizeClass.COMPACT) {
                    DaftEmptyState(title = "Empty", message = "No rides yet", icon = DaftIcons.DirectionsRun)
                }
            }
        }
        renderOffscreen(width = 720, height = 400) {
            DaftTheme(mode = DaftThemeMode.LIGHT) {
                DaftNavigationShell(dests, "home", {}, forcedSizeClass = DaftWindowSizeClass.MEDIUM) {
                    DaftErrorState(title = "Error", message = "Offline", retryLabel = "Retry", onRetry = {})
                }
            }
        }
    }
}
