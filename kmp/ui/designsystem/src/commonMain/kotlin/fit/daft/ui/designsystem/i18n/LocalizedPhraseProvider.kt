package fit.daft.ui.designsystem.i18n

import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.domain.voicecoach.PhraseProvider
import fit.daft.domain.voicecoach.SpokenDistance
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

    override fun runVariants(tone: Int, moment: CoachMoment): List<String> =
        (0..1).mapNotNull { i ->
            val key = "kmp.vc.${VoiceCoachPhrases.cleanTone(tone)}.${moment.wireName}.$i"
            DaftStrings.raw(key, current).takeIf { it != key }
        }

    override fun pace(min: Int, sec: Int): String =
        DaftStrings.t(if (sec == 0) "kmp.vc.paceFlat" else "kmp.vc.pace", mapOf("m" to min, "s" to sec), locale = current)

    override fun atPace(p: String, imperial: Boolean): String =
        DaftStrings.t(if (imperial) "kmp.vc.atPaceMi" else "kmp.vc.atPaceKm", mapOf("p" to p), locale = current)

    override fun paceRamp(a: String, b: String, imperial: Boolean): String =
        DaftStrings.t(if (imperial) "kmp.vc.paceRampMi" else "kmp.vc.paceRampKm", mapOf("a" to a, "b" to b), locale = current)

    override fun distance(amount: String, unit: SpokenDistance): String {
        val key = when (unit) {
            SpokenDistance.METRES -> "kmp.vc.metres"
            SpokenDistance.KILOMETRES -> if (amount == "1") "kmp.vc.km1" else "kmp.vc.km"
            SpokenDistance.MILES -> if (amount == "1") "kmp.vc.mile" else "kmp.vc.miles"
        }
        return DaftStrings.t(key, mapOf("n" to if (current == DaftLocale.EN) amount else amount.replace('.', ',')), locale = current)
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
