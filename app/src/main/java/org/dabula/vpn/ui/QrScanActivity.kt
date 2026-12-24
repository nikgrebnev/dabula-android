package org.dabula.vpn.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.core.mobile.Mobile
import org.dabula.vpn.data.MultiNetworkStorage
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.ActivityQrScanBinding
import org.dabula.vpn.databinding.DialogNetworkNameBinding
import org.dabula.vpn.model.MultiNodeConfigBuilder
import org.dabula.vpn.model.NetworkIdGenerator
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.StoredNetworkProfile
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class QrScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQrScanBinding
    private lateinit var store: ProfileStore
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isProcessing = AtomicBoolean(false)

    // Scratch buffers owned exclusively by analysisExecutor to avoid per-frame allocations at 1080p.
    private var yScratch: ByteArray = ByteArray(0)
    private var rowScratch: ByteArray = ByteArray(0)
    private var frameCounter: Int = 0

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var camera: Camera? = null

    @Volatile
    private var lastRejectedPayload: String? = null

    @Volatile
    private var lastRejectedAtMs: Long = 0L

    @Volatile
    private var lastFocusAtMs: Long = 0L

    private var currentZoomRatio: Float = 1.0f
    private var isTorchEnabled: Boolean = false
    private var lastInvalidAtMs: Long = 0L

    private val autoFocusRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val now = System.currentTimeMillis()
            if (camera != null && !isProcessing.get() && now - lastFocusAtMs >= AUTO_FOCUS_INTERVAL_MS) {
                triggerCenterFocus()
            }
            mainHandler.postDelayed(this, AUTO_FOCUS_INTERVAL_MS)
        }
    }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                Snackbar.make(
                    binding.root,
                    R.string.camera_permission_rationale,
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                decodeImageFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityQrScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets()

        store = ProfileStore.getInstance(this)

        binding.qrToolbar.setNavigationOnClickListener { finish() }
        binding.pickImageButton.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.pasteQrButton.setOnClickListener { showPasteQrDialog() }
        binding.zoomButton.setOnClickListener { cycleZoomPreset() }
        binding.torchButton.setOnClickListener { toggleTorch() }
        setupPreviewTouchControls()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onStart() {
        super.onStart()
        if (camera != null) {
            scheduleAutoCenterFocus()
        }
    }

    override fun onStop() {
        mainHandler.removeCallbacks(autoFocusRunnable)
        super.onStop()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        camera = null
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        analysisExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        val toolbarLeft = binding.qrToolbar.paddingLeft
        val toolbarTop = binding.qrToolbar.paddingTop
        val toolbarRight = binding.qrToolbar.paddingRight
        val toolbarBottom = binding.qrToolbar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.qrToolbar) { v, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                toolbarLeft + insets.left,
                toolbarTop + insets.top,
                toolbarRight + insets.right,
                toolbarBottom
            )
            windowInsets
        }

        val overlayLeft = binding.qrBottomOverlay.paddingLeft
        val overlayTop = binding.qrBottomOverlay.paddingTop
        val overlayRight = binding.qrBottomOverlay.paddingRight
        val overlayBottom = binding.qrBottomOverlay.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.qrBottomOverlay) { v, windowInsets ->
            val bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutout = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(
                overlayLeft + maxOf(bars.left, cutout.left),
                overlayTop,
                overlayRight + maxOf(bars.right, cutout.right),
                overlayBottom + bars.bottom
            )
            windowInsets
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            if (isFinishing || isDestroyed) return@addListener
            val provider = runCatching { cameraProviderFuture.get() }.getOrElse { err ->
                Snackbar.make(
                    binding.root,
                    getString(R.string.camera_start_failed, err.message ?: "unknown"),
                    Snackbar.LENGTH_LONG
                ).show()
                return@addListener
            }
            cameraProvider = provider

            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1920, 1080),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(resolutionSelector)
                .build()
                .apply {
                    surfaceProvider = binding.cameraPreview.surfaceProvider
                }

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                analyzeFrame(imageProxy)
            }

            runCatching {
                provider.unbindAll()
                val boundCamera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                camera = boundCamera
                setupCameraControls(boundCamera)
            }.onFailure { err ->
                Snackbar.make(
                    binding.root,
                    getString(R.string.camera_start_failed, err.message ?: "unknown"),
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setupCameraControls(boundCamera: Camera) {
        val info = boundCamera.cameraInfo
        val hasFlash = info.hasFlashUnit()
        binding.torchButton.visibility = if (hasFlash) View.VISIBLE else View.GONE
        info.torchState.removeObservers(this)
        if (hasFlash) {
            info.torchState.observe(this) { torchState ->
                val isOn = torchState == TorchState.ON
                isTorchEnabled = isOn
                binding.torchButton.isSelected = isOn
                binding.torchButton.setIconResource(
                    if (isOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off
                )
                binding.torchButton.contentDescription = getString(
                    if (isOn) R.string.torch_off_desc else R.string.torch_on_desc
                )
            }
        }

        info.zoomState.removeObservers(this)
        info.zoomState.observe(this) { state ->
            currentZoomRatio = state.zoomRatio
            binding.zoomButton.text = getString(R.string.zoom_ratio_format, state.zoomRatio)
            binding.zoomButton.visibility =
                if (state.maxZoomRatio > state.minZoomRatio) View.VISIBLE else View.GONE
        }

        binding.cameraPreview.post {
            if (!isFinishing && !isDestroyed) {
                triggerCenterFocus()
            }
        }
        scheduleAutoCenterFocus()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewTouchControls() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return false
                    val state = cam.cameraInfo.zoomState.value ?: return false
                    val nextZoom = (state.zoomRatio * detector.scaleFactor)
                        .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(nextZoom)
                    return true
                }
            }
        )

        var downX = 0f
        var downY = 0f
        var movedTooFar = false
        var wasScaling = false

        binding.cameraPreview.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            if (scaleDetector.isInProgress || event.pointerCount > 1) {
                wasScaling = true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    movedTooFar = false
                    wasScaling = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(event.x - downX, event.y - downY) > touchSlop) {
                        movedTooFar = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!wasScaling && !movedTooFar) {
                        triggerFocusAt(event.x, event.y)
                        view.performClick()
                    }
                }
            }
            true
        }
    }

    private fun cycleZoomPreset() {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val nextPreset = ZOOM_PRESETS.firstOrNull { it > currentZoomRatio + 0.1f }
            ?: ZOOM_PRESETS.first()
        val target = nextPreset.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(target)
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        cam.cameraControl.enableTorch(!isTorchEnabled)
    }

    private fun scheduleAutoCenterFocus() {
        mainHandler.removeCallbacks(autoFocusRunnable)
        mainHandler.postDelayed(autoFocusRunnable, AUTO_FOCUS_INTERVAL_MS)
    }

    private fun triggerCenterFocus() {
        val preview = binding.cameraPreview
        val w = preview.width
        val h = preview.height
        if (w <= 0 || h <= 0) return
        triggerFocusAt(w / 2f, h / 2f)
    }

    private fun triggerFocusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = binding.cameraPreview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
            .setAutoCancelDuration(AUTO_FOCUS_INTERVAL_MS, TimeUnit.MILLISECONDS)
            .build()
        lastFocusAtMs = System.currentTimeMillis()
        cam.cameraControl.startFocusAndMetering(action)
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            if (isProcessing.get()) return
            val rawText = decodeQr(imageProxy)?.trim() ?: return
            if (rawText.isEmpty()) return
            val now = System.currentTimeMillis()
            if (rawText == lastRejectedPayload && now - lastRejectedAtMs < INVALID_PAYLOAD_THROTTLE_MS) {
                return
            }
            if (!isProcessing.compareAndSet(false, true)) return
            runOnUiThread { handleScannedPayload(rawText) }
        } finally {
            imageProxy.close()
        }
    }

    private fun decodeQr(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val buffer = plane.buffer
        buffer.rewind()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (rowStride < width || pixelStride <= 0) return null

        val yData: ByteArray
        val dataWidth: Int
        if (pixelStride == 1) {
            val needed = rowStride * height
            if (yScratch.size < needed) {
                yScratch = ByteArray(needed)
            }
            val available = buffer.remaining().coerceAtMost(needed)
            val minRequired = (height - 1) * rowStride + width
            if (available < minRequired) return null
            buffer.get(yScratch, 0, available)
            yData = yScratch
            dataWidth = rowStride
        } else {
            val needed = width * height
            if (yScratch.size < needed) {
                yScratch = ByteArray(needed)
            }
            if (rowScratch.size < rowStride) {
                rowScratch = ByteArray(rowStride)
            }
            for (row in 0 until height) {
                val remaining = buffer.remaining()
                if (remaining <= 0) return null
                val toRead = if (row < height - 1) {
                    rowStride.coerceAtMost(remaining)
                } else {
                    ((width - 1) * pixelStride + 1).coerceAtMost(remaining)
                }
                buffer.get(rowScratch, 0, toRead)
                var dstOffset = row * width
                for (col in 0 until width) {
                    val srcIdx = col * pixelStride
                    if (srcIdx >= toRead) return null
                    yScratch[dstOffset++] = rowScratch[srcIdx]
                }
            }
            yData = yScratch
            dataWidth = width
        }

        val frameIndex = frameCounter++
        return QrFrameDecoder.decodeYuvLuminance(
            yData = yData,
            rowStride = dataWidth,
            width = width,
            height = height,
            frameIndex = frameIndex
        )
    }

    private fun decodeImageFromUri(uri: Uri) {
        if (!isProcessing.compareAndSet(false, true)) return
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                decodeQrFromImageUri(uri)
            }
            when (outcome) {
                is ImageDecodeOutcome.Decoded -> {
                    lastRejectedPayload = null
                    handleScannedPayload(outcome.payload)
                }
                ImageDecodeOutcome.NoQrFound -> {
                    isProcessing.set(false)
                    Snackbar.make(
                        binding.root,
                        R.string.qr_image_not_found,
                        Snackbar.LENGTH_LONG
                    ).show()
                }
                ImageDecodeOutcome.ReadError -> {
                    isProcessing.set(false)
                    Snackbar.make(
                        binding.root,
                        R.string.qr_image_load_failed,
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private sealed interface ImageDecodeOutcome {
        data class Decoded(val payload: String) : ImageDecodeOutcome
        data object NoQrFound : ImageDecodeOutcome
        data object ReadError : ImageDecodeOutcome
    }

    private fun decodeQrFromImageUri(uri: Uri): ImageDecodeOutcome {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsReadOk = runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
                true
            } ?: false
        }.getOrDefault(false)

        if (!boundsReadOk || bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return ImageDecodeOutcome.ReadError
        }

        var sampleSize = 1
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        while (maxDim / sampleSize > MAX_IMAGE_DECODE_DIM_PX) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        var decodedBitmap: Bitmap? = null
        var workingBitmap: Bitmap? = null
        return try {
            decodedBitmap = contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return ImageDecodeOutcome.ReadError

            workingBitmap = downscaleIfNeeded(decodedBitmap, MAX_IMAGE_DECODE_DIM_PX)
            val w = workingBitmap.width
            val h = workingBitmap.height
            if (w <= 0 || h <= 0) return ImageDecodeOutcome.ReadError

            val pixels = IntArray(w * h)
            workingBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val qrText = QrFrameDecoder.decodeRgbaPixels(pixels, w, h)?.trim()
            if (qrText.isNullOrEmpty()) {
                ImageDecodeOutcome.NoQrFound
            } else {
                ImageDecodeOutcome.Decoded(qrText)
            }
        } catch (_: Exception) {
            ImageDecodeOutcome.ReadError
        } finally {
            if (workingBitmap != null && workingBitmap !== decodedBitmap) {
                workingBitmap.recycle()
            }
            decodedBitmap?.recycle()
        }
    }

    private fun downscaleIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxDimension) return bitmap
        val scale = maxDimension.toFloat() / longest.toFloat()
        val targetW = (w * scale).roundToInt().coerceAtLeast(1)
        val targetH = (h * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun showPasteQrDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_paste_qr, null)
        val input = dialogView.findViewById<TextInputEditText>(R.id.qrInputEditText)
        val pasteClipboardButton =
            dialogView.findViewById<MaterialButton>(R.id.pasteFromClipboardButton)

        pasteClipboardButton.setOnClickListener {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
                ?.trim()
                .orEmpty()
            if (clipText.isEmpty()) {
                Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
            } else {
                input.setText(clipText)
                input.setSelection(clipText.length)
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.paste_qr_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty() && isProcessing.compareAndSet(false, true)) {
                    lastRejectedPayload = null
                    handleScannedPayload(raw)
                }
            }
            .show()
    }

    private fun handleScannedPayload(rawQr: String) {
        val cleanedQr = rawQr.trim()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val summaryJson = Mobile.inspectQR(cleanedQr)
                    val summary = ProfileSummary.fromJson(summaryJson)
                    val existingMatch = store.findMatchingNetwork(cleanedQr, summary)
                    val hasExistingNetworks = store.loadNetworks().isNotEmpty()
                    Triple(summary, existingMatch, hasExistingNetworks)
                }
            }

            result.onSuccess { (summary, existingMatch, hasExistingNetworks) ->
                lastRejectedPayload = null
                if (isFinishing || isDestroyed) return@onSuccess
                when {
                    existingMatch != null -> {
                        promptReplaceExistingNetwork(cleanedQr, summary, existingMatch)
                    }
                    !hasExistingNetworks -> {
                        saveFirstNetworkDirectly(cleanedQr, summary)
                    }
                    else -> {
                        promptAndSaveNewNetwork(cleanedQr, summary)
                    }
                }
            }.onFailure { err ->
                lastRejectedPayload = cleanedQr
                lastRejectedAtMs = System.currentTimeMillis()
                val now = System.currentTimeMillis()
                if (now - lastInvalidAtMs > INVALID_SNACKBAR_COOLDOWN_MS) {
                    lastInvalidAtMs = now
                    Snackbar.make(
                        binding.root,
                        getString(R.string.qr_invalid, err.message ?: "unknown"),
                        Snackbar.LENGTH_LONG
                    ).show()
                }
                isProcessing.set(false)
            }
        }
    }

    private fun promptReplaceExistingNetwork(
        cleanedQr: String,
        summary: ProfileSummary,
        existingMatch: StoredNetworkProfile
    ) {
        val displayName = existingMatch.name.ifBlank { existingMatch.certName.ifBlank { existingMatch.id } }
        val newIp = summary.vpnIp.trim()
        val oldIp = existingMatch.vpnIp.trim()
        val message = buildString {
            append(getString(R.string.qr_replace_message, displayName))
            if (newIp.isNotEmpty() && oldIp.isNotEmpty() && newIp != oldIp) {
                append(getString(R.string.qr_replace_ip_change, oldIp, newIp))
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.qr_replace_title)
            .setMessage(message)
            .setCancelable(true)
            .setOnCancelListener {
                lastRejectedPayload = cleanedQr
                lastRejectedAtMs = System.currentTimeMillis()
                isProcessing.set(false)
            }
            .setPositiveButton(getString(R.string.qr_replace_positive, displayName)) { _, _ ->
                lifecycleScope.launch {
                    val replacedResult = withContext(Dispatchers.IO) {
                        runCatching {
                            store.replaceNetworkQr(existingMatch.id, cleanedQr, summary)
                        }
                    }
                    replacedResult.onSuccess { replaced ->
                        val resolvedName = replaced?.name?.ifBlank { displayName } ?: displayName
                        val needsRestart = replaced?.enabled ?: existingMatch.enabled
                        val resultIntent = Intent().apply {
                            putExtra(EXTRA_RESULT_REPLACED_NAME, resolvedName)
                            putExtra(EXTRA_RESULT_NEEDS_RESTART, needsRestart)
                        }
                        setResult(RESULT_OK, resultIntent)
                        finish()
                    }.onFailure { err ->
                        Snackbar.make(
                            binding.root,
                            getString(R.string.qr_invalid, err.message ?: "unknown"),
                            Snackbar.LENGTH_LONG
                        ).show()
                        isProcessing.set(false)
                    }
                }
            }
            .setNeutralButton(R.string.qr_replace_add_new) { _, _ ->
                promptAndSaveNewNetwork(cleanedQr, summary)
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                lastRejectedPayload = cleanedQr
                lastRejectedAtMs = System.currentTimeMillis()
                isProcessing.set(false)
            }
            .show()
    }

    private fun saveFirstNetworkDirectly(cleanedQr: String, summary: ProfileSummary) {
        lifecycleScope.launch {
            val savedResult = withContext(Dispatchers.IO) {
                runCatching {
                    val existingNetworks = store.loadNetworks()
                    val nextId = NetworkIdGenerator.nextId(existingNetworks.map { it.id })
                    val certName = summary.name.trim()
                    val cachedExits = MultiNetworkStorage.normalizeCachedExits(summary.exits)
                    val profile = store.addOrUpdateNetwork(
                        StoredNetworkProfile(
                            id = nextId,
                            name = certName.ifBlank { nextId },
                            qr = cleanedQr,
                            enabled = true,
                            vpnIp = summary.vpnIp.trim(),
                            certName = certName,
                            expiresAtEpochSec = summary.notAfter,
                            addedAtEpochMs = System.currentTimeMillis(),
                            cachedExits = cachedExits
                        )
                    )
                    profile.name.ifBlank { profile.vpnIp }
                }
            }
            savedResult.onSuccess { displayName ->
                Toast.makeText(
                    this@QrScanActivity,
                    getString(R.string.qr_saved, displayName),
                    Toast.LENGTH_SHORT
                ).show()
                setResult(
                    RESULT_OK,
                    Intent().putExtra(EXTRA_RESULT_NEEDS_RESTART, true)
                )
                finish()
            }.onFailure { err ->
                Snackbar.make(
                    binding.root,
                    getString(R.string.qr_invalid, err.message ?: "unknown"),
                    Snackbar.LENGTH_LONG
                ).show()
                isProcessing.set(false)
            }
        }
    }

    private fun promptAndSaveNewNetwork(cleanedQr: String, summary: ProfileSummary) {
        val existingIds = store.loadNetworks().map { it.id }
        val generatedId = NetworkIdGenerator.nextId(existingIds)
        val certName = summary.name.trim()
        val defaultName = certName.ifBlank { generatedId }
        val cachedExits = MultiNetworkStorage.normalizeCachedExits(summary.exits)

        val nameBinding = DialogNetworkNameBinding.inflate(layoutInflater)
        nameBinding.networkNameInput.setText(defaultName)
        nameBinding.networkNameInput.setSelection(defaultName.length)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.network_add_name_title)
            .setView(nameBinding.root)
            .setCancelable(true)
            .setOnCancelListener {
                lastRejectedPayload = cleanedQr
                lastRejectedAtMs = System.currentTimeMillis()
                isProcessing.set(false)
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                lastRejectedPayload = cleanedQr
                lastRejectedAtMs = System.currentTimeMillis()
                isProcessing.set(false)
            }
            .setPositiveButton(R.string.save) { _, _ ->
                val chosenName = nameBinding.networkNameInput.text
                    ?.toString()
                    ?.trim()
                    ?.ifEmpty { defaultName }
                    ?: defaultName
                lifecycleScope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            val currentNetworks = store.loadNetworks()
                            val enabledCount = currentNetworks.count { it.enabled }
                            val shouldEnable = enabledCount < MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                            val profile = store.addOrUpdateNetwork(
                                StoredNetworkProfile(
                                    id = generatedId,
                                    name = chosenName,
                                    qr = cleanedQr,
                                    enabled = shouldEnable,
                                    vpnIp = summary.vpnIp.trim(),
                                    certName = certName,
                                    expiresAtEpochSec = summary.notAfter,
                                    addedAtEpochMs = System.currentTimeMillis(),
                                    cachedExits = cachedExits
                                )
                            )
                            profile to shouldEnable
                        }
                    }
                    saved.onSuccess { (profile, enabled) ->
                        val displayName = profile.name.ifBlank { profile.vpnIp }
                        val toastMsg = if (enabled) {
                            getString(R.string.qr_saved, displayName)
                        } else {
                            getString(
                                R.string.qr_saved_disabled_limit,
                                displayName,
                                MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS
                            )
                        }
                        Toast.makeText(
                            this@QrScanActivity,
                            toastMsg,
                            if (enabled) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                        setResult(
                            RESULT_OK,
                            Intent().putExtra(EXTRA_RESULT_NEEDS_RESTART, enabled)
                        )
                        finish()
                    }.onFailure { err ->
                        Snackbar.make(
                            binding.root,
                            getString(R.string.qr_invalid, err.message ?: "unknown"),
                            Snackbar.LENGTH_LONG
                        ).show()
                        isProcessing.set(false)
                    }
                }
            }
            .show()
    }

    companion object {
        const val EXTRA_ADD_NETWORK = "extra_add_network"
        const val EXTRA_RESULT_REPLACED_NAME = "extra_result_replaced_name"
        const val EXTRA_RESULT_NEEDS_RESTART = "extra_result_needs_restart"
        private const val INVALID_SNACKBAR_COOLDOWN_MS = 2000L
        private const val INVALID_PAYLOAD_THROTTLE_MS = 2000L
        private const val AUTO_FOCUS_INTERVAL_MS = 3000L
        private const val MAX_IMAGE_DECODE_DIM_PX = 2048
        private val ZOOM_PRESETS = floatArrayOf(1.0f, 1.5f, 2.0f)
    }
}
