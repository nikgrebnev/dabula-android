package org.dabula.vpn.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.dabula.vpn.R
import org.dabula.vpn.core.mobile.Mobile
import org.dabula.vpn.data.ProfileStore
import org.dabula.vpn.databinding.ActivityQrScanBinding
import org.dabula.vpn.model.ProfileSummary
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QrScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQrScanBinding
    private lateinit var store: ProfileStore
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val isProcessing = AtomicBoolean(false)

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var lastRejectedPayload: String? = null

    @Volatile
    private var lastRejectedAtMs: Long = 0L

    private var lastInvalidAtMs: Long = 0L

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityQrScanBinding.inflate(layoutInflater)
        setContentView(binding.root)

        store = ProfileStore.getInstance(this)

        binding.qrToolbar.setNavigationOnClickListener { finish() }
        binding.pasteQrButton.setOnClickListener { showPasteQrDialog() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        analysisExecutor.shutdownNow()
        super.onDestroy()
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

            val preview = Preview.Builder().build().apply {
                surfaceProvider = binding.cameraPreview.surfaceProvider
            }

            val reader = MultiFormatReader().apply {
                setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                analyzeFrame(imageProxy, reader)
            }

            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            }.onFailure { err ->
                Snackbar.make(
                    binding.root,
                    getString(R.string.camera_start_failed, err.message ?: "unknown"),
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(imageProxy: ImageProxy, reader: MultiFormatReader) {
        try {
            if (isProcessing.get()) return
            val rawText = decodeQr(imageProxy, reader)?.trim() ?: return
            if (rawText.isEmpty()) return
            val now = System.currentTimeMillis()
            if (rawText == lastRejectedPayload && now - lastRejectedAtMs < INVALID_PAYLOAD_THROTTLE_MS) {
                return
            }
            if (!isProcessing.compareAndSet(false, true)) return
            runOnUiThread { validateAndSaveQr(rawText) }
        } finally {
            imageProxy.close()
        }
    }

    private fun decodeQr(image: ImageProxy, reader: MultiFormatReader): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        return try {
            val buffer = plane.buffer
            buffer.rewind()
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            val yData: ByteArray
            val dataWidth: Int
            if (pixelStride == 1) {
                yData = ByteArray(rowStride * height)
                val available = buffer.remaining().coerceAtMost(yData.size)
                buffer.get(yData, 0, available)
                dataWidth = rowStride
            } else {
                yData = ByteArray(width * height)
                val rowBytes = ByteArray(rowStride)
                for (row in 0 until height) {
                    val remaining = buffer.remaining()
                    if (remaining <= 0) break
                    val toRead = if (row < height - 1) {
                        rowStride.coerceAtMost(remaining)
                    } else {
                        ((width - 1) * pixelStride + 1).coerceAtMost(remaining)
                    }
                    buffer.get(rowBytes, 0, toRead)
                    var dstOffset = row * width
                    for (col in 0 until width) {
                        val srcIdx = col * pixelStride
                        if (srcIdx < toRead) {
                            yData[dstOffset++] = rowBytes[srcIdx]
                        }
                    }
                }
                dataWidth = width
            }

            val source = PlanarYUVLuminanceSource(
                yData,
                dataWidth,
                height,
                0,
                0,
                width,
                height,
                false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            reader.decodeWithState(bitmap).text
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }

    private fun showPasteQrDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_paste_qr, null)
        val input = dialogView.findViewById<TextInputEditText>(R.id.qrInputEditText)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.paste_qr_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty() && isProcessing.compareAndSet(false, true)) {
                    lastRejectedPayload = null
                    validateAndSaveQr(raw)
                }
            }
            .show()
    }

    private fun validateAndSaveQr(rawQr: String) {
        val cleanedQr = rawQr.trim()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val summaryJson = Mobile.inspectQR(cleanedQr)
                    val summary = ProfileSummary.fromJson(summaryJson)
                    store.saveProfile(cleanedQr, summaryJson)
                    summary
                }
            }

            result.onSuccess { summary ->
                lastRejectedPayload = null
                Toast.makeText(
                    this@QrScanActivity,
                    getString(R.string.qr_saved, summary.name.ifBlank { summary.vpnIp }),
                    Toast.LENGTH_SHORT
                ).show()
                setResult(RESULT_OK)
                finish()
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

    companion object {
        private const val INVALID_SNACKBAR_COOLDOWN_MS = 2000L
        private const val INVALID_PAYLOAD_THROTTLE_MS = 2000L
    }
}
