package com.couchpad.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Point the phone at the QR code on the PC (CouchPad window or dashboard) and it connects.
 * Camera2 preview + ZXing decoding, no Google services needed. Returns the PC address.
 */
class ScanActivity : Activity() {

    companion object { const val EXTRA_ORIGIN = "origin" }

    private lateinit var texture: TextureView
    private lateinit var hint: TextView
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bg: Handler? = null
    private var previewSize = Size(1280, 720)

    private val qr = QRCodeReader()
    private val hints = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )
    @Volatile private var done = false
    private var frame = ByteArray(0)
    private var lastWrongCodeAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        texture = TextureView(this)
        root.addView(texture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(Viewfinder(this), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        hint = label("Point at the QR code in the CouchPad window on the PC", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = rounded(0x99000000.toInt(), dp(12).toFloat())
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        root.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(16) })
        root.addView(button("Cancel", "") { finish() }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(16) })
        setContentView(root)
        texture.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ -> configureTransform(r - l, b - t) }
    }

    override fun onResume() {
        super.onResume()
        hideBars()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
            return
        }
        startCamera()
    }

    override fun onPause() {
        stopCamera()
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "The camera is needed to scan the QR code. You can type the address instead.", Toast.LENGTH_LONG).show()
            finish()
        }
        // granted: onResume runs again and starts the camera
    }

    // ---------------------------------------------------------------- camera
    private fun startCamera() {
        if (bgThread == null) bgThread = HandlerThread("couchpad-scan").also { it.start(); bg = Handler(it.looper) }
        if (texture.isAvailable) openCamera()
        else texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = configureTransform(w, h)
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (camera != null) return
        val cm = getSystemService(CameraManager::class.java)
        try {
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull() ?: return fail("This phone has no camera.")
            val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return fail("Camera not available.")
            val sizes = map.getOutputSizes(ImageFormat.YUV_420_888)
            // ~720p is plenty for a QR code on a screen, and fast to decode
            previewSize = sizes.filter { it.width * it.height <= 1920 * 1080 }
                .minByOrNull { abs(it.width * it.height - 1280 * 720) } ?: sizes.first()
            runOnUiThread { configureTransform(texture.width, texture.height) }
            reader = ImageReader.newInstance(previewSize.width, previewSize.height, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ onFrame(it) }, bg)
            }
            cm.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cd: CameraDevice) { camera = cd; createSession(cd) }
                override fun onDisconnected(cd: CameraDevice) { cd.close(); camera = null }
                override fun onError(cd: CameraDevice, error: Int) { cd.close(); camera = null; runOnUiThread { fail("Could not open the camera ($error).") } }
            }, bg)
        } catch (e: Exception) {
            fail("Could not open the camera: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(cd: CameraDevice) {
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val preview = Surface(st)
        val rd = reader ?: return
        try {
            val req = cd.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(preview); addTarget(rd.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            cd.createCaptureSession(listOf(preview, rd.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    runCatching { s.setRepeatingRequest(req.build(), null, bg) }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { runOnUiThread { fail("Camera preview failed.") } }
            }, bg)
        } catch (e: Exception) {
            runOnUiThread { fail("Camera preview failed: ${e.message}") }
        }
    }

    private fun stopCamera() {
        runCatching { session?.close() }; session = null
        runCatching { camera?.close() }; camera = null
        runCatching { reader?.close() }; reader = null
        bgThread?.quitSafely(); bgThread = null; bg = null
    }

    private fun fail(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        finish()
    }

    /** Rotate/scale the preview so it fills the landscape screen without stretching (Camera2 sample logic). */
    @Suppress("DEPRECATION")
    private fun configureTransform(viewW: Int, viewH: Int) {
        if (viewW == 0 || viewH == 0) return
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_90 else windowManager.defaultDisplay.rotation
        val m = Matrix()
        val view = RectF(0f, 0f, viewW.toFloat(), viewH.toFloat())
        val buffer = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val cx = view.centerX(); val cy = view.centerY()
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
            buffer.offset(cx - buffer.centerX(), cy - buffer.centerY())
            m.setRectToRect(view, buffer, Matrix.ScaleToFit.FILL)
            val scale = max(viewH.toFloat() / previewSize.height, viewW.toFloat() / previewSize.width)
            m.postScale(scale, scale, cx, cy)
            m.postRotate(90f * (rotation - 2), cx, cy)
        } else if (rotation == Surface.ROTATION_180) {
            m.postRotate(180f, cx, cy)
        }
        texture.setTransform(m)
    }

    // ---------------------------------------------------------------- decoding
    private fun onFrame(r: ImageReader) {
        val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (done) return
            val plane = img.planes[0]                 // Y (brightness) is all a QR decoder needs
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val h = img.height
            if (frame.size < rowStride * h) frame = ByteArray(rowStride * h)
            val n = min(buf.remaining(), frame.size)
            buf.get(frame, 0, n)
            val src = PlanarYUVLuminanceSource(frame, rowStride, h, 0, 0, img.width, h, false)
            val text = try { qr.decode(BinaryBitmap(HybridBinarizer(src)), hints).text } catch (_: Exception) { null } finally { qr.reset() }
            if (text != null) onCode(text)
        } finally {
            img.close()
        }
    }

    private fun onCode(text: String) {
        val origin = Net.originFromLink(text)
        if (origin == null) {
            val now = SystemClock.uptimeMillis()
            if (now - lastWrongCodeAt > 2500) {
                lastWrongCodeAt = now
                runOnUiThread { hint.text = "That QR code isn't from a CouchPad PC. Scan the one in the CouchPad window." }
            }
            return
        }
        done = true
        runOnUiThread {
            CouchPadService.instance?.haptics?.press()
            setResult(RESULT_OK, Intent().putExtra(EXTRA_ORIGIN, origin))
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    /** Dims everything except a square in the middle, with bright corners: "put the code here". */
    private class Viewfinder(ctx: Context) : View(ctx) {
        private val dim = Paint().apply { color = 0x88000000.toInt() }
        private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 6 * ctx.resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }
        private val hole = Path()
        override fun onDraw(c: Canvas) {
            val s = min(width, height) * 0.62f
            val l = (width - s) / 2; val t = (height - s) / 2
            val r = RectF(l, t, l + s, t + s)
            val rad = s * 0.06f
            hole.reset()
            hole.fillType = Path.FillType.EVEN_ODD
            hole.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            hole.addRoundRect(r, rad, rad, Path.Direction.CW)
            c.drawPath(hole, dim)
            val k = s * 0.16f
            c.drawLine(r.left, r.top + k, r.left, r.top, corner); c.drawLine(r.left, r.top, r.left + k, r.top, corner)
            c.drawLine(r.right - k, r.top, r.right, r.top, corner); c.drawLine(r.right, r.top, r.right, r.top + k, corner)
            c.drawLine(r.left, r.bottom - k, r.left, r.bottom, corner); c.drawLine(r.left, r.bottom, r.left + k, r.bottom, corner)
            c.drawLine(r.right - k, r.bottom, r.right, r.bottom, corner); c.drawLine(r.right, r.bottom, r.right, r.bottom - k, corner)
        }
    }
}
