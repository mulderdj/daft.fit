package fit.daft.app

import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import fit.daft.protocol.Circles
import fit.daft.protocol.crypto.Nip01
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestDaftApplication::class)
class AndroidShellUnitTest {
    private val app: TestDaftApplication get() = ApplicationProvider.getApplicationContext()

    private fun circleLink(): String = Circles.circleInviteUrl(
        circle = "1234567890abcdef1234567890abcdef",
        owner = Nip01.generateIdentity().pubkey,
        name = "Summit Crew",
        code = "abcdef1234567890abcdef1234567890",
        mutual = true,
        relays = listOf("wss://relay.example"),
    )

    private fun <T> awaitValue(timeoutMs: Long = 10_000, probe: () -> T?): T = runBlocking {
        withTimeout(timeoutMs) {
            var v = probe()
            while (v == null) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(20)
                v = probe()
            }
            v
        }
    }

    @Test
    fun routerClassifiesIntents() {
        val link = IncomingIntentRouter.route(Intent(Intent.ACTION_VIEW, Uri.parse("daftfit://circle?x=1")))
        assertTrue(link is IncomingAction.DeepLink)
        val file = IncomingIntentRouter.route(Intent(Intent.ACTION_VIEW, Uri.parse("content://downloads/ride.fit")))
        assertTrue(file is IncomingAction.ImportFile)
        val shared = IncomingIntentRouter.route(
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://x/workout.zwo")),
        )
        assertTrue(shared is IncomingAction.ImportFile)
        assertNull(IncomingIntentRouter.route(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))))
        assertNull(IncomingIntentRouter.route(Intent(Intent.ACTION_MAIN)))
        assertTrue(IncomingIntentRouter.isSupportedFileName("Morning.FIT"))
        assertTrue(!IncomingIntentRouter.isSupportedFileName("notes.txt"))
    }

    @Test
    fun mainActivityRoutesDaftfitLinkToPreviewOnly() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(circleLink()))
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).create().start().resume()
        try {
            val preview = awaitValue { app.container.pendingDeepLinks.peek(DeepLinkKind.CIRCLE) }
            assertTrue(preview is DeepLinkPreview.Circle)
            val rider = awaitValue { app.container.rider.value }
            assertTrue(rider.social.state.value.pendingDeepLink is DeepLinkPreview.Circle)
            assertTrue("no circle joined without confirmation", rider.circles.list().isEmpty())

            // A second link arriving while the activity is open goes through onNewIntent.
            app.container.pendingDeepLinks.clear()
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(circleLink())))
            awaitValue { app.container.pendingDeepLinks.peek(DeepLinkKind.CIRCLE) }
            assertTrue(rider.circles.list().isEmpty())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun backgroundWorkerRunsRiderJobs() = runBlocking {
        val rider = app.container.boot()
        val worker = TestListenableWorkerBuilder<DaftBackgroundWorker>(app).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        val last = rider.backgroundSettings.getLastRun()
        assertTrue("last run recorded: $last", last != null && last.ran && last.jobs.any { it.name == "backup" })
    }
}
