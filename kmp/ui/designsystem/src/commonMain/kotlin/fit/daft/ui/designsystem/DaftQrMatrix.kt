package fit.daft.ui.designsystem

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Draws a QR code from a precomputed module matrix (`true` = dark), always pure black on pure white
 * with a white quiet zone, whatever the theme (dark, light or outdoor), so any camera can read it.
 * Callers compute the matrix (e.g. `QrCode.qrMatrix` in `:core:protocol`), which keeps this module
 * free of protocol code. A `null` or empty matrix shows [unavailableText] instead.
 */
@Composable
fun DaftQrMatrix(
    matrix: List<BooleanArray>?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 192.dp,
    quietZoneModules: Int = 4,
    unavailableText: String = "QR unavailable",
) {
    val colors = DaftThemeTokens.colors
    val shape = RoundedCornerShape(DaftThemeTokens.radii.small)
    if (matrix.isNullOrEmpty()) {
        Box(
            modifier = modifier
                .size(size)
                .background(colors.recessed, shape)
                .border(1.dp, colors.line, shape)
                .padding(DaftThemeTokens.spacing.s3),
            contentAlignment = Alignment.Center,
        ) {
            Text(unavailableText, style = MaterialTheme.typography.bodySmall, color = colors.muted)
        }
        return
    }
    Box(
        modifier = modifier
            .size(size)
            .background(Color.White, shape)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val n = matrix.size
            val total = n + quietZoneModules * 2
            val cell = minOf(this.size.width, this.size.height) / total.toFloat()
            drawRect(Color.White, size = this.size)
            for (r in 0 until n) {
                val row = matrix[r]
                for (c in row.indices) {
                    if (row[c]) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset((c + quietZoneModules) * cell, (r + quietZoneModules) * cell),
                            // a hair of overlap so no seams show between modules
                            size = Size(cell + 0.35f, cell + 0.35f),
                        )
                    }
                }
            }
        }
    }
}

/** Converts a byte matrix (non-zero = dark) into the [DaftQrMatrix] input. */
fun qrModules(bytes: Array<ByteArray>): List<BooleanArray> = bytes.map { row -> BooleanArray(row.size) { row[it].toInt() != 0 } }
