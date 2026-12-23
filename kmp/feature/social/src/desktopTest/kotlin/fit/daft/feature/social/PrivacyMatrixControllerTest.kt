package fit.daft.feature.social

import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.ShareSettings
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Privacy editor follows `src/views/share-switches.js` exactly (groups, file-only, circle-only,
 * live-only, hints) and its controller enforces those rules on every change it saves.
 */
class PrivacyMatrixControllerTest {
    private val js: String by lazy {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "src/views/share-switches.js").isFile) dir = dir.parentFile
        File(requireNotNull(dir) { "src/views/share-switches.js not found above ${System.getProperty("user.dir")}" }, "src/views/share-switches.js").readText()
    }

    private fun jsSet(name: String): Set<String> {
        val body = Regex("""const $name = new Set\(\[([^\]]*)\]\)""").find(js)!!.groupValues[1]
        return Regex("""'([^']+)'""").findAll(body).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun rulesMatchShareSwitchesJs() {
        val groups = Regex("""\{ id: '(\w+)', label: '([\w.]+)', cats: \[(.*?)\] \}""", RegexOption.DOT_MATCHES_ALL).findAll(js).map { m ->
            val cats = Regex("""\['(\w+)', '([\w.]+)'\]""").findAll(m.groupValues[3]).map { it.groupValues[1] to it.groupValues[2] }.toList()
            ShareSwitchRules.Group(m.groupValues[1], m.groupValues[2], cats)
        }.toList()
        assertEquals(3, groups.size)
        assertEquals(groups, ShareSwitchRules.GROUPS)
        assertEquals(listOf("file" to "share.catFile") + groups.flatMap { it.cats }, ShareSwitchRules.ALL)
        assertEquals(jsSet("FILE_ONLY"), ShareSwitchRules.FILE_ONLY)
        assertEquals(jsSet("CIRCLE_ONLY"), ShareSwitchRules.CIRCLE_ONLY)
        assertEquals(jsSet("LIVE_ONLY"), ShareSwitchRules.LIVE_ONLY)
        val hintsBody = Regex("""const HINTS = \{([^}]*)\}""").find(js)!!.groupValues[1]
        val hints = Regex("""(\w+): '([\w.]+)'""").findAll(hintsBody).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(hints, ShareSwitchRules.HINTS)
        // Summary + 15 switches = the 16 rows of the Capacitor matrix; every category is a real share category.
        assertEquals(15, ShareSwitchRules.ALL.size)
        assertTrue(ShareSwitchRules.ALL.all { it.first in SharePrivacy.SHARE_CATEGORIES })
    }

    private fun controller(start: ShareSettings = SharePrivacy.defaultShareSettings()): Pair<PrivacyMatrixController, MutableList<ShareSettings>> {
        val saves = mutableListOf<ShareSettings>()
        val c = PrivacyMatrixController(load = { start }, save = { SharePrivacy.normalizeShareSettings(it).also(saves::add) })
        return c to saves
    }

    @Test
    fun circleOnlyCategoriesHaveNoPublicSwitch() {
        val (c, saves) = controller()
        for (cat in ShareSwitchRules.CIRCLE_ONLY) {
            assertFalse(ShareSwitchRules.isOffered(cat, "public"))
            assertFalse(c.setSwitch("public", cat, true), "public $cat must be refused")
            assertTrue(ShareSwitchRules.isOffered(cat, "circle"))
            assertTrue(ShareSwitchRules.isOffered(cat, "mutual"))
        }
        assertFalse(c.settings.value.categories.public.notes)
        assertFalse(c.settings.value.categories.public.plan)
        assertTrue(saves.isEmpty())
        assertTrue(c.setSwitch("circle", "notes", true))
        assertTrue(c.settings.value.categories.circle.notes)
    }

    @Test
    fun fileOnlyCategoriesNeedTheRideFile() {
        val (c, _) = controller()
        assertTrue(c.setSwitch("mutual", "file", false))
        for (cat in ShareSwitchRules.FILE_ONLY) {
            assertFalse(ShareSwitchRules.isEnabled(cat, c.settings.value.categories.mutual))
            assertFalse(c.setSwitch("mutual", cat, true), "mutual $cat without the file must be refused")
        }
        // Categories outside the file stay editable without it.
        assertTrue(c.setSwitch("mutual", "thresholds", true))
        assertTrue(c.setSwitch("mutual", "file", true))
        assertTrue(c.setSwitch("mutual", "gps", true))
        assertTrue(c.settings.value.categories.mutual.gps)
        // Other columns are untouched.
        assertEquals(SharePrivacy.defaultShareSettings().categories.circle, c.settings.value.categories.circle)
    }

    @Test
    fun liveOnlyWorkoutStepIsACircleSwitchMarkedLiveBeacon() {
        val (c, _) = controller()
        assertEquals(setOf("plan"), ShareSwitchRules.LIVE_ONLY)
        assertTrue(c.setSwitch("circle", "plan", true))
        assertTrue(c.settings.value.categories.circle.plan)
        assertFalse(c.setSwitch("public", "plan", true))
    }

    @Test
    fun summaryUnknownAndPrivateColumnsAreRefused() {
        val (c, saves) = controller()
        assertFalse(c.setSwitch("circle", "summary", false))
        assertFalse(c.setSwitch("circle", "wellness", true), "wellness has no row in the matrix")
        assertFalse(c.setSwitch("private", "power", true))
        assertTrue(saves.isEmpty())
    }

    @Test
    fun audienceTrimAndZonesAreSavedNormalized() {
        val (c, saves) = controller()
        c.setDefaultAudience("circle")
        assertEquals("circle", c.settings.value.defaultAudience)
        c.setDefaultAudience("everyone")
        assertEquals("circle", c.settings.value.defaultAudience)
        c.setTrim(5000)
        assertEquals(SharePrivacy.SHARE_TRIM_MAX_M, c.settings.value.trimM)
        c.setTrim(300)
        assertEquals(300, c.settings.value.trimM)
        assertTrue(c.addZone(PrivacyZone(48.85, 2.35, 50.0)))
        assertEquals(100.0, c.settings.value.zones.single().radiusM, "radius clamps to 100 m")
        assertFalse(c.addZone(PrivacyZone(120.0, 2.0, 500.0)), "an impossible latitude is dropped")
        c.removeZone(0)
        assertTrue(c.settings.value.zones.isEmpty())
        assertEquals(c.settings.value, saves.last())
    }

    @Test
    fun serverAddressesAreReadPerLineCommaOrSpace() {
        assertEquals(listOf("wss://a", "wss://b", "wss://c"), PrivacyMatrixController.addresses("wss://a\nwss://b, wss://c "))
        assertEquals("wss://b\nwss://a", PrivacyMatrixController.withSuggested("wss://b", listOf("wss://a", "wss://b")))
    }

    @Test
    fun thePhotoSwitchAndZonesSayWhatHappened() {
        val calls = mutableListOf<Boolean>()
        val c = PrivacyMatrixController(sharesPhoto = { false }, onSharesPhoto = calls::add)
        assertFalse(c.photo.value)
        c.setPhoto(true)
        assertEquals(listOf(true), calls)
        assertEquals("share.avatarOn", c.note.value?.key)
        c.addZone(PrivacyZone(120.0, 2.0, 500.0))
        assertEquals("share.zoneBad", c.note.value?.key)
    }
}
