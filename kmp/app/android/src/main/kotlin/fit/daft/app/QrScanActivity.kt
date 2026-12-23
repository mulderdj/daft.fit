package fit.daft.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import fit.daft.hardware.qr.QrDecoder
import java.util.concurrent.Executors

/** What came out of the scanner: a code, the wish to read one from a picture, or nothing. */
sealed interface QrScan {
    data class Code(val text: String) : QrScan
    data object Picture : QrScan
    data object Cancelled : QrScan
}

/**
 * Reads a QR code with the back camera. The frames are looked at on this phone and thrown away; the
 * camera stops with the screen. Started only after the rider allowed the camera.
 */
class QrScanActivity : ComponentActivity() {
    private val frames = Executors.newSingleThreadExecutor()
    private var found = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val preview = PreviewView(this)
        val space = (16 * resources.displayMetrics.density).toInt()
        val help = TextView(this).apply {
            text = intent.getStringExtra(EXTRA_HELP)
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        val picture = Button(this).apply {
            text = intent.getStringExtra(EXTRA_PICTURE)
            isAllCaps = false
            setOnClickListener { finishWith(RESULT_PICTURE) }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            setPadding(space, space, space, space)
            addView(help, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(space + i.left, space, space + i.right, space + i.bottom)
            insets
        }
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
            },
        )
        val camera = LifecycleCameraController(this).apply {
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            setImageAnalysisAnalyzer(frames, ::look)
        }
        camera.initializationFuture.addListener({
            val back = runCatching { camera.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false)
            val front = runCatching { camera.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false)
            if (!back && !front) return@addListener finishWith(RESULT_PICTURE) // no camera: a picture still works
            runCatching {
                if (!back) camera.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
                camera.bindToLifecycle(this)
            }.onFailure { finishWith(RESULT_PICTURE) }
        }, mainExecutor)
        preview.controller = camera
    }

    private fun look(image: ImageProxy) {
        val text = image.use {
            val plane = it.planes[0]
            val row = plane.rowStride
            val bytes = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
            // rows can be longer than the picture, and the last one may be cut short
            val luminance = ByteArray(it.width * it.height)
            for (y in 0 until it.height) {
                val from = y * row
                if (from < bytes.size) bytes.copyInto(luminance, y * it.width, from, minOf(from + it.width, bytes.size))
            }
            QrDecoder.decodeLuminance(it.width, it.height, luminance)
        } ?: return
        runOnUiThread {
            if (found) return@runOnUiThread
            found = true
            finishWith(RESULT_OK, Intent().putExtra(EXTRA_CODE, text))
        }
    }

    private fun finishWith(result: Int, data: Intent? = null) {
        setResult(result, data)
        finish()
    }

    override fun onDestroy() {
        frames.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_HELP = "help"
        private const val EXTRA_PICTURE = "picture"
        private const val EXTRA_CODE = "code"
        private const val RESULT_PICTURE = RESULT_FIRST_USER

        fun intent(context: Context, help: String, pictureLabel: String): Intent =
            Intent(context, QrScanActivity::class.java).putExtra(EXTRA_HELP, help).putExtra(EXTRA_PICTURE, pictureLabel)

        fun resultOf(code: Int, data: Intent?): QrScan = when (code) {
            RESULT_OK -> data?.getStringExtra(EXTRA_CODE)?.let(QrScan::Code) ?: QrScan.Cancelled
            RESULT_PICTURE -> QrScan.Picture
            else -> QrScan.Cancelled
        }
    }
}
