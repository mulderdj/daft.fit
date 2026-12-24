package fit.daft.ui.designsystem.i18n

import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.domain.voicecoach.PhraseProvider
import fit.daft.domain.voicecoach.VoiceCoachPhrases

/**
 * Implements `:core:domain`'s [PhraseProvider] using the full generated `en`, `fr`, `nl`
 * catalogs (`vc.*` keys), enabling `VoiceCoach` to switch spoken languages at runtime.
 */
class LocalizedPhraseProvider(
    private val localeProvider: () -> DaftLocale = { DaftLocale.EN },
) : PhraseProvider {

    constructor(locale: DaftLocale) : this({ locale })

    private val current: DaftLocale get() = localeProvider()

    override fun toneLabel(tone: Int): String =
        DaftStrings.t("vc.tone.${VoiceCoachPhrases.cleanTone(tone)}", locale = current)

    override fun chattinessLabel(chattiness: Int): String =
        DaftStrings.t("vc.chat.${chattiness.coerceIn(0, 3)}", locale = current)

    override fun variants(tone: Int, moment: CoachMoment): List<String> {
        val t = VoiceCoachPhrases.cleanTone(tone)
        val locale = current
        val out = ArrayList<String>(6)
        var i = 0
        while (true) {
            val key = "vc.p.$t.${moment.wireName}.$i"
            val value = DaftStrings.raw(key, locale)
            if (value == key) break
            out += value
            i += 1
        }
        return out
    }

    override fun seconds(n: Int): String =
        DaftStrings.t("vc.seconds", mapOf("n" to n), locale = current)

    override fun minute(): String =
        DaftStrings.t("vc.minute", locale = current)

    override fun minutes(n: Int): String =
        DaftStrings.t("vc.minutes", mapOf("n" to n), locale = current)

    override fun ramp(a: Int, b: Int): String =
        DaftStrings.t("vc.ramp", mapOf("a" to a, "b" to b), locale = current)

    override fun atWatts(w: Int): String =
        DaftStrings.t("vc.atWatts", mapOf("w" to w), locale = current)

    override fun atPercent(p: String): String =
        DaftStrings.t("vc.atPercent", mapOf("p" to p), locale = current)
}
