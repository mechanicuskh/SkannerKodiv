// © 2026 Анубіс (Yurii Ivanov). Усі права захищені.
// Копіювання, модифікація, розповсюдження, публікація та комерційне використання
// без попереднього письмового дозволу автора заборонені.
package ua.scan.codes
import android.database.Cursor
import android.os.Environment
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.app.DownloadManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.io.File
import androidx.core.content.FileProvider

private class ScanLineView(context: Context) : View(context) {
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(65, 255, 0, 0)
        strokeWidth = dp(7).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 35, 35)
        strokeWidth = dp(2).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (height <= 0 || width <= 0 || visibility != VISIBLE) return
        val travel = (height - dp(24)).coerceAtLeast(1).toFloat()
        val phase = (System.currentTimeMillis() % 2400L) / 2400f
        val triangle = if (phase < 0.5f) phase * 2f else (1f - phase) * 2f
        val y = dp(12) + travel * triangle
        canvas.drawLine(dp(12).toFloat(), y, (width - dp(12)).toFloat(), y, glowPaint)
        canvas.drawLine(dp(12).toFloat(), y, (width - dp(12)).toFloat(), y, linePaint)
        postInvalidateDelayed(16)
    }
}

private class ScanFeedbackView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun dp(value: Int) =
        (value * resources.displayMetrics.density + 0.5f).toInt().toFloat()

    private var feedbackType = 0

    fun showSuccess() = showFeedback(1)
    fun showDuplicate() = showFeedback(2)

    private fun showFeedback(type: Int) {
        feedbackType = type
        visibility = View.VISIBLE
        invalidate()
        removeCallbacks(hideFeedback)
        postDelayed(hideFeedback, 700L)
    }

    private val hideFeedback = Runnable {
        visibility = View.GONE
        feedbackType = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (feedbackType == 0 || width <= 0 || height <= 0) return

        val inset = dp(5)
        if (feedbackType == 2) {
            paint.color = Color.argb(220, 255, 35, 45)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(5)
            canvas.drawRoundRect(
                inset, inset, width - inset, height - inset,
                dp(20), dp(20), paint
            )
        } else {
            paint.color = Color.argb(235, 55, 230, 115)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(9)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            val path = android.graphics.Path().apply {
                moveTo(width * 0.27f, height * 0.52f)
                lineTo(width * 0.44f, height * 0.68f)
                lineTo(width * 0.75f, height * 0.34f)
            }
            canvas.drawPath(path, paint)
        }
    }
}

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("scanner_store", MODE_PRIVATE) }

    private val downloadManager by lazy {
        getSystemService(DOWNLOAD_SERVICE) as DownloadManager
    }
    private var updateReceiverRegistered = false
    private val updateDownloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id == prefs.getLong("update_download_id", -1L)) {
                runOnUiThread { handleUpdateDownloadComplete(id) }
            }
        }
    }
    private val codes = mutableListOf<String>()
    private val photos = mutableListOf<String>()
    private var photoMode = false
    private var imageCapture: ImageCapture? = null
    private lateinit var modeButton: FrameLayout
    private lateinit var modeIndicator: View
    private lateinit var scanModeOption: TextView
    private lateinit var photoModeOption: TextView
    private lateinit var captureButton: Button
    private lateinit var photoRows: LinearLayout
    private lateinit var moveCheckbox: CheckBox
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var previewView: PreviewView
    private lateinit var scanLineView: ScanLineView
    private lateinit var scanFeedbackView: ScanFeedbackView
    private lateinit var cameraHint: TextView
    private lateinit var status: TextView
    private lateinit var codeRows: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var torchButton: Button
    private lateinit var sendButton: Button
    private lateinit var meansValue: TextView
    private lateinit var warehouseValue: TextView
    private lateinit var countBadge: TextView
    private lateinit var soundButton: TextView
    private var selectedMeans = "Додайте засіб"
    private var selectedWarehouse = "Додайте склад"
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var pendingScanStart = false
    private var cameraStartPending = false
    private var cameraRequestId = 0
    private var scanning = false
    private var torchOn = false
    private var restoreTorchOnResume = false
    private var restartCameraOnResume = false
    private var newCodesThisSession = 0
    private lateinit var returnableCheckbox: CheckBox
    private var soundEnabled = true
    // Кількість послідовних кадрів, у яких стабільно видно той самий код.
    private data class StabilityState(var lastFrame: Int, var count: Int, var confirmed: Boolean = false)
    private val stability = mutableMapOf<String, StabilityState>()
    private var analysisFrame = 0
    private var diagnosticStartMs = 0L
    private val diagnosticFirstFormats = mutableSetOf<Int>()
    private val diagnosticTag = "ScanDiagnostics"
    private val diagnosticLock = Any()

    private fun writeDiagnosticEvent(event: String) {
        try {
            synchronized(diagnosticLock) {
                val dir = File(filesDir, "diagnostics")
                if (!dir.exists() && !dir.mkdirs()) return

                val logFile = File(dir, "diagnostics.log")
                val backupFile = File(dir, "diagnostics.log.1")
                val maxBytes = 1024L * 1024L

                if (logFile.exists() && logFile.length() >= maxBytes) {
                    if (backupFile.exists()) backupFile.delete()
                    logFile.renameTo(backupFile)
                }

                val timestamp = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss.SSS",
                    java.util.Locale.getDefault()
                ).format(java.util.Date())

                logFile.appendText("$timestamp $event\n", Charsets.UTF_8)
            }
        } catch (e: Exception) {
            Log.w(diagnosticTag, "Could not write local diagnostic log", e)
        }
    }

    private val lastProcessedAt = mutableMapOf<String, Long>()
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90) }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            showStatus("Дозвіл на камеру надано", false)
            if (photoMode) {
                startCamera()
            } else if (pendingScanStart) {
                pendingScanStart = false
                startCamera()
            }
        } else {
            pendingScanStart = false
            showStatus("Потрібен дозвіл на камеру. Його можна надати в налаштуваннях Android", true)
        }
        window.decorView.postDelayed({
            startAutomaticUpdateCheckOnce()
        }, 1000L)
    }

    private val photoPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scanPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(18, 20, 24)
        window.navigationBarColor = Color.rgb(18, 20, 24)
        window.decorView.systemUiVisibility = 0
        codes.addAll(prefs.getStringSet("codes", emptySet())?.toList()?.sorted() ?: emptyList())
        photos.addAll(prefs.getStringSet("photos", emptySet())?.toList()?.sorted() ?: emptyList())
        photoMode = prefs.getBoolean("photo_mode", false)
        buildUi()
        refreshList()
        // Android вимагає явної згоди користувача: показуємо системний запит
        // одразу під час першого запуску, а не чекаємо натискання кнопки камери.
        var cameraPermissionRequested = false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("camera_permission_prompted", false)) {
            prefs.edit().putBoolean("camera_permission_prompted", true).apply()
            cameraPermissionRequested = true
            permission.launch(Manifest.permission.CAMERA)
        }
        if (!cameraPermissionRequested) {
            window.decorView.postDelayed({
                startAutomaticUpdateCheckOnce()
            }, 1500L)
        }
    }

    private var automaticUpdateCheckStarted = false

    private fun startAutomaticUpdateCheckOnce() {
        if (automaticUpdateCheckStarted || isFinishing || isDestroyed) return
        automaticUpdateCheckStarted = true
        checkForUpdates(showUpToDate = false, automatic = true)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun buildUi() {
        val bg = Color.rgb(18, 20, 24)
        val panel = Color.rgb(27, 30, 36)
        val panelStroke = Color.rgb(57, 62, 70)
        val muted = Color.rgb(170, 178, 190)
        val white = Color.rgb(235, 238, 243)
        val green = Color.rgb(75, 157, 255)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(TextView(this).apply {
            text = "Сканер QR та штрихкодів"
            textSize = 21f
            setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD
        })
        brand.addView(TextView(this).apply {
            text = "Про застосунок · © 2026"
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(2), 0, 0)
            isClickable = true
            setOnClickListener { showAbout() }
        })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        soundButton = TextView(this).apply {
            text = "Звук: ВКЛ"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(white)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.rgb(39, 43, 50), 24, panelStroke, 1)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                soundEnabled = !soundEnabled
                text = if (soundEnabled) "Звук: ВКЛ" else "Звук: ВИКЛ"
            }
        }
        header.addView(soundButton, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(8) })
        countBadge = TextView(this).apply {
            text = "0 фото · 0 кодів"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(75, 157, 255))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.rgb(28, 53, 78), 24, Color.rgb(44, 91, 133), 1)
        }
        header.addView(countBadge, LinearLayout.LayoutParams(-2, dp(40)))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(View(this).apply { setBackgroundColor(panelStroke) }, LinearLayout.LayoutParams(-1, dp(1)))

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(10))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        val selectorCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 24, panelStroke, 1)
        }
        meansValue = TextView(this)
        warehouseValue = TextView(this)
        selectorCard.addView(selectorLabel("ЗАСІБ"), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        selectorCard.addView(listControlRow("means", meansValue), LinearLayout.LayoutParams(-1, dp(54)))
        selectorCard.addView(View(this).apply { setBackgroundColor(panelStroke) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(12) })
        selectorCard.addView(selectorLabel("ЛОКАЦІЯ ЗБЕРІГАННЯ (СКЛАД)"), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        selectorCard.addView(listControlRow("warehouses", warehouseValue), LinearLayout.LayoutParams(-1, dp(54)))
        returnableCheckbox = CheckBox(this).apply {
            text = "Здача тари"
            setTextColor(white)
            buttonTintList = android.content.res.ColorStateList.valueOf(green)
            isChecked = prefs.getBoolean("returnable_mode", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("returnable_mode", checked).apply() }
        }
        selectorCard.addView(returnableCheckbox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        moveCheckbox = CheckBox(this).apply {
            text = "Переміщення тари"
            setTextColor(white)
            buttonTintList = android.content.res.ColorStateList.valueOf(green)
            isChecked = prefs.getBoolean("move_mode", false)
            setOnCheckedChangeListener { _, checked ->
                if (checked && returnableCheckbox.isChecked) returnableCheckbox.isChecked = false
                prefs.edit().putBoolean("move_mode", checked).apply()
            }
        }
        selectorCard.addView(moveCheckbox, LinearLayout.LayoutParams(-1, -2))
        returnableCheckbox.setOnCheckedChangeListener { _, checked ->
            if (checked && moveCheckbox.isChecked) moveCheckbox.isChecked = false
            prefs.edit().putBoolean("returnable_mode", checked).apply()
        }
        content.addView(selectorCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        refreshSelections()

        val cameraCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(panel, 24, panelStroke, 1)
        }
        val previewFrame = FrameLayout(this).apply {
            background = rounded(Color.BLACK, 18)
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        previewFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        scanLineView = ScanLineView(this).apply {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        previewFrame.addView(scanLineView, FrameLayout.LayoutParams(-1, -1))
        scanFeedbackView = ScanFeedbackView(this).apply {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        previewFrame.addView(scanFeedbackView, FrameLayout.LayoutParams(-1, -1))
        cameraHint = TextView(this).apply {
            text = "Натисни «Почати сканування»"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(170, 178, 190))
        }
        previewFrame.addView(cameraHint, FrameLayout.LayoutParams(-1, -1))
        torchButton = Button(this).apply {
            text = "Ліхтарик"
            styleButton(this, Color.rgb(39, 43, 50), Color.rgb(235, 238, 243), 14, 12f, panelStroke)
            visibility = View.GONE
            setOnClickListener { toggleTorch() }
        }
        previewFrame.addView(torchButton, FrameLayout.LayoutParams(dp(112), dp(42), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10); marginEnd = dp(10)
        })
        cameraCard.addView(previewFrame, LinearLayout.LayoutParams(-1, dp(220)).apply { bottomMargin = dp(10) })
        scanButton = Button(this).apply {
            text = "Почати сканування"
            styleButton(this, green, Color.WHITE, 16, 15f)
            setOnClickListener { toggleScan() }
        }
        cameraCard.addView(scanButton, LinearLayout.LayoutParams(-1, dp(54)))
        modeButton = FrameLayout(this).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            clipToPadding = false
            background = rounded(Color.rgb(27, 30, 36), 18, panelStroke, 1)
        }
        modeIndicator = View(this).apply {
            background = rounded(Color.rgb(75, 157, 255), 14, Color.TRANSPARENT, 0)
            elevation = dp(1).toFloat()
        }
        modeButton.addView(modeIndicator, FrameLayout.LayoutParams(1, -1, Gravity.START))
        scanModeOption = TextView(this).apply {
            text = "Сканування"
            gravity = Gravity.CENTER
            textSize = 14f
            maxLines = 1
            setPadding(dp(5), 0, dp(5), 0)
            elevation = dp(2).toFloat()
            setOnClickListener { changeMode(false) }
        }
        photoModeOption = TextView(this).apply {
            text = "Фотографування"
            gravity = Gravity.CENTER
            textSize = 14f
            maxLines = 1
            setPadding(dp(5), 0, dp(5), 0)
            elevation = dp(2).toFloat()
            setOnClickListener { changeMode(true) }
        }
        modeButton.addView(scanModeOption, FrameLayout.LayoutParams(0, -1, Gravity.START))
        modeButton.addView(photoModeOption, FrameLayout.LayoutParams(0, -1, Gravity.END))
        modeButton.post {
            val innerWidth = modeButton.width - modeButton.paddingLeft - modeButton.paddingRight
            val half = innerWidth / 2
            (modeIndicator.layoutParams as FrameLayout.LayoutParams).apply { width = half; height = -1 }
                .also { modeIndicator.layoutParams = it }
            (scanModeOption.layoutParams as FrameLayout.LayoutParams).apply { width = half; height = -1; gravity = Gravity.START }
                .also { scanModeOption.layoutParams = it }
            (photoModeOption.layoutParams as FrameLayout.LayoutParams).apply { width = innerWidth - half; height = -1; gravity = Gravity.END }
                .also { photoModeOption.layoutParams = it }
            renderModeToggle()
        }
        renderModeToggle()
        cameraCard.addView(modeButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
        captureButton = Button(this).apply {
            text = "Зробити фото"
            styleButton(this, green, Color.WHITE, 16, 15f)
            visibility = if (photoMode) View.VISIBLE else View.GONE
            setOnClickListener { capturePhoto() }
        }
        cameraCard.addView(captureButton, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(8) })
        val photoButton = Button(this).apply {
            text = "Сканувати з фото"
            styleButton(this, Color.rgb(57, 62, 70), Color.WHITE, 16, 15f, panelStroke)
            setOnClickListener {
                if (photoMode) toast("Перемкніть режим на сканування кодів") else {
                    scanLineView.visibility = View.GONE
                    photoPicker.launch("image/*")
                }
            }
        }
        cameraCard.addView(photoButton, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        content.addView(cameraCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        status = TextView(this).apply {
            text = "Готово до сканування"
            textSize = 13f
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextColor(Color.rgb(170, 178, 190))
            background = rounded(panel, 16, panelStroke, 1)
        }
        status.visibility = View.GONE
        content.addView(status, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(12) })

        val codesHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        codesHeader.addView(TextView(this).apply {
            text = "Накопичені коди"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        codesHeader.addView(TextView(this).apply {
            text = "Очистити"
            textSize = 14f
            setTextColor(Color.rgb(75, 157, 255))
            setPadding(dp(10), dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { confirmClear() }
        })
        content.addView(codesHeader, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        codeRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(codeRows, LinearLayout.LayoutParams(-1, -2))
        val photosHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(4))
        }
        photosHeader.addView(TextView(this).apply {
            text = "Накопичені фотографії"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(muted)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        photosHeader.addView(TextView(this).apply {
            text = "Очистити"
            textSize = 14f
            setTextColor(Color.rgb(75, 157, 255))
            setPadding(dp(10), dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            setOnClickListener { confirmClearPhotos() }
        })
        content.addView(photosHeader, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        photoRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(photoRows, LinearLayout.LayoutParams(-1, -2))
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // Fixed bottom action bar, like the supplied reference screenshot.
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rounded(Color.rgb(18, 20, 24), 0)
        }
        sendButton = Button(this).apply {
            text = "Надіслати"
            styleButton(this, Color.rgb(75, 157, 255), Color.WHITE, 18, 15f)
            setCompoundDrawablesWithIntrinsicBounds(ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_whatsapp), null, null, null)
            compoundDrawablePadding = dp(8)
            gravity = Gravity.CENTER
            setOnClickListener { shareCodes() }
        }
        bottomBar.addView(sendButton, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, 0)
            bottomBar.setPadding(dp(16), dp(10), dp(16), dp(10) + bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeDp: Int = 0) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
        if (strokeColor != null && strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
    }

    private fun styleButton(button: Button, color: Int, textColor: Int, radius: Int, size: Float, stroke: Int? = null) {
        button.textSize = size
        button.setTextColor(textColor)
        button.typeface = Typeface.DEFAULT_BOLD
        button.isAllCaps = false
        button.gravity = Gravity.CENTER
        button.includeFontPadding = true
        button.minHeight = dp(48)
        button.minimumHeight = dp(48)
        button.setPadding(dp(8), dp(4), dp(8), dp(4))
        button.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(38, 255, 255, 255)),
            rounded(color, radius, stroke, if (stroke != null) 1 else 0),
            rounded(Color.rgb(27, 30, 36), radius)
        )
        button.stateListAnimator = null
        button.elevation = dp(1).toFloat()
    }

    private fun selectorLabel(textValue: String) = TextView(this).apply {
        text = textValue
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(170, 178, 190))
        letterSpacing = 0.02f
    }

    private fun listControlRow(key: String, valueView: TextView): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // The dropdown arrow sits inside the value field, as in the reference UI.
        val field = FrameLayout(this).apply {
            background = rounded(Color.rgb(39, 43, 50), 16, Color.rgb(57, 62, 70), 1)
            isClickable = true
            isFocusable = true
            setOnClickListener { chooseItem(key) }
        }
        valueView.apply {
            text = if (key == "means") selectedMeans else selectedWarehouse
            textSize = 16f
            setTextColor(Color.rgb(235, 238, 243))
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            isSingleLine = true
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(14), 0, dp(4), 0)
            setOnClickListener { chooseItem(key) }
        }
        field.addView(valueView, FrameLayout.LayoutParams(-1, -1).apply { marginEnd = dp(38) })
        field.addView(TextView(this).apply {
            text = "⌄"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(75, 157, 255))
            isClickable = true
            isFocusable = true
            contentDescription = "Вибрати ${itemKeyTitle(key)}"
            setOnClickListener { chooseItem(key) }
        }, FrameLayout.LayoutParams(dp(40), -1, Gravity.END or Gravity.CENTER_VERTICAL))
        row.addView(field, LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(8) })

        fun control(symbol: String, desc: String, action: () -> Unit) = TextView(this).apply {
            text = symbol
            contentDescription = desc
            textSize = if (symbol == "+" || symbol == "−") 25f else 21f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                rounded(if (symbol == "+") Color.rgb(75, 157, 255) else Color.rgb(39, 43, 50), 15, Color.rgb(57, 62, 70), 1),
                rounded(Color.rgb(57, 62, 70), 15)
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        row.addView(control("+", "Додати позицію") { addItem(key) }, LinearLayout.LayoutParams(dp(44), dp(54)).apply { marginEnd = dp(8) })
        row.addView(control("−", "Видалити позицію") { removeItem(key) }, LinearLayout.LayoutParams(dp(44), dp(54)))
        return row
    }

    private fun itemKeyTitle(key: String) = if (key == "means") "Засіб" else "Склад"
    private fun emptyLabel(key: String) = if (key == "means") "Додайте засіб" else "Додайте склад"
    private fun getItems(key: String) = prefs.getStringSet(key, emptySet())?.toMutableList()?.sorted()?.toMutableList() ?: mutableListOf()

    private fun refreshSelections() {
        val means = getItems("means")
        val warehouses = getItems("warehouses")
        selectedMeans = prefs.getString("selected_means", null)?.takeIf { it in means }
            ?: selectedMeans.takeIf { it in means } ?: means.firstOrNull() ?: emptyLabel("means")
        selectedWarehouse = prefs.getString("selected_warehouse", null)?.takeIf { it in warehouses }
            ?: selectedWarehouse.takeIf { it in warehouses } ?: warehouses.firstOrNull() ?: emptyLabel("warehouses")
        prefs.edit().putString("selected_means", selectedMeans).putString("selected_warehouse", selectedWarehouse).apply()
        meansValue.text = selectedMeans
        warehouseValue.text = selectedWarehouse
        meansValue.contentDescription = "Вибраний засіб: $selectedMeans"
        warehouseValue.contentDescription = "Вибраний склад: $selectedWarehouse"
    }

    private fun chooseItem(key: String) {
        val items = getItems(key)
        if (items.isEmpty()) { toast("Список порожній. Натисніть +, щоб додати позицію"); return }
        AlertDialog.Builder(this).setTitle("Виберіть: ${itemKeyTitle(key)}")
            .setItems(items.toTypedArray()) { _, index ->
                if (key == "means") {
                    selectedMeans = items[index]; prefs.edit().putString("selected_means", selectedMeans).apply()
                } else {
                    selectedWarehouse = items[index]; prefs.edit().putString("selected_warehouse", selectedWarehouse).apply()
                }
                refreshSelections()
            }.setNegativeButton("Скасувати", null).show()
    }

    private fun addItem(key: String) {
        val input = EditText(this).apply { hint = "Введіть назву позиції" }
        AlertDialog.Builder(this).setTitle("Додати: ${itemKeyTitle(key)}").setView(input)
            .setPositiveButton("Додати") { _, _ ->
                val value = input.text.toString().trim()
                val items = getItems(key)
                if (value.isEmpty()) toast("Введіть назву позиції")
                else if (items.any { it.equals(value, true) }) toast("Така позиція вже існує")
                else {
                    items.add(value); prefs.edit().putStringSet(key, items.toSet()).apply()
                    if (key == "means") { selectedMeans = value; prefs.edit().putString("selected_means", value).apply() }
                    else { selectedWarehouse = value; prefs.edit().putString("selected_warehouse", value).apply() }
                    refreshSelections(); toast("Позицію додано й вибрано")
                }
            }.setNegativeButton("Скасувати", null).show()
    }

    private fun removeItem(key: String) {
        val items = getItems(key)
        if (items.isEmpty()) { toast("Список порожній"); return }
        AlertDialog.Builder(this).setTitle("Видалити: ${itemKeyTitle(key)}")
            .setItems(items.toTypedArray()) { _, index ->
                val removed = items[index]; items.remove(removed)
                prefs.edit().putStringSet(key, items.toSet()).apply()
                if (key == "means" && selectedMeans == removed) { selectedMeans = items.firstOrNull() ?: emptyLabel(key); prefs.edit().putString("selected_means", selectedMeans).apply() }
                if (key == "warehouses" && selectedWarehouse == removed) { selectedWarehouse = items.firstOrNull() ?: emptyLabel(key); prefs.edit().putString("selected_warehouse", selectedWarehouse).apply() }
                refreshSelections(); toast("Позицію видалено")
            }.setNegativeButton("Скасувати", null).show()
    }

    private fun toggleScan() {
        if (!scanning) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                pendingScanStart = true
                permission.launch(Manifest.permission.CAMERA)
            }
        } else {
            scanning = false
            pendingScanStart = false
            restartCameraOnResume = false
            restoreTorchOnResume = false

            if (newCodesThisSession > 0) showStatus("Додано $newCodesThisSession ${codeWord(newCodesThisSession)}", false)
            else showStatus("Нових кодів не додано", true)
            newCodesThisSession = 0

            cameraRequestId++
            cameraStartPending = false
            camera?.cameraControl?.enableTorch(false)
            cameraProvider?.unbindAll()
            camera = null
            imageCapture = null
            torchOn = false

            scanButton.text = "Почати сканування"
            scanLineView.visibility = View.GONE
            cameraHint.visibility = View.GONE
            torchButton.visibility = View.GONE
            torchButton.text = "Увімкнути ліхтарик"
            previewView.visibility = View.INVISIBLE
        }
    }

        private fun scanPhoto(uri: android.net.Uri) {
        val addedBefore = codes.size
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()
        val scanner = BarcodeScanning.getClient(options)
        try {
            val image = InputImage.fromFilePath(this, uri)
            scanner.process(image)
                .addOnSuccessListener { results ->
                    val values = results
                        .distinctBy { "${it.format}:${it.rawValue?.trim().orEmpty()}" }
                        .sortedBy { if (it.format == Barcode.FORMAT_QR_CODE) 0 else 1 }
                        .flatMap { barcode ->
                            val raw = barcode.rawValue?.trim().orEmpty()
                            if (raw.isEmpty() || !isChecksumValidForFormat(raw, barcode.format)) emptyList()
                            else if (barcode.format == Barcode.FORMAT_QR_CODE) splitQrPayload(raw)
                            else listOf(raw)
                        }
                        .distinct()
                    if (values.isEmpty()) {
                        showStatus("На фото кодів не знайдено", true)
                    } else {
                        values.forEach { handleCode(it) }
                        val added = codes.size - addedBefore
                        if (added > 0) showStatus("З фото додано $added ${codeWord(added)}", false)
                        else showStatus("Нових кодів не додано", true)
                    }
                }
                .addOnFailureListener {
                    showStatus("Не вдалося розпізнати коди на фото", true)
                }
                .addOnCompleteListener { scanner.close() }
        } catch (_: Exception) {
            scanner.close()
            showStatus("Не вдалося відкрити це фото", true)
        }
    }

    private fun startCamera() {
        if (cameraStartPending) return
        if (!photoMode && scanning) return

        val requestedPhotoMode = photoMode
        if (!requestedPhotoMode) {
            diagnosticStartMs = SystemClock.elapsedRealtime()
            diagnosticFirstFormats.clear()
            Log.i(diagnosticTag, "SCAN_START")
            writeDiagnosticEvent("SCAN_START")
        }
        cameraStartPending = true
        val requestId = ++cameraRequestId
        newCodesThisSession = 0

        if (!requestedPhotoMode) {
            scanning = true
            scanButton.text = "Припинити сканування"
        }

        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (requestId != cameraRequestId || photoMode != requestedPhotoMode ||
                (!requestedPhotoMode && !scanning) || isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                return@addListener
            }
            cameraStartPending = false
            val provider = providerFuture.get()
            cameraProvider = provider
            val previewBuilder = Preview.Builder()
            Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val options = BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
            val scanner = BarcodeScanning.getClient(options)
            val analysisBuilder = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            val analysis = analysisBuilder.build()
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            Camera2Interop.Extender(captureBuilder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            imageCapture = captureBuilder.build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null || !scanning || photoMode) { proxy.close(); return@setAnalyzer }
                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                val frameStartedAt = SystemClock.elapsedRealtime()
                scanner.process(image).addOnSuccessListener { results ->
                    val frameDurationMs = SystemClock.elapsedRealtime() - frameStartedAt
                    analysisFrame++
                    if (results.isNotEmpty()) {
                        Log.d(diagnosticTag, "FRAME frame=$analysisFrame durationMs=$frameDurationMs results=${results.size}")
                    }
                    val frame = analysisFrame
                    val seenThisFrame = mutableSetOf<String>()
                    val confirmedNow = mutableListOf<String>()
                    results.distinctBy { "${it.format}:${it.rawValue?.trim().orEmpty()}" }
                        .sortedBy { if (it.format == Barcode.FORMAT_QR_CODE) 0 else 1 }
                        .forEach { barcode ->
                        val raw = barcode.rawValue?.trim().orEmpty()
                        if (raw.isEmpty()) return@forEach
                        // Не приймаємо зчитані з помилкою EAN-13/EAN-8/UPC-A.
                        if (!isChecksumValidForFormat(raw, barcode.format)) return@forEach
                        if (diagnosticFirstFormats.add(barcode.format)) {
                            val elapsed = SystemClock.elapsedRealtime() - diagnosticStartMs
                            val formatName = if (barcode.format == Barcode.FORMAT_QR_CODE) "QR" else "LINEAR_OR_OTHER"
                            Log.i(diagnosticTag, "FIRST_VALID format=$formatName elapsedMs=$elapsed")
                            writeDiagnosticEvent("FIRST_VALID format=$formatName elapsedMs=$elapsed")
                        }
                        val stabilityKey = "${barcode.format}:$raw"
                        seenThisFrame.add(stabilityKey)
                        val state = stability[stabilityKey]
                        val next = if (state != null && state.lastFrame == frame - 1) {
                            StabilityState(frame, state.count + 1, state.confirmed)
                        } else {
                            StabilityState(frame, 1, false)
                        }
                        stability[stabilityKey] = next
                        if (next.count >= 3 && !next.confirmed) {
                            val elapsed = SystemClock.elapsedRealtime() - diagnosticStartMs
                            val formatName = if (barcode.format == Barcode.FORMAT_QR_CODE) "QR" else "LINEAR_OR_OTHER"
                            Log.i(diagnosticTag, "CONFIRMED format=$formatName elapsedMs=$elapsed stableFrames=${next.count}")
            writeDiagnosticEvent("CONFIRMED format=$formatName elapsedMs=$elapsed stableFrames=${next.count}")
                            next.confirmed = true
                            if (barcode.format == Barcode.FORMAT_QR_CODE) {
                                confirmedNow.addAll(splitQrPayload(raw))
                            } else {
                                confirmedNow.add(raw)
                            }
                        }
                    }
                    // Якщо код зник із кадру, наступна поява має пройти перевірку стабільності заново.
                    stability.keys.toList().filter { it !in seenThisFrame }.forEach { stability.remove(it) }
                    if (confirmedNow.isNotEmpty()) {
                        runOnUiThread { confirmedNow.distinct().forEach { handleCode(it) } }
                    }
                }.addOnCompleteListener { proxy.close() }
            }
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, imageCapture)
                scanning = !photoMode
                previewView.visibility = View.VISIBLE
                scanLineView.visibility = if (!photoMode && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) View.VISIBLE else View.GONE
                cameraHint.text = ""
                cameraHint.visibility = View.GONE
                torchButton.visibility = if (photoMode) View.GONE else View.VISIBLE
                if (!photoMode) scanButton.text = "Припинити сканування"

                // Відновлюємо ліхтарик після фактичного запуску камери.
                if (restoreTorchOnResume && scanning && !photoMode) {
                    val activeCamera = camera
                    if (activeCamera != null) {
                        activeCamera.cameraControl.enableTorch(true)
                        torchOn = true
                    } else {
                        torchOn = false
                    }
                    if (::torchButton.isInitialized) {
                        torchButton.text =
                            if (torchOn) "Вимкнути ліхтарик" else "Увімкнути ліхтарик"
                    }
                    restoreTorchOnResume = false
                }
            } catch (_: Exception) {
                cameraStartPending = false
                scanning = false
                camera = null
                imageCapture = null
                cameraProvider?.unbindAll()
                torchOn = false
                restoreTorchOnResume = false
                previewView.visibility = View.INVISIBLE
                scanLineView.visibility = View.GONE
                torchButton.visibility = View.GONE
                if (::scanButton.isInitialized) scanButton.text = "Почати сканування"
                if (::torchButton.isInitialized) {
                    torchButton.text = "Увімкнути ліхтарик"
                }
                showStatus("Не вдалося запустити камеру", true)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * QR може містити один код або список кодів, розділених переносами рядків,
     * табуляцією, крапкою з комою, комою чи вертикальною рискою.
     * Не розбиваємо довільний текст за пробілами, щоб не пошкодити звичайні значення.
     */
    private fun splitQrPayload(payload: String): List<String> {
        val parts = payload.trim()
            .split(Regex("[\\r\\n\\t;,|]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.size > 1 && parts.all { it.length >= 4 }) parts.distinct() else listOf(payload.trim())
    }

    private fun isChecksumValidForFormat(value: String, format: Int): Boolean {
        val digits = value.filter { it.isDigit() }
        if (digits != value) return true // не застосовуємо EAN-перевірку до текстових/QR-даних
        return when (format) {
            Barcode.FORMAT_EAN_13 -> digits.length == 13 && hasGs1CheckDigit(digits)
            Barcode.FORMAT_EAN_8 -> digits.length == 8 && hasGs1CheckDigit(digits)
            Barcode.FORMAT_UPC_A -> digits.length == 12 && hasGs1CheckDigit(digits)
            else -> true
        }
    }

    private fun hasGs1CheckDigit(digits: String): Boolean {
        if (digits.length < 2 || !digits.all { it in '0'..'9' }) return false
        val body = digits.dropLast(1)
        val expected = body.reversed().mapIndexed { index, ch ->
            ch.digitToInt() * if (index % 2 == 0) 3 else 1
        }.sum().let { (10 - it % 10) % 10 }
        return expected == digits.last().digitToInt()
    }

    private fun handleCode(value: String) {
        val now = System.currentTimeMillis()
        val previousAt = lastProcessedAt[value] ?: 0L
        if (now - previousAt < 2000) return
        lastProcessedAt[value] = now
        if (codes.contains(value)) {
            showStatus("КОД ВЖЕ БУВ!", true)
            writeDiagnosticEvent("CODE_DUPLICATE")
            scanFeedbackView.showDuplicate()
            vibrateScanFeedback(true)
            if (soundEnabled) tone.startTone(ToneGenerator.TONE_PROP_NACK, 180)
        } else {
            codes.add(value)
            writeDiagnosticEvent("CODE_ADDED")
            newCodesThisSession++
            prefs.edit().putStringSet("codes", codes.toSet()).apply()
            showStatus("Новий код: $value", false)
            scanFeedbackView.showSuccess()
            vibrateScanFeedback(false)
            if (soundEnabled) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
            refreshList()
        }
    }

    private fun vibrateScanFeedback(duplicate: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager)
                    .defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            }

            if (!vibrator.hasVibrator()) return

            val timings = if (duplicate) longArrayOf(0, 70, 65, 70) else longArrayOf(0, 100)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    android.os.VibrationEffect.createWaveform(
                        timings,
                        -1
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, -1)
            }
        } catch (e: Exception) {
            Log.w("ScanDiagnostics", "Vibration feedback unavailable", e)
        }
    }

    private fun showStatus(message: String, duplicate: Boolean) {
        status.visibility = View.VISIBLE
        status.text = message
        status.setTextColor(if (duplicate) Color.rgb(255, 125, 135) else Color.rgb(75, 157, 255))
        status.background = rounded(if (duplicate) Color.rgb(75, 31, 36) else Color.rgb(28, 53, 78), 16)
        status.postDelayed({
            if (status.text == message) {
                status.text = "Готово до сканування"
                status.setTextColor(Color.rgb(170, 178, 190))
                status.background = rounded(Color.rgb(27, 30, 36), 16, Color.rgb(57, 62, 70), 1)
                status.visibility = View.GONE
            }
        }, 1800)
    }

    private fun toggleTorch() {
        val c = camera ?: run { toast("Спочатку запусти камеру"); return }
        torchOn = !torchOn
        restoreTorchOnResume = torchOn
        c.cameraControl.enableTorch(torchOn)
        torchButton.text = if (torchOn) "Вимкнути ліхтарик" else "Увімкнути ліхтарик"
    }

    private fun refreshList() {
        codeRows.removeAllViews()
        countBadge.text = "${photos.size} фото · ${codes.size} кодів"
        sendButton.text = "Надіслати"
        codes.forEach { code ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(4), dp(8), dp(4))
                background = rounded(Color.rgb(27, 30, 36), 20, Color.rgb(57, 62, 70), 1)
            }
            row.addView(TextView(this).apply {
                text = code
                textSize = 16f
                setTextColor(Color.rgb(235, 238, 243))
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, dp(46), 1f))
            row.addView(TextView(this).apply {
                text = "×"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(170, 178, 190))
                isClickable = true
                isFocusable = true
                setPadding(dp(12), 0, dp(8), 0)
                setOnClickListener {
                    codes.remove(code)
                    prefs.edit().putStringSet("codes", codes.toSet()).apply()
                    refreshList()
                }
            }, LinearLayout.LayoutParams(dp(38), dp(46)))
            codeRows.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        if (codes.isEmpty()) {
            codeRows.addView(TextView(this).apply {
                text = "Ще немає зчитаних кодів"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(170, 178, 190))
                setPadding(0, dp(18), 0, dp(18))
            })
        }
        photoRows.removeAllViews()
        photos.forEachIndexed { index, path ->
            photoRows.addView(TextView(this).apply {
                text = "Фото ${index + 1}: ${File(path).name}   ×"
                textSize = 14f; setTextColor(Color.rgb(235, 238, 243)); setPadding(dp(12), dp(8), dp(8), dp(8))
                background = rounded(Color.rgb(27, 30, 36), 16, Color.rgb(57, 62, 70), 1)
                isClickable = true
                setOnClickListener { photos.remove(path); runCatching { File(path).delete() }; prefs.edit().putStringSet("photos", photos.toSet()).apply(); refreshList() }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this).setTitle("Очистити список кодів?")
            .setMessage("Усі коди поточної збірки буде видалено.")
            .setPositiveButton("Очистити") { _, _ ->
                codes.clear(); prefs.edit().remove("codes").apply(); refreshList(); showStatus("Список очищено", false)
            }.setNegativeButton("Скасувати", null).show()
    }

    private fun transliterateForFilename(value: String): String {
        val map = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d",
            'е' to "e", 'є' to "ye", 'ж' to "zh", 'з' to "z", 'и' to "y", 'і' to "i",
            'ї' to "yi", 'й' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
            'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
            'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
            'ь' to "", 'ю' to "yu", 'я' to "ya", 'ъ' to "", 'ы' to "y", 'э' to "e",
            'ё' to "yo"
        )
        val result = buildString {
            value.lowercase(java.util.Locale.forLanguageTag("uk")).forEach { ch ->
                when {
                    map.containsKey(ch) -> append(map[ch])
                    ch.isLetterOrDigit() -> append(ch)
                    ch.isWhitespace() || ch == '-' || ch == '_' -> append('_')
                }
            }
        }.replace(Regex("_+"), "_").trim('_')
        return result.ifBlank { "photo" }
    }

    private fun confirmClearPhotos() {
        AlertDialog.Builder(this).setTitle("Очистити список фотографій?")
            .setMessage("Усі накопичені фотографії буде видалено зі списку.")
            .setPositiveButton("Очистити") { _, _ ->
                photos.toList().forEach { path -> runCatching { File(path).delete() } }
                photos.clear()
                prefs.edit().remove("photos").apply()
                refreshList()
                showStatus("Список фотографій очищено", false)
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun renderModeToggle() {
        if (!::scanModeOption.isInitialized || !::photoModeOption.isInitialized || !::modeIndicator.isInitialized) return
        val half = (modeButton.width - modeButton.paddingLeft - modeButton.paddingRight) / 2f
        if (modeButton.width > 0) {
            val targetX = if (photoMode) half else 0f
            modeIndicator.animate().translationX(targetX).setDuration(180).start()
        }
        scanModeOption.setTextColor(if (!photoMode) Color.WHITE else Color.rgb(170, 178, 190))
        photoModeOption.setTextColor(if (photoMode) Color.WHITE else Color.rgb(170, 178, 190))
    }

    private fun changeMode(toPhotoMode: Boolean) {
        if (photoMode == toPhotoMode) return

        cameraRequestId++
        cameraStartPending = false
        camera?.cameraControl?.enableTorch(false)
        cameraProvider?.unbindAll()
        camera = null
        imageCapture = null
        scanning = false
        pendingScanStart = false
        torchOn = false
        restoreTorchOnResume = false
        restartCameraOnResume = false
        scanLineView.visibility = View.GONE
        torchButton.visibility = View.GONE
        torchButton.text = "Увімкнути ліхтарик"

        photoMode = toPhotoMode
        prefs.edit().putBoolean("photo_mode", photoMode).apply()

        previewView.visibility = if (photoMode) View.VISIBLE else View.INVISIBLE
        cameraHint.text = ""
        cameraHint.visibility = View.GONE
        scanButton.text = "Почати сканування"

        renderModeToggle()
        captureButton.visibility = if (photoMode) View.VISIBLE else View.GONE
        scanButton.visibility = if (photoMode) View.GONE else View.VISIBLE

        if (photoMode && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        }
        refreshList()
    }

        private fun capturePhoto() {
        val capture = imageCapture ?: run { toast("Спочатку запустіть камеру"); return }
        val dir = File(filesDir, "photos").apply { mkdirs() }
        val safeMeans = transliterateForFilename(selectedMeans)
        val timestamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date())
        val file = File(dir, "${safeMeans}_${timestamp}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                photos.add(file.absolutePath)
                prefs.edit().putStringSet("photos", photos.toSet()).apply()
                refreshList()
                showStatus("Фото додано: ${photos.size}", false)
            }
            override fun onError(exception: ImageCaptureException) { showStatus("Не вдалося зробити фото", true) }
        })
    }

    private fun shareCodes() {
        if (photoMode) {
            val existingPhotos = photos.map(::File).filter { it.isFile && it.canRead() }
            if (existingPhotos.isEmpty()) { toast("Немає доступних фотографій для надсилання"); return }
            writeDiagnosticEvent("SHARE_PHOTOS_START count=${existingPhotos.size}")
            try {
                val uris = ArrayList<android.net.Uri>()
                existingPhotos.forEach { file ->
                    uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
                }
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "image/jpeg"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    putExtra(Intent.EXTRA_TEXT, buildShareMessage(existingPhotos.size, true))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = ClipData.newUri(contentResolver, "Фотографії тари", uris.first()).also { clip ->
                        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    }
                }
                startActivity(Intent.createChooser(intent, "Надіслати фотографії"))
            } catch (e: Exception) {
                writeDiagnosticEvent("SHARE_PHOTOS_ERROR type=${e.javaClass.simpleName}")
                showStatus("Не вдалося підготувати фотографії для WhatsApp: ${e.localizedMessage ?: "помилка доступу до файлів"}", true)
            }
        } else {
            if (codes.isEmpty()) { toast("Немає кодів для надсилання"); return }
            writeDiagnosticEvent("SHARE_TEXT_START count=${codes.size}")
            val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, buildShareMessage(codes.size, false)) }
            startActivity(Intent.createChooser(intent, "Надіслати коди"))
        }
    }

    private fun warehouseAccusative(name: String): String {
        val value = name.trim()
        if (value.length < 2) return value

        return when {
            value.endsWith("а", ignoreCase = true) ->
                value.dropLast(1) + if (value.last().isUpperCase()) "У" else "у"

            value.endsWith("я", ignoreCase = true) ->
                value.dropLast(1) + if (value.last().isUpperCase()) "Ю" else "ю"

            else -> value
        }
    }

    private fun buildShareMessage(count: Int, forPhotos: Boolean): String {
        val returnable = returnableCheckbox.isChecked
        val moving = moveCheckbox.isChecked
        val operation = when { returnable -> "Здано"; moving -> "Переміщено"; else -> "Отримано" }
        val warehouse = warehouseAccusative(selectedWarehouse)
        val header = when {
            returnable -> "*Здача тари з-під $selectedMeans*"
            moving -> "*Переміщення тари з-під $selectedMeans на $warehouse*"
            else -> "*${selectedMeans}* на *${warehouse}*"
        }
        val countLine = "*$operation: $count*"
        return if (forPhotos) "$header\n\n$countLine" else "$header\n\n$countLine\n\n" + codes.joinToString("\n")
    }

    private fun codeWord(n: Int): String = when {
        n % 10 == 1 && n % 100 != 11 -> "код"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "коди"
        else -> "кодів"
    }

    override fun onPause() {
        cameraRequestId++
        cameraStartPending = false
        if (::scanLineView.isInitialized) scanLineView.visibility = View.GONE

        restartCameraOnResume = photoMode

        if (torchOn) {
            camera?.cameraControl?.enableTorch(false)
            torchOn = false
            if (::torchButton.isInitialized) torchButton.text = "Увімкнути ліхтарик"
        }

        if (!photoMode) {
            scanning = false
            pendingScanStart = false
            restoreTorchOnResume = false
            if (::scanButton.isInitialized) scanButton.text = "Почати сканування"
            if (::torchButton.isInitialized) torchButton.visibility = View.GONE
            if (::cameraHint.isInitialized) cameraHint.visibility = View.GONE
            if (::previewView.isInitialized) previewView.visibility = View.INVISIBLE
        }

        cameraProvider?.unbindAll()
        camera = null
        imageCapture = null
        if (updateReceiverRegistered) {
            unregisterReceiver(updateDownloadReceiver)
            updateReceiverRegistered = false
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (!updateReceiverRegistered) {
            val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                updateDownloadReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
            updateReceiverRegistered = true
        }
        window.decorView.post {
            if (!isFinishing && !isDestroyed) {
                checkExistingUpdateDownload()
            }
        }
        if (restartCameraOnResume && photoMode &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            restartCameraOnResume = false
            startCamera()
        } else {
            restartCameraOnResume = false
        }
        if (::scanLineView.isInitialized) {
            scanLineView.visibility = if (!photoMode && scanning && camera != null) View.VISIBLE else View.GONE
        }
    }

        private fun checkForUpdates(
        showUpToDate: Boolean = true,
        automatic: Boolean = false
    ) {
        if (!automatic) {
            Toast.makeText(this, "Перевіряємо оновлення...", Toast.LENGTH_SHORT).show()
        }

        writeDiagnosticEvent("UPDATE_CHECK_START automatic=$automatic")
        Thread {
            try {
                val url = URL(
                    "https://api.github.com/repos/mechanicuskh/SkannerKodiv/releases/latest"
                )
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 15000
                connection.setRequestProperty("Accept", "application/vnd.github+json")

                val response = try {
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }

                val release = JSONObject(response)
                val tag = release.optString("tag_name").removePrefix("v")
                writeDiagnosticEvent("UPDATE_CHECK_RESULT version=$tag")
                val notes = release.optString("body").ifBlank { "Опис змін відсутній." }
                val assets = release.getJSONArray("assets")

                var apkUrl = ""
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name") == "app-release.apk") {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }

                val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
                val newer = tag.split(".").mapNotNull { it.toIntOrNull() }
                val installed = current.split(".").mapNotNull { it.toIntOrNull() }

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread

                    when {
                        newer.isEmpty() -> {
                            if (!automatic) {
                                Toast.makeText(
                                    this, "Не вдалося визначити версію релізу.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }

                        compareVersions(newer, installed) <= 0 -> {
                            if (showUpToDate) {
                                AlertDialog.Builder(this)
                                    .setTitle("Оновлення")
                                    .setMessage("У вас актуальна версія $current.")
                                    .setPositiveButton("OK", null)
                                    .show()
                            }
                        }

                        apkUrl.isBlank() -> {
                            if (!automatic) {
                                AlertDialog.Builder(this)
                                    .setTitle("Оновлення $tag")
                                    .setMessage("Знайдено нову версію, але APK не прикріплено до релізу.")
                                    .setPositiveButton("OK", null)
                                    .show()
                            }
                        }

                        else -> {
                            AlertDialog.Builder(this)
                                .setTitle("Доступне оновлення $tag")
                                .setMessage("$notes\n\nВстановлена версія: $current")
                                .setNegativeButton("Пропустити", null)
                                .setPositiveButton("Оновити") { _, _ ->
                                    downloadUpdate(apkUrl, tag)
                                }
                                .show()
                        }
                    }
                }
            } catch (e: Exception) {
                writeDiagnosticEvent("UPDATE_CHECK_ERROR type=${e.javaClass.simpleName}")
                runOnUiThread {
                    if (!automatic && !isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            "Не вдалося перевірити оновлення. Перевірте інтернет.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun compareVersions(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    private fun downloadUpdate(apkUrl: String, version: String) {
        val savedId = prefs.getLong("update_download_id", -1L)

        if (savedId != -1L) {
            val query = DownloadManager.Query().setFilterById(savedId)
            val cursor = downloadManager.query(query)
            var status = -1
            if (cursor != null) {
                cursor.use {
                    if (it.moveToFirst()) {
                        status = it.getInt(
                            it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                        )
                    }
                }
            }

            if (status == DownloadManager.STATUS_PENDING ||
                status == DownloadManager.STATUS_RUNNING ||
                status == DownloadManager.STATUS_PAUSED
            ) {
                Toast.makeText(
                    this,
                    "Оновлення вже завантажується у фоні.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }

            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                handleUpdateDownloadComplete(savedId)
                return
            }

            prefs.edit().putLong("update_download_id", -1L).apply()
        }

        val filename = "SkannerKodiv-${version.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
        val directory = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

        if (directory == null) {
            Toast.makeText(this, "Не вдалося отримати папку для оновлення.", Toast.LENGTH_LONG).show()
            return
        }

        val readyFile = File(directory, filename)
        if (readyFile.exists() && validateUpdateApk(readyFile, version)) {
            prefs.edit()
                .putString("update_ready_filename", filename)
                .putString("update_ready_version", version)
                .apply()
            promptToInstallUpdate(readyFile, version)
            return
        }

        cleanupOldUpdateFiles(setOf(filename))

        try {
            val request = DownloadManager.Request(Uri.parse(apkUrl))
                .setTitle("Оновлення Сканера QR та штрихкодів")
                .setDescription("Завантаження версії $version")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalFilesDir(
                    this,
                    Environment.DIRECTORY_DOWNLOADS,
                    filename
                )

            val id = downloadManager.enqueue(request)
            prefs.edit()
                .putLong("update_download_id", id)
                .putString("update_download_version", version)
                .putString("update_download_url", apkUrl)
                .putString("update_download_filename", filename)
                .remove("update_ready_filename")
                .remove("update_ready_version")
                .apply()

            Toast.makeText(
                this,
                "Завантаження версії $version розпочато. Воно продовжиться у фоні.",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Не вдалося почати завантаження: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun checkExistingUpdateDownload() {
        val id = prefs.getLong("update_download_id", -1L)
        if (id != -1L) {
            val query = DownloadManager.Query().setFilterById(id)
            val cursor = downloadManager.query(query)
            var status = -1

            if (cursor != null) {
                cursor.use {
                    if (it.moveToFirst()) {
                        status = it.getInt(
                            it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                        )
                    }
                }
            }

            when (status) {
                DownloadManager.STATUS_PENDING,
                DownloadManager.STATUS_RUNNING,
                DownloadManager.STATUS_PAUSED -> return

                DownloadManager.STATUS_SUCCESSFUL -> {
                    handleUpdateDownloadComplete(id)
                    return
                }

                DownloadManager.STATUS_FAILED -> {
                    Toast.makeText(
                        this,
                        "Завантаження оновлення не вдалося. Спробуйте ще раз.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }

            prefs.edit().putLong("update_download_id", -1L).apply()
        }

        val filename = prefs.getString("update_ready_filename", null) ?: return
        val version = prefs.getString("update_ready_version", null) ?: return
        val directory = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

        if (directory == null) {
            Toast.makeText(
                this,
                "Не вдалося отримати папку завантажень оновлення.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val file = File(directory, filename)
        val installedVersion = packageManager.getPackageInfo(packageName, 0)
            .versionName ?: "0"
        val downloadedParts = version.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
        val installedParts = installedVersion.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }

        if (downloadedParts.isNotEmpty() &&
            compareVersions(downloadedParts, installedParts) <= 0
        ) {
            file.delete()
            prefs.edit()
                .remove("update_ready_filename")
                .remove("update_ready_version")
                .apply()
            writeDiagnosticEvent("UPDATE_READY_DISCARDED installed=$installedVersion ready=$version")
            return
        }

        if (file.exists() && validateUpdateApk(file, version)) {
            promptToInstallUpdate(file, version)
        } else {
            prefs.edit()
                .remove("update_ready_filename")
                .remove("update_ready_version")
                .apply()
        }
    }

    private fun handleUpdateDownloadComplete(id: Long) {
        if (id != prefs.getLong("update_download_id", -1L)) return

        val query = DownloadManager.Query().setFilterById(id)
        val cursor = downloadManager.query(query)
        var status = -1

        if (cursor != null) {
            cursor.use {
                if (it.moveToFirst()) {
                    status = it.getInt(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                    )
                }
            }
        }

        if (status == DownloadManager.STATUS_FAILED) {
            prefs.edit().putLong("update_download_id", -1L).apply()
            Toast.makeText(this, "Не вдалося завантажити оновлення.", Toast.LENGTH_LONG).show()
            return
        }

        if (status != DownloadManager.STATUS_SUCCESSFUL) return

        val filename = prefs.getString("update_download_filename", null)
        val version = prefs.getString("update_download_version", null)
        if (filename.isNullOrBlank() || version.isNullOrBlank()) {
            prefs.edit().putLong("update_download_id", -1L).apply()
            return
        }

        val directory = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        if (directory == null) {
            prefs.edit()
                .putLong("update_download_id", -1L)
                .remove("update_download_filename")
                .remove("update_download_version")
                .remove("update_download_url")
                .apply()
            Toast.makeText(
                this,
                "Не вдалося отримати папку завантажень оновлення.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val file = File(directory, filename)
        if (!file.exists() || !validateUpdateApk(file, version)) {
            file.delete()
            prefs.edit()
                .putLong("update_download_id", -1L)
                .remove("update_download_filename")
                .remove("update_download_version")
                .remove("update_download_url")
                .apply()

            Toast.makeText(
                this,
                "Завантажений файл не пройшов перевірку версії. Спробуйте ще раз.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        prefs.edit()
            .putLong("update_download_id", -1L)
            .putString("update_ready_filename", filename)
            .putString("update_ready_version", version)
            .apply()

        promptToInstallUpdate(file, version)
    }

    private fun validateUpdateApk(file: File, expectedVersion: String): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        return try {
            val info = packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                ?: return false
            info.packageName == packageName &&
                info.versionName?.removePrefix("v") == expectedVersion.removePrefix("v")
        } catch (_: Exception) {
            false
        }
    }

    private var updatePromptShowing = false
    private var lastPromptedReadyVersion: String? = null

    private fun promptToInstallUpdate(file: File, version: String) {
        if (isFinishing || isDestroyed || updatePromptShowing) return
        if (lastPromptedReadyVersion == version) return

        lastPromptedReadyVersion = version
        updatePromptShowing = true

        val dialog = AlertDialog.Builder(this)
            .setTitle("Оновлення завантажено")
            .setMessage("Версія $version готова до встановлення.")
            .setNegativeButton("Пізніше", null)
            .setPositiveButton("Встановити") { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !packageManager.canRequestPackageInstalls()
                ) {
                    Toast.makeText(
                        this,
                        "Надайте дозвіл на встановлення застосунків із цього джерела, потім натисніть «Встановити» ще раз.",
                        Toast.LENGTH_LONG
                    ).show()
                    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    intent.data = Uri.parse("package:$packageName")
                    startActivity(intent)
                } else {
                    installDownloadedApk(file)
                }
            }
            .create()

        dialog.setOnDismissListener {
            updatePromptShowing = false
            lastPromptedReadyVersion = null
        }
        dialog.show()
    }

    private fun cleanupOldUpdateFiles(keepNames: Set<String> = emptySet()) {
        val downloadDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        downloadDir?.listFiles()?.forEach { file ->
            if (file.isFile &&
                file.name.startsWith("SkannerKodiv-") &&
                file.name.endsWith(".apk") &&
                file.name !in keepNames
            ) {
                file.delete()
            }
        }

        val legacyDir = File(filesDir, "updates")
        legacyDir.listFiles()?.forEach { file ->
            if (file.isFile &&
                (file.name == "app-release.apk" ||
                    (file.name == "app-release.apk.part" &&
                        System.currentTimeMillis() - file.lastModified() > 24L * 60 * 60 * 1000))
            ) {
                file.delete()
            }
        }
    }

    private fun installDownloadedApk(apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                apkFile
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    uri,
                    "application/vnd.android.package-archive"
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Не вдалося відкрити APK: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    private fun exportDiagnosticLog() {
        try {
            val logFile = File(filesDir, "diagnostics/diagnostics.log")
            if (!logFile.exists() || logFile.length() == 0L) {
                Toast.makeText(this, "Діагностичний журнал поки порожній", Toast.LENGTH_LONG).show()
                return
            }

            val uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                logFile
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Діагностичний журнал Сканера QR та штрихкодів")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Експортувати діагностичний журнал"))
        } catch (e: Exception) {
            Log.e(diagnosticTag, "Diagnostic log export failed", e)
            Toast.makeText(this, "Не вдалося експортувати журнал", Toast.LENGTH_LONG).show()
        }
    }

    private fun showAbout() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }

        content.addView(TextView(this).apply {
            text = "Сканер QR та штрихкодів\nПакетне сканування QR-кодів і штрихкодів. Працює без інтернету.\nВерсія: ${packageManager.getPackageInfo(packageName, 0).versionName}"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(16))
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("Про застосунок")
            .setView(content)
            .setNegativeButton("Закрити", null)
            .create()

        fun addActionButton(label: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            })
        }

        addActionButton("© Авторські права") { showCopyright() }
        addActionButton("Експортувати діагностичний журнал") {
            exportDiagnosticLog()
        }
        addActionButton("Перевірити оновлення") {
            checkForUpdates()
        }

        dialog.show()
    }

    private fun showCopyright() {
        AlertDialog.Builder(this).setTitle("Сканер QR та штрихкодів — Авторські права")
            .setMessage("© 2026 Анубіс (Yurii Ivanov). Усі права захищені.\n\nПрограмне забезпечення є власністю автора. Копіювання, модифікація, розповсюдження, публікація та комерційне використання повністю або частково без попереднього письмового дозволу автора заборонені.")
            .setPositiveButton("OK", null).show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdown()
        tone.release()
    }
}
