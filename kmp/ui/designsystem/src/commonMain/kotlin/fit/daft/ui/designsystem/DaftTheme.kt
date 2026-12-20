package fit.daft.ui.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fit.daft.ui.designsystem.generated.resources.Res
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_500
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_600
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_700
import fit.daft.ui.designsystem.generated.resources.barlow_condensed_800
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_400
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_500
import fit.daft.ui.designsystem.generated.resources.jetbrains_mono_600
import fit.daft.ui.designsystem.generated.resources.lexend_deca_variable
import org.jetbrains.compose.resources.Font

private val DaftDarkColors = darkColorScheme(
    primary = Color(0xFF0099CC),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFF101112),
    onBackground = Color(0xFFF4F5F6),
    surface = Color(0xFF1A1B1D),
    onSurface = Color(0xFFF4F5F6),
    surfaceVariant = Color(0xFF242628),
    onSurfaceVariant = Color(0xFFB4B9BF),
    outline = Color(0xFF7C8288),
    error = Color(0xFFEF4444),
    tertiary = Color(0xFFFF9900),
)

private val DaftLightColors = lightColorScheme(
    primary = Color(0xFF0A6F97),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F5F6),
    onBackground = Color(0xFF101112),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101112),
    surfaceVariant = Color(0xFFECEEF0),
    onSurfaceVariant = Color(0xFF4A4F55),
    outline = Color(0xFF6E737A),
    error = Color(0xFFB91C1C),
    tertiary = Color(0xFF9E5304),
)

@Composable
fun rememberBarlowCondensed(): FontFamily = FontFamily(
    Font(Res.font.barlow_condensed_500, FontWeight.Medium),
    Font(Res.font.barlow_condensed_600, FontWeight.SemiBold),
    Font(Res.font.barlow_condensed_700, FontWeight.Bold),
    Font(Res.font.barlow_condensed_800, FontWeight.ExtraBold),
)

@Composable
fun rememberJetBrainsMono(): FontFamily = FontFamily(
    Font(Res.font.jetbrains_mono_400, FontWeight.Normal),
    Font(Res.font.jetbrains_mono_500, FontWeight.Medium),
    Font(Res.font.jetbrains_mono_600, FontWeight.SemiBold),
)

@Composable
fun rememberLexendDeca(): FontFamily = FontFamily(
    Font(Res.font.lexend_deca_variable, FontWeight.Normal),
    Font(Res.font.lexend_deca_variable, FontWeight.Medium),
    Font(Res.font.lexend_deca_variable, FontWeight.SemiBold),
    Font(Res.font.lexend_deca_variable, FontWeight.Bold),
)

@Composable
fun DaftTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val displayFont = rememberBarlowCondensed()
    val bodyFont = rememberLexendDeca()
    val monoFont = rememberJetBrainsMono()

    val typography = Typography(
        displayLarge = TextStyle(fontFamily = displayFont, fontWeight = FontWeight.ExtraBold, fontSize = 48.sp, lineHeight = 52.sp),
        headlineMedium = TextStyle(fontFamily = displayFont, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 32.sp),
        titleMedium = TextStyle(fontFamily = bodyFont, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontFamily = bodyFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
        labelSmall = TextStyle(fontFamily = monoFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.5.sp),
        labelMedium = TextStyle(fontFamily = monoFont, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.4.sp),
    )

    MaterialTheme(
        colorScheme = if (darkTheme) DaftDarkColors else DaftLightColors,
        typography = typography,
        content = content,
    )
}

/** Shared status row displayed by Slice 0 Android & Desktop smoke shells. */
data class SmokeCheckItem(
    val name: String,
    val passed: Boolean,
    val detail: String,
)

@Composable
fun SmokeCheckScreen(
    platformLabel: String,
    items: List<SmokeCheckItem>,
    modifier: Modifier = Modifier,
) {
    val allPassed = items.isNotEmpty() && items.all { it.passed }
    val statusColor = if (allPassed) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
    val mono = rememberJetBrainsMono()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "DAFT.FIT KMP",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "SLICE 0 SMOKE CHECK // ${platformLabel.uppercase()}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp))
                    .border(1.dp, statusColor, RoundedCornerShape(6.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (allPassed) "ALL CHECKS PASSED" else if (items.isEmpty()) "RUNNING..." else "CHECK FAILED",
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )
                Text(
                    text = "${items.count { it.passed }}/${items.size}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = mono),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            items.forEach { item ->
                val accent = if (item.passed) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (item.passed) "PASS" else "FAIL",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                        )
                    }
                    Text(
                        text = item.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
