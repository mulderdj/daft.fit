package fit.daft.feature.social

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import fit.daft.protocol.grading.QrCode
import fit.daft.ui.designsystem.DaftThemeTokens

/**
 * Pure Compose QR matrix renderer backed by `:core:protocol`'s zero-dependency [QrCode.qrMatrix].
 * Always draws a crisp white quiet zone for reliable camera scanning in dark & light themes.
 */
@Composable
fun SocialQrMatrixView(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 192.dp,
    quietZoneModules: Int = 3,
) {
    val matrixResult = remember(content) {
        runCatching { QrCode.qrMatrix(content) }
    }
    val shape = RoundedCornerShape(DaftThemeTokens.radii.medium)
    val colors = DaftThemeTokens.colors

    val matrix = matrixResult.getOrNull()
    if (matrix == null || matrix.isEmpty()) {
        Box(
            modifier = modifier
                .size(size)
                .background(colors.recessed, shape)
                .border(1.dp, colors.line, shape)
                .padding(DaftThemeTokens.spacing.s3),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "QR payload exceeds capacity",
                style = MaterialTheme.typography.bodySmall,
                color = colors.muted,
            )
        }
        return
    }

    Box(
        modifier = modifier
            .size(size)
            .background(Color.White, shape)
            .border(1.dp, colors.borderControl, shape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val n = matrix.size
            val total = n + quietZoneModules * 2
            val cell = minOf(this.size.width, this.size.height) / total.toFloat()
            drawRect(color = Color.White, size = this.size)
            for (r in 0 until n) {
                val row = matrix[r]
                for (c in 0 until n) {
                    if (row[c].toInt() != 0) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset((c + quietZoneModules) * cell, (r + quietZoneModules) * cell),
                            size = Size(cell + 0.35f, cell + 0.35f),
                        )
                    }
                }
            }
        }
    }
}
