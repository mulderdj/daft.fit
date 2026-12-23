package fit.daft.ui.designsystem

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertTrue

/** Text reads on every surface it is drawn on, in every palette, in dark, light and outdoor. */
class PaletteContrastTest {
    @Test
    fun textReadsInEveryPalette() {
        val bad = mutableListOf<String>()
        for (palette in DaftPalette.entries) for ((mode, dark, outdoor) in MODES) {
            val c = palette.tokens(dark, outdoor)
            fun check(name: String, text: Color, on: Color) {
                val ratio = contrastBetween(text, on)
                if (ratio < 4.5f) bad += "${palette.id}/$mode $name $ratio"
            }
            val surfaces = listOf("page" to c.bg, "card" to c.surface, "control" to c.surface2)
            for ((where, on) in surfaces) {
                check("ink on $where", c.ink, on)
                check("muted on $where", c.muted, on)
                check("accent on $where", c.accent, on)
                check("danger on $where", c.danger, on)
                check("warn on $where", c.warn, on)
                check("good on $where", c.good, on)
            }
            check("on accent fill", c.onAccentFill, c.accentFill)
            check("on danger fill", c.onDanger, c.dangerFill)
            for ((name, base) in listOf("accent" to c.accent, "hr" to c.hr, "cadence" to c.cadence, "warn" to c.warn, "good" to c.good, "danger" to c.danger)) {
                val tone = c.tone(base)
                check("$name tone", tone.content, tone.container)
            }
        }
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
    }

    private companion object {
        val MODES = listOf(Triple("dark", true, false), Triple("light", false, false), Triple("outdoor", false, true))
    }
}
