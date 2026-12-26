package dev.remagnad.pococameralab

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs

/**
 * Stable multi-camera route for this device:
 * independent CameraDevice 0 (main) + CameraDevice 2 (ultra-wide).
 *
 * No logical cameras and no OutputConfiguration.setPhysicalCameraId().
 * Each CameraDevice owns an independent YUV ImageReader and capture session.
 * Image callbacks and teardown are serialized on the same camera handler.
 */
class ConcurrentCamera2LabActivity : ComponentActivity() {

    companion object {
        private const val PERMISSION_REQUEST = 2701
        private const val OPEN_TIMEOUT_MS = 20_000L
        private const val TARGET_WIDTH = 640
        private const val TARGET_HEIGHT = 480
        private const val MAX_PAIR_DELTA_MS = 50.0
        private const val MAX_TIMESTAMP_SAMPLES = 300
    }

    private class CameraSlot(
        val id: String,
        val label: String
    ) {
        var characteristics: CameraCharacteristics? = null
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var reader: ImageReader? = null
        var frameCount = 0
        var lastPreviewUpdateMs = 0L
        var sessionReady = false
        val pendingTimestamps = ArrayDeque<Long>()
    }

    private lateinit var cameraManager: CameraManager
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var standardButton: Button
    private lateinit var highResButton: Button
    private lateinit var stopButton: Button
    private lateinit var copyButton: Button
    private lateinit var preview0: ImageView
    private lateinit var preview2: ImageView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val report = StringBuilder()
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var slots: List<CameraSlot> = emptyList()

    @Volatile private var running = false
    @Volatile private var cleaningUp = false
    private var highResolutionMode = false
    private var openTimeout: Runnable? = null

    // Paired image timestamp statistics (monotonic sensor timestamps).
    private val pairedDeltasMs = ArrayDeque<Double>()
    private var pairedFrameCount = 0L
    private var unmatchedId0 = 0L
    private var unmatchedId2 = 0L
    private var lastPairLogCount = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        buildUi()
        appendInventorySummary()
    }

    private fun buildUi() {
        val title = TextView(this).apply {
            text = "INDEPENDENT CAMERA2 LAB"
            textSize = 20f
            setTextColor(Color.BLACK)
            setPadding(16, 18, 16, 8)
        }
        val description = TextView(this).apply {
            text = "Rota validada neste POCO: CameraDevice 0 (principal) + CameraDevice 2 (ultrawide), abertos diretamente e transmitindo em sessões independentes. O primeiro teste usa 640×480; o segundo testa uma resolução YUV maior até 1080p."
            textSize = 13f
            setPadding(16, 0, 16, 12)
        }

        standardButton = Button(this).apply {
            text = "Start • Main 0 + Ultrawide 2 (640×480)"
            setOnClickListener { startPairTest(highResolution = false) }
        }
        highResButton = Button(this).apply {
            text = "Stress • Main 0 + Ultrawide 2 (YUV até 1080p)"
            setOnClickListener { startPairTest(highResolution = true) }
        }
        stopButton = Button(this).apply {
            text = "Stop"
            isEnabled = false
            setOnClickListener { stopTest("Stopped by user", true) }
        }
        copyButton = Button(this).apply {
            text = "Copy diagnostics"
            isEnabled = false
            setOnClickListener { copyReport() }
        }

        preview0 = makePreview()
        preview2 = makePreview()

        val previews = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makePreviewColumn("MAIN • CAMERA ID 0", preview0), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makePreviewColumn("ULTRAWIDE • CAMERA ID 2", preview2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        statusText = TextView(this).apply {
            text = "Ready • Camera2 inventory loaded"
            textSize = 14f
            setPadding(16, 12, 16, 12)
        }
        reportText = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(16, 8, 16, 24)
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 4, 12, 4)
            addView(standardButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(highResButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(LinearLayout(this@ConcurrentCamera2LabActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(stopButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(copyButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(description)
            addView(controls)
            addView(statusText)
            addView(previews)
            addView(reportText)
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun makePreview() = ImageView(this).apply {
        setBackgroundColor(Color.rgb(24, 24, 24))
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        minimumHeight = dp(160)
    }

    private fun makePreviewColumn(label: String, image: ImageView): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@ConcurrentCamera2LabActivity).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(4, 8, 4, 4)
            })
            addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)))
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun appendInventorySummary() {
        appendReport("================================================")
        appendReport("INDEPENDENT CAMERA2 CONCURRENCY")
        appendReport("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendReport("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendReport("CameraManager.cameraIdList: ${cameraManager.cameraIdList.joinToString()}")
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val combinations = cameraManager.concurrentCameraIds
                    .map { it.sorted().joinToString(" + ") }
                appendReport("HAL-declared concurrent public combinations: ${combinations.joinToString(" | ").ifEmpty { "(none)" }}")
                appendReport("Observed on-device test: independent IDs 0 + 2 streamed concurrently even though ID 2 is not in cameraIdList.")
            } catch (e: Exception) {
                appendReport("getConcurrentCameraIds failed: ${errorText(e)}")
            }
        }
        appendReport("Active route: direct Camera2 openCamera(0) + openCamera(2).")
        appendReport("Logical IDs 4/5 are intentionally not used here.")
        updateReportUi()
    }

    private fun startPairTest(highResolution: Boolean) {
        if (running || cleaningUp) {
            statusText.text = "Previous camera test is still stopping."
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST)
            statusText.text = "Grant camera permission, then tap Start again."
            return
        }

        report.clear()
        slots = listOf(
            CameraSlot("0", "Main camera"),
            CameraSlot("2", "Ultra-wide camera")
        )
        running = true
        highResolutionMode = highResolution
        resetTimestampStats()
        preview0.setImageDrawable(null)
        preview2.setImageDrawable(null)

        appendReport("================================================")
        appendReport(if (highResolution) "TEST: DIRECT ID 0 + 2 HIGHER-RESOLUTION STRESS" else "TEST: DIRECT PHYSICAL-ID PROBE 0 + 2")
        appendReport("Pair: ID 0 (main) + ID 2 (ultra-wide)")
        appendReport("Resolution profile: " + if (highResolution) "largest YUV output up to 1920×1080" else "closest to 640×480")
        appendReport("Method: independent CameraDevice + independent CameraCaptureSession per ID.")
        appendReport("Both devices are opened before either session is created.")
        appendReport("No logical camera and no OutputConfiguration.setPhysicalCameraId().")
        appendReport("")

        try {
            slots.forEach { slot ->
                val characteristics = cameraManager.getCameraCharacteristics(slot.id)
                slot.characteristics = characteristics
                val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)
                appendReport("ID ${slot.id} characteristics: SUCCESS")
                appendReport("  in cameraIdList: ${slot.id in cameraManager.cameraIdList}")
                appendReport("  physicalCameraIds: ${characteristics.physicalCameraIds.sorted().joinToString().ifEmpty { "(none)" }}")
                appendReport("  YUV output sizes: ${sizes?.size ?: 0}")
                appendReport("  zoom range: ${characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}")
                if (sizes.isNullOrEmpty()) {
                    throw IllegalStateException("ID ${slot.id} does not advertise YUV_420_888 output")
                }
            }
        } catch (e: Exception) {
            running = false
            appendReport("PRECHECK FAILED: ${errorText(e)}")
            statusText.text = "Precheck failed • ${errorText(e)}"
            updateReportUi()
            return
        }

        startCameraThread()
        val handler = cameraHandler
        if (handler == null) {
            running = false
            appendReport("Could not start camera handler thread.")
            updateReportUi()
            return
        }

        setControlsRunning(true)
        openTimeout = Runnable {
            if (running && slots.any { it.device == null }) {
                appendReport("OPEN TIMEOUT: not all CameraDevices returned onOpened within ${OPEN_TIMEOUT_MS} ms.")
                appendReport("Opened IDs: ${slots.filter { it.device != null }.joinToString { it.id }.ifEmpty { "(none)" }}")
                stopTest("Open timeout", true)
            }
        }.also { mainHandler.postDelayed(it, OPEN_TIMEOUT_MS) }

        statusText.text = "Opening independent CameraDevice 0 + 2…"
        slots.forEach { slot ->
            try {
                appendReport("openCamera(${slot.id}): request submitted")
                cameraManager.openCamera(slot.id, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (!running) {
                            device.close()
                            return
                        }
                        slot.device = device
                        appendReport("openCamera(${slot.id}): onOpened SUCCESS")
                        if (slots.all { it.device != null }) {
                            openTimeout?.let(mainHandler::removeCallbacks)
                            openTimeout = null
                            appendReport("ALL DEVICES OPEN: 0 + 2")
                            appendReport("Only now will the two independent sessions be configured.")
                            configureBothSessions()
                        }
                        updateReportUi()
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        if (!running) {
                            device.close()
                            return
                        }
                        appendReport("CameraDevice ${slot.id}: onDisconnected")
                        device.close()
                        failTest("CameraDevice ${slot.id} disconnected")
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        if (!running) {
                            device.close()
                            return
                        }
                        appendReport("CameraDevice ${slot.id}: onError $error (${cameraErrorName(error)})")
                        device.close()
                        failTest("CameraDevice ${slot.id} returned ${cameraErrorName(error)}")
                    }
                }, handler)
            } catch (e: Exception) {
                appendReport("openCamera(${slot.id}): EXCEPTION ${errorText(e)}")
                failTest("openCamera(${slot.id}) failed")
                return
            }
        }
        updateReportUi()
    }

    private fun startCameraThread() {
        if (cameraThread != null) return
        val thread = HandlerThread("ConcurrentCamera2Lab").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
    }

    private fun configureBothSessions() {
        if (!running || slots.any { it.reader != null || it.session != null }) return
        val handler = cameraHandler ?: return

        // Allocate both readers before configuring the first session.
        try {
            slots.forEach { slot ->
                val sizes = slot.characteristics
                    ?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?: throw IllegalStateException("No YUV output map for ID ${slot.id}")

                val selectedSize = chooseYuvSize(sizes, highResolutionMode)
                val reader = ImageReader.newInstance(selectedSize.width, selectedSize.height, ImageFormat.YUV_420_888, 4)
                slot.reader = reader
                reader.setOnImageAvailableListener({ source -> handleImage(slot, source) }, handler)
                appendReport("ID ${slot.id} ImageReader: ${selectedSize.width}×${selectedSize.height}")
            }
        } catch (e: Exception) {
            appendReport("ImageReader setup failed: ${errorText(e)}")
            failTest("Could not create both YUV readers")
            return
        }

        slots.forEach { slot ->
            try {
                val device = slot.device ?: throw IllegalStateException("ID ${slot.id} is not open")
                val reader = slot.reader ?: throw IllegalStateException("ID ${slot.id} has no ImageReader")

                device.createCaptureSession(
                    listOf(reader.surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (!running) {
                                session.close()
                                return
                            }
                            slot.session = session
                            try {
                                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                    addTarget(reader.surface)
                                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                    val afModes = slot.characteristics
                                        ?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                                    if (afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) {
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    } else {
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                                    }
                                }.build()

                                session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                                    override fun onCaptureFailed(
                                        session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        failure: CaptureFailure
                                    ) {
                                        // Do not report expected cancellations after the user stopped the streams.
                                        if (!running) return
                                        appendReport("ID ${slot.id} capture failed while streaming: frame=${failure.frameNumber}, reason=${failure.reason}")
                                        mainHandler.post { updateReportUi() }
                                    }
                                }, handler)

                                slot.sessionReady = true
                                appendReport("ID ${slot.id} session CONFIGURED; repeating request started.")
                                if (slots.all { it.sessionReady }) {
                                    appendReport("BOTH INDEPENDENT CAPTURE SESSIONS ARE STREAMING.")
                                    mainHandler.post { statusText.text = "Both Camera2 streams are starting…" }
                                }
                                updateReportUi()
                            } catch (e: Exception) {
                                appendReport("ID ${slot.id} repeating request failed: ${errorText(e)}")
                                failTest("Could not start repeating request for ID ${slot.id}")
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                            appendReport("ID ${slot.id} session REJECTED by HAL (onConfigureFailed).")
                            failTest("HAL rejected session for ID ${slot.id}")
                        }
                    },
                    handler
                )
                appendReport("ID ${slot.id}: createCaptureSession submitted")
            } catch (e: Exception) {
                appendReport("ID ${slot.id} createCaptureSession exception: ${errorText(e)}")
                failTest("Could not configure session for ID ${slot.id}")
            }
        }
        updateReportUi()
    }

    private fun chooseYuvSize(sizes: Array<Size>, highResolution: Boolean): Size {
        val bounded = sizes.filter { it.width <= 1920 && it.height <= 1080 }
        if (highResolution) {
            return bounded.maxByOrNull { it.width.toLong() * it.height.toLong() }
                ?: sizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
                ?: throw IllegalStateException("No usable YUV sizes")
        }
        return bounded.minByOrNull {
            abs(it.width - TARGET_WIDTH) + abs(it.height - TARGET_HEIGHT)
        } ?: sizes.minByOrNull {
            abs(it.width - TARGET_WIDTH) + abs(it.height - TARGET_HEIGHT)
        } ?: throw IllegalStateException("No usable YUV sizes")
    }

    private fun handleImage(slot: CameraSlot, source: ImageReader) {
        // This callback and resource teardown are serialized on cameraHandler.
        if (!running) return
        var image: Image? = null
        try {
            image = source.acquireLatestImage() ?: return
            val frameNumber = ++slot.frameCount
            val timestamp = image.timestamp
            val width = image.width
            val height = image.height

            recordTimestamp(slot, timestamp)

            var bitmap: Bitmap? = null
            val now = SystemClock.elapsedRealtime()
            if (now - slot.lastPreviewUpdateMs >= 350L) {
                slot.lastPreviewUpdateMs = now
                bitmap = yuvToBitmap(image)
            }

            if (frameNumber == 1 || frameNumber % 30 == 0) {
                appendReport("ID ${slot.id} delivered frame $frameNumber • ${width}×${height} • ts=$timestamp")
            }

            val summary = timestampSummary()
            val previewBitmap = bitmap
            mainHandler.post {
                if (previewBitmap != null) {
                    if (slot.id == "0") preview0.setImageBitmap(previewBitmap) else preview2.setImageBitmap(previewBitmap)
                }
                val counts = slots.joinToString(" | ") { "ID ${it.id}: ${it.frameCount} frames" }
                if (slots.all { it.frameCount > 0 }) {
                    statusText.text = "BOTH STREAMS DELIVERING • $counts • $summary"
                } else {
                    statusText.text = "Receiving ID ${slot.id}: ${slot.frameCount} frames"
                }
                if (frameNumber == 1 || frameNumber % 30 == 0) updateReportUi()
            }
        } catch (e: IllegalStateException) {
            if (running) {
                appendReport("ImageReader ID ${slot.id} state error: ${errorText(e)}")
                mainHandler.post { updateReportUi() }
            }
        } catch (e: Exception) {
            if (running) {
                appendReport("ImageReader ID ${slot.id} error: ${errorText(e)}")
                mainHandler.post { updateReportUi() }
            }
        } finally {
            try { image?.close() } catch (_: IllegalStateException) {
                // The reader can invalidate the image during exceptional HAL teardown.
            }
        }
    }

    /**
     * Pair Image.timestamp values in chronological order. Only pairs inside a
     * 50 ms window are counted; older unmatched timestamps are discarded.
     */
    private fun recordTimestamp(slot: CameraSlot, timestampNs: Long) {
        slot.pendingTimestamps.addLast(timestampNs)
        while (slot.pendingTimestamps.size > 90) {
            slot.pendingTimestamps.removeFirst()
            if (slot.id == "0") unmatchedId0++ else unmatchedId2++
        }

        val id0 = slots.firstOrNull { it.id == "0" } ?: return
        val id2 = slots.firstOrNull { it.id == "2" } ?: return
        while (id0.pendingTimestamps.isNotEmpty() && id2.pendingTimestamps.isNotEmpty()) {
            val t0 = id0.pendingTimestamps.peekFirst()
            val t2 = id2.pendingTimestamps.peekFirst()
            val delta = abs(t0 - t2) / 1_000_000.0

            if (delta <= MAX_PAIR_DELTA_MS) {
                id0.pendingTimestamps.removeFirst()
                id2.pendingTimestamps.removeFirst()
                pairedFrameCount++
                pairedDeltasMs.addLast(delta)
                while (pairedDeltasMs.size > MAX_TIMESTAMP_SAMPLES) pairedDeltasMs.removeFirst()

                if (pairedFrameCount - lastPairLogCount >= 60) {
                    lastPairLogCount = pairedFrameCount
                    appendReport("Timestamp pairs=$pairedFrameCount • ${timestampSummary()}")
                }
            } else if (t0 < t2) {
                id0.pendingTimestamps.removeFirst()
                unmatchedId0++
            } else {
                id2.pendingTimestamps.removeFirst()
                unmatchedId2++
            }
        }
    }

    private fun resetTimestampStats() {
        pairedDeltasMs.clear()
        pairedFrameCount = 0L
        unmatchedId0 = 0L
        unmatchedId2 = 0L
        lastPairLogCount = 0L
    }

    private fun timestampSummary(): String {
        if (pairedDeltasMs.isEmpty()) return "timestamp pairs pending"
        val sorted = pairedDeltasMs.toList().sorted()
        val median = sorted[sorted.size / 2]
        val p95Index = (sorted.size * 0.95).toInt().coerceIn(0, sorted.lastIndex)
        val p95 = sorted[p95Index]
        return String.format(
            Locale.US,
            "pairs=%d • Δ median=%.3f ms p95=%.3f ms min=%.3f max=%.3f ms",
            pairedFrameCount, median, p95, sorted.first(), sorted.last()
        )
    }

    private fun yuvToBitmap(image: Image): Bitmap? {
        return try {
            val width = image.width
            val height = image.height
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val nv21 = ByteArray(width * height * 3 / 2)

            val yBuffer = yPlane.buffer.duplicate()
            var out = 0
            for (row in 0 until height) {
                val rowStart = row * yPlane.rowStride
                for (col in 0 until width) nv21[out++] = yBuffer.get(rowStart + col)
            }

            val uBuffer = uPlane.buffer.duplicate()
            val vBuffer = vPlane.buffer.duplicate()
            for (row in 0 until height / 2) {
                val uRow = row * uPlane.rowStride
                val vRow = row * vPlane.rowStride
                for (col in 0 until width / 2) {
                    nv21[out++] = vBuffer.get(vRow + col * vPlane.pixelStride)
                    nv21[out++] = uBuffer.get(uRow + col * uPlane.pixelStride)
                }
            }

            val jpeg = ByteArrayOutputStream()
            YuvImage(nv21, ImageFormat.NV21, width, height, null)
                .compressToJpeg(Rect(0, 0, width, height), 65, jpeg)
            BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size())
        } catch (_: Exception) {
            null
        }
    }

    private fun failTest(reason: String) {
        if (!running) return
        appendReport("TEST STOPPED: $reason")
        stopTest(reason, true)
    }

    private fun stopTest(reason: String, updateStatus: Boolean) {
        if (cleaningUp) return
        if (!running && cameraThread == null && slots.all { it.device == null && it.reader == null }) {
            if (updateStatus) statusText.text = reason
            setControlsRunning(false)
            return
        }

        running = false
        cleaningUp = true
        openTimeout?.let(mainHandler::removeCallbacks)
        openTimeout = null
        mainHandler.post {
            setControlsRunning(true)
            stopButton.isEnabled = false
        }

        val handler = cameraHandler
        val cleanup = Runnable {
            // Same handler as ImageReader callbacks: no callback can still read
            // an Image when the associated reader is closed here.
            slots.forEach { slot ->
                try { slot.reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
                try { slot.session?.stopRepeating() } catch (_: Exception) {}
                try { slot.session?.close() } catch (_: Exception) {}
                slot.session = null
                try { slot.reader?.close() } catch (_: Exception) {}
                slot.reader = null
                try { slot.device?.close() } catch (_: Exception) {}
                slot.device = null
                slot.sessionReady = false
                slot.pendingTimestamps.clear()
            }

            cameraThread?.quitSafely()
            cameraThread = null
            cameraHandler = null

            val counts = slots.joinToString(" | ") { "ID ${it.id}: ${it.frameCount} frames" }
            val sync = timestampSummary()
            appendReport("Stopped: $reason • $counts")
            appendReport("Timestamp synchronization: $sync")
            appendReport("Unpaired frames discarded • ID 0: $unmatchedId0 • ID 2: $unmatchedId2")

            mainHandler.post {
                cleaningUp = false
                setControlsRunning(false)
                stopButton.isEnabled = false
                if (updateStatus) statusText.text = "$reason • $counts • $sync"
                updateReportUi()
            }
        }

        if (handler != null && Looper.myLooper() != handler.looper) {
            if (!handler.post(cleanup)) cleanup.run()
        } else {
            cleanup.run()
        }
    }

    private fun setControlsRunning(active: Boolean) {
        standardButton.isEnabled = !active
        highResButton.isEnabled = !active
        stopButton.isEnabled = active && running
    }

    private fun appendReport(line: String) {
        synchronized(report) {
            report.append(line).append('\n')
        }
    }

    private fun updateReportUi() {
        val value = synchronized(report) { report.toString() }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            reportText.text = value
            copyButton.isEnabled = value.isNotBlank()
        } else {
            mainHandler.post {
                reportText.text = value
                copyButton.isEnabled = value.isNotBlank()
            }
        }
    }

    private fun copyReport() {
        val value = synchronized(report) { report.toString() }
        if (value.isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Independent Camera2 Lab", value))
        Toast.makeText(this, "Camera2 diagnostics copied", Toast.LENGTH_SHORT).show()
    }

    private fun errorText(error: Throwable): String =
        error.javaClass.simpleName + ": " + (error.message ?: "(no message)")

    private fun cameraErrorName(error: Int): String = when (error) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "ERROR_CAMERA_IN_USE"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "ERROR_MAX_CAMERAS_IN_USE"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "ERROR_CAMERA_DISABLED"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "ERROR_CAMERA_DEVICE"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "ERROR_CAMERA_SERVICE"
        else -> "UNKNOWN"
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST) {
            statusText.text = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                "Permission granted • tap Start again"
            } else {
                "Camera permission denied"
            }
        }
    }

    override fun onPause() {
        stopTest("Activity paused", false)
        super.onPause()
    }

    override fun onDestroy() {
        stopTest("Activity destroyed", false)
        super.onDestroy()
    }
}
