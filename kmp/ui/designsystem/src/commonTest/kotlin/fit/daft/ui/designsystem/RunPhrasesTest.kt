package fit.daft.ui.designsystem

import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.domain.voicecoach.VoiceCoachPhrases
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RunPhrasesTest {
    @Test
    fun theCoachNeverSpeaksOfWattsOrBikesInARun() {
        val bike = Regex("watt|puissance|vermogen|pedal|pédal|fiets|vélo|bike|kmp\\.", RegexOption.IGNORE_CASE)
        val values = mapOf("avg" to "A", "target" to "T", "pct" to "104", "next" to "N", "desc" to "D")
        for (locale in DaftLocale.entries) {
            val provider = LocalizedPhraseProvider(locale)
            for (tone in 1..5) for (moment in CoachMoment.entries) repeat(8) { i ->
                val text = VoiceCoachPhrases.phrase(tone, moment, values, rng = { i / 8.0 }, provider = provider, run = true)
                assertTrue(text.isNotBlank(), "$locale $tone $moment")
                assertFalse(bike.containsMatchIn(text), "$locale $tone $moment: $text")
            }
        }
    }

    @Test
    fun pacesInFrenchAndDutch() {
        val fr = LocalizedPhraseProvider(DaftLocale.FR)
        assertEquals("à 4 minutes 30 au kilomètre", fr.atPace(fr.pace(4, 30), false))
        val nl = LocalizedPhraseProvider(DaftLocale.NL)
        assertEquals("op 4 minuten per mijl", nl.atPace(nl.pace(4, 0), true))
    }
}
