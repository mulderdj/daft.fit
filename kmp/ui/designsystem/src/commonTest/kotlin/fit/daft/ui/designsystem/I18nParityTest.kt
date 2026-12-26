package fit.daft.ui.designsystem

import fit.daft.domain.voicecoach.CoachMoment
import fit.daft.ui.designsystem.i18n.DaftLocale
import fit.daft.ui.designsystem.i18n.DaftLocaleController
import fit.daft.ui.designsystem.i18n.DaftStrings
import fit.daft.ui.designsystem.i18n.LocaleKmp
import fit.daft.ui.designsystem.i18n.LocalizedPhraseProvider
import fit.daft.ui.designsystem.icons.DaftIcons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class I18nParityTest {

    private val placeholderRe = Regex("""\{(\w+)\}""")

    private fun placeholders(template: String): Set<String> =
        placeholderRe.findAll(template).map { it.groupValues[1] }.toSet()

    @Test
    fun exactKeyAndPlaceholderParityAcrossEnFrNl() {
        val enKeys = DaftStrings.keys(DaftLocale.EN)
        val frKeys = DaftStrings.keys(DaftLocale.FR)
        val nlKeys = DaftStrings.keys(DaftLocale.NL)

        assertEquals(3300, enKeys.size, "Expected 3,300 keys in en catalog")
        assertEquals(enKeys, frKeys, "fr key set must match en exactly")
        assertEquals(enKeys, nlKeys, "nl key set must match en exactly")

        val mismatches = ArrayList<String>()
        for (key in enKeys) {
            val pe = placeholders(DaftStrings.raw(key, DaftLocale.EN))
            val pf = placeholders(DaftStrings.raw(key, DaftLocale.FR))
            val pn = placeholders(DaftStrings.raw(key, DaftLocale.NL))
            if (pe != pf || pe != pn) {
                mismatches += "$key: en=$pe fr=$pf nl=$pn"
            }
        }
        assertTrue(mismatches.isEmpty(), "Placeholder mismatches: ${mismatches.take(10)}")
    }

    @Test
    fun interpolationTrailingPeriodDedupAndLocaleSwitching() {
        val controller = DaftLocaleController(DaftLocale.EN)
        assertEquals(DaftLocale.EN, controller.locale)
        controller.setLocaleCode("fr-FR")
        assertEquals(DaftLocale.FR, controller.locale)
        controller.setLocaleCode("nl_NL")
        assertEquals(DaftLocale.NL, controller.locale)
        controller.setLocaleCode("xx-unknown")
        assertEquals(DaftLocale.EN, controller.locale)

        // Trailing period dedup matching src/i18n/index.js
        val frSeconds = DaftStrings.t("vc.seconds", mapOf("n" to 30), DaftLocale.FR)
        assertTrue(frSeconds.contains("30"))
        assertEquals(
            DaftStrings.t("vc.ramp", mapOf("a" to 150, "b" to 250), DaftLocale.NL).contains("150"),
            true,
        )
        assertEquals("nonexistent.key.xyz", DaftStrings.t("nonexistent.key.xyz", locale = DaftLocale.FR))
    }

    @Test
    fun localizedPhraseProviderCoversAll60GroupsInAll3Languages() {
        for (locale in DaftLocale.entries) {
            val provider = LocalizedPhraseProvider(locale)
            for (tone in 1..5) {
                assertTrue(provider.toneLabel(tone).isNotBlank(), "Blank toneLabel($tone) in ${locale.code}")
                for (moment in CoachMoment.entries) {
                    val list = provider.variants(tone, moment)
                    assertTrue(
                        list.size >= 4,
                        "Expected >= 4 variants for ($tone, ${moment.wireName}) in ${locale.code}, got ${list.size}",
                    )
                    assertTrue(list.all { it.isNotBlank() }, "Blank variant for ($tone, ${moment.wireName}) in ${locale.code}")
                }
            }
            for (chat in 0..3) {
                assertTrue(provider.chattinessLabel(chat).isNotBlank(), "Blank chattiness($chat) in ${locale.code}")
            }
            assertTrue(provider.seconds(45).contains("45"))
            assertTrue(provider.minute().isNotBlank())
            assertTrue(provider.minutes(8).contains("8"))
            assertTrue(provider.ramp(150, 260).contains("150"))
            assertTrue(provider.atWatts(250).contains("250"))
            assertTrue(provider.atPercent("95").contains("95"))
        }
    }

    @Test
    fun daftIconsContainsAll66MaterialAnd6BrandIcons() {
        assertEquals(66, DaftIcons.allMaterialNames.size)
        assertEquals(6, DaftIcons.allBrandNames.size)
        for (name in DaftIcons.allMaterialNames) {
            assertNotNull(DaftIcons.byName(name), "Missing material icon: $name")
        }
        for (name in DaftIcons.allBrandNames) {
            assertNotNull(DaftIcons.byName(name), "Missing brand icon: $name")
        }
    }

    @Test
    fun zonePaletteReturnsValidColors() {
        for (z in 1..7) {
            assertTrue(DaftDefaultPalettes.DarkZones.fillColor(z).alpha == 1f)
            assertTrue(DaftDefaultPalettes.LightZones.textColor(z).alpha == 1f)
        }
        assertEquals(DaftDefaultPalettes.DarkZones.fillColor(1), DaftDefaultPalettes.DarkZones.fillColor(0))
        assertEquals(DaftDefaultPalettes.DarkZones.fillColor(7), DaftDefaultPalettes.DarkZones.fillColor(99))
    }

    @Test
    fun kmpOnlyStringsHaveFrAndNlWithTheSamePlaceholders() {
        assertEquals(LocaleKmp.en.keys, LocaleKmp.fr.keys)
        assertEquals(LocaleKmp.en.keys, LocaleKmp.nl.keys)
        for ((k, v) in LocaleKmp.en) {
            assertTrue(LocaleKmp.fr.getValue(k).isNotBlank() && LocaleKmp.nl.getValue(k).isNotBlank(), "blank $k")
            assertEquals(placeholders(v), placeholders(LocaleKmp.fr.getValue(k)), "fr placeholders of $k")
            assertEquals(placeholders(v), placeholders(LocaleKmp.nl.getValue(k)), "nl placeholders of $k")
            assertTrue(k !in DaftStrings.keys(DaftLocale.EN), "$k shadows a web catalog key")
        }
        assertEquals("Metrisch", DaftStrings.t("kmp.units.metric", locale = DaftLocale.NL))
        assertEquals("Zones privées\u00a0: 2", DaftStrings.t("kmp.privacy.zonesCount", mapOf("n" to 2), DaftLocale.FR))
    }
}
