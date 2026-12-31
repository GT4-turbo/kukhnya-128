package ru.kukhnya128

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("DEPRECATION")
class QrScannerActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {

    companion object {
        const val EXTRA_QR_TEXT = "qr_text"
    }

    private var camera: Camera? = null
    private lateinit var surfaceView: SurfaceView
    private var torchBtn: TextView? = null
    private var torchOn = false
    private val decoding = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)
    private var lastDecodeMs = 0L
    private val executor = Executors.newSingleThreadExecutor()
    private val reader = MultiFormatReader().apply {
        setHints(
            hashMapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
            )
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@QrScannerActivity)
            setOnClickListener { triggerAutoFocus() }
        }
        root.addView(surfaceView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        root.addView(ScannerOverlayView(this), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val hint = TextView(this).apply {
            text = "Наведите камеру на QR-код"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            setBackgroundColor(0x88000000.toInt())
        }
        root.addView(hint, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = (48 * dp).toInt()
        })

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            setBackgroundColor(0x88000000.toInt())
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        val btnSize = (46 * dp).toInt()
        root.addView(closeBtn, FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP or Gravity.END).apply {
            topMargin = (40 * dp).toInt()
            rightMargin = (16 * dp).toInt()
        })

        if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) {
            torchBtn = TextView(this).apply {
                text = "Фонарик: выкл"
                setTextColor(Color.WHITE)
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
                setBackgroundColor(0x99000000.toInt())
                setOnClickListener { toggleTorch() }
            }
            root.addView(torchBtn, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = (48 * dp).toInt()
            })
        }

        setContentView(root)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        openCamera(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (camera == null) openCamera(holder)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        releaseCamera()
    }

    override fun onPause() {
        super.onPause()
        releaseCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseCamera()
        executor.shutdownNow()
    }

    private fun openCamera(holder: SurfaceHolder) {
        try {
            val cam = Camera.open()
            camera = cam
            cam.setDisplayOrientation(90)
            val params = cam.parameters
            val sizes = params.supportedPreviewSizes
            val best = sizes?.minByOrNull { s ->
                val diffW = kotlin.math.abs(s.width - 1280)
                val diffH = kotlin.math.abs(s.height - 720)
                diffW + diffH
            }
            if (best != null) {
                params.setPreviewSize(best.width, best.height)
            }
            val focusModes = params.supportedFocusModes
            when {
                focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) ->
                    params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO) ->
                    params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
            }
            cam.parameters = params
            cam.setPreviewDisplay(holder)
            cam.setPreviewCallback(this)
            cam.startPreview()
        } catch (t: Throwable) {
            Toast.makeText(this, "Не удалось открыть камеру: " + t.message, Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun releaseCamera() {
        val cam = camera ?: return
        camera = null
        try {
            cam.setPreviewCallback(null)
            cam.stopPreview()
        } catch (_: Throwable) {
        }
        try {
            cam.release()
        } catch (_: Throwable) {
        }
        torchOn = false
    }

    private fun triggerAutoFocus() {
        try {
            camera?.autoFocus(null)
        } catch (_: Throwable) {
        }
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        try {
            val p = cam.parameters
            val modes = p.supportedFlashModes ?: return
            if (!torchOn && modes.contains(Camera.Parameters.FLASH_MODE_TORCH)) {
                p.flashMode = Camera.Parameters.FLASH_MODE_TORCH
                cam.parameters = p
                torchOn = true
                torchBtn?.text = "Фонарик: вкл"
            } else if (torchOn && modes.contains(Camera.Parameters.FLASH_MODE_OFF)) {
                p.flashMode = Camera.Parameters.FLASH_MODE_OFF
                cam.parameters = p
                torchOn = false
                torchBtn?.text = "Фонарик: выкл"
            }
        } catch (_: Throwable) {
        }
    }

    override fun onPreviewFrame(data: ByteArray?, cam: Camera?) {
        if (data == null || cam == null || finished.get()) return
        val now = System.currentTimeMillis()
        if (now - lastDecodeMs < 160L) return
        if (!decoding.compareAndSet(false, true)) return
        lastDecodeMs = now

        val size = try {
            cam.parameters.previewSize
        } catch (_: Throwable) {
            decoding.set(false)
            return
        }
        val w = size.width
        val h = size.height
        val copy = data.copyOf()

        executor.execute {
            try {
                val text = decodeNv21(copy, w, h)
                if (!text.isNullOrBlank() && finished.compareAndSet(false, true)) {
                    runOnUiThread {
                        val res = Intent().putExtra(EXTRA_QR_TEXT, text)
                        setResult(RESULT_OK, res)
                        finish()
                    }
                }
            } finally {
                decoding.set(false)
            }
        }
    }

    private fun decodeNv21(yuv: ByteArray, w: Int, h: Int): String? {
        val src = PlanarYUVLuminanceSource(yuv, w, h, 0, 0, w, h, false)
        for (bin in listOf(HybridBinarizer(src), GlobalHistogramBinarizer(src))) {
            try {
                val r = reader.decodeWithState(BinaryBitmap(bin))
                if (!r.text.isNullOrBlank()) return r.text
            } catch (_: Exception) {
            } finally {
                reader.reset()
            }
        }
        return null
    }

    private class ScannerOverlayView(act: Activity) : View(act) {
        private val dimPaint = Paint().apply {
            color = 0x88000000.toInt()
            style = Paint.Style.FILL
        }
        private val framePaint = Paint().apply {
            color = 0xFF00E5A0.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f * resources.displayMetrics.density
            isAntiAlias = true
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val box = minOf(w, h) * 0.68f
            val left = (w - box) / 2f
            val top = (h - box) / 2f
            val right = left + box
            val bottom = top + box

            canvas.drawRect(0f, 0f, w, top, dimPaint)
            canvas.drawRect(0f, bottom, w, h, dimPaint)
            canvas.drawRect(0f, top, left, bottom, dimPaint)
            canvas.drawRect(right, top, w, bottom, dimPaint)

            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, 18f, 18f, framePaint)
        }
    }
}
