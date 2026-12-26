package dev.remagnad.pococameralab

import android.Manifest
import android.app.Activity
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
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Range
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
 * Tests independent Camera2 CameraDevice instances, not physical outputs routed
 * through OutputConfiguration.setPhysicalCameraId().
 *
 * Test A: public main ID 0 + probed ID 2 directly.
 * Test B: public main ID 0 + logical ID 4 requesting its 0.6x ultrawide route.
 *
 * Both CameraDevices are opened before either capture session is configured,
 * following CameraManager concurrent-camera ordering requirements.
 */
class ConcurrentCamera2LabActivity : ComponentActivity() {

    companion object {
        private const val PERMISSION_REQUEST = 2701
        private const val OPEN_TIMEOUT_MS = 20_000L
        private const val TARGET_WIDTH = 640
        private const val TARGET_HEIGHT = 480
    }

    private data class CameraSpec(
        val id: String,
        val label: String,
        val zoomRatio: Float? = null
    )

    private class CameraSlot(val spec: CameraSpec) {
        var characteristics: CameraCharacteristics? = null
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var reader: ImageReader? = null
        var frameCount: Int = 0
        var lastPreviewUpdateMs: Long = 0L
        var activePhysicalId: String? = null
        var sessionReady: Boolean = false
        val timestamps = ArrayDeque<Long>()
    }

    private lateinit var cameraManager: CameraManager
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var directButton: Button
    private lateinit var logicalButton: Button
    private lateinit var stopButton: Button
    private lateinit var copyButton: Button
    private lateinit var preview0: ImageView
    private lateinit var preview1: ImageView
    private lateinit var previewRow: View

    private val mainHandler = Handler(Looper.getMainLooper())
    private val report = StringBuilder()
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var slots: List<CameraSlot> = emptyList()
    private var running = false
    private var configuringSessions = false
    private var allSessionsStarted = false
    private var openTimeout: Runnable? = null
    private var lastTimestampDeltaMs = Double.NaN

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
            text = "Testa dois CameraDevice independentes. Primeiro tenta abrir o ID físico sondado 2 junto da principal 0. Depois tenta a principal 0 junto da câmera lógica 4 solicitando 0,6× (rota ultrawide). Não usa setPhysicalCameraId nem abre 4 + 5."
            textSize = 13f
            setPadding(16, 0, 16, 12)
        }

        directButton = Button(this).apply {
            text = "Test A • CameraDevice 0 + 2 (direto)"
            setOnClickListener {
                startPairTest(
                    "DIRECT PHYSICAL-ID PROBE",
                    listOf(
                        CameraSpec("0", "Main camera • ID 0"),
                        CameraSpec("2", "Probed ultrawide • ID 2")
                    )
                )
            }
        }
        logicalButton = Button(this).apply {
            text = "Test B • CameraDevice 0 + lógica 4 (0,6×)"
            setOnClickListener {
                startPairTest(
                    "MAIN + LOGICAL ULTRAWIDE ROUTE",
                    listOf(
                        CameraSpec("0", "Main camera • ID 0"),
                        CameraSpec("4", "Logical ID 4 • requested ultrawide", 0.6f)
                    )
                )
            }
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
        preview1 = makePreview()
        previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makePreviewColumn("CameraDevice A", preview0), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makePreviewColumn("CameraDevice B", preview1), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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
            addView(directButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(logicalButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
            addView(previewRow)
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
                textSize = 12f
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
                appendReport("Note: the HAL list excludes physical-only IDs that exist solely inside a logical camera.")
            } catch (e: Exception) {
                appendReport("getConcurrentCameraIds failed: ${errorText(e)}")
            }
        } else {
            appendReport("getConcurrentCameraIds requires API 30+.")
        }
        appendReport("Probed IDs 2/4 are exploratory and are not assumed to be public concurrent devices.")
        updateReportUi()
    }

    private fun startPairTest(name: String, specs: List<CameraSpec>) {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST)
            statusText.text = "Grant camera permission, then tap the test again."
            return
        }
        stopTest("Preparing $name", false)
        report.clear()
        slots = specs.map { CameraSlot(it) }
        running = true
        configuringSessions = false
        allSessionsStarted = false
        lastTimestampDeltaMs = Double.NaN
        preview0.setImageDrawable(null)
        preview1.setImageDrawable(null)

        appendReport("================================================")
        appendReport("TEST: $name")
        appendReport("Pair: ${specs.joinToString(" + ") { it.id }}")
        appendReport("Method: independent CameraDevice + independent CameraCaptureSession per ID.")
        appendReport("All requested CameraDevices will be opened before creating any capture session.")
        appendReport("No OutputConfiguration.setPhysicalCameraId is used.")
        appendReport("")

        try {
            slots.forEach { slot ->
                val c = cameraManager.getCameraCharacteristics(slot.spec.id)
                slot.characteristics = c
                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
                appendReport("ID ${slot.spec.id} characteristics: SUCCESS")
                appendReport("  in cameraIdList: ${slot.spec.id in cameraManager.cameraIdList}")
                appendReport("  physicalCameraIds: ${c.physicalCameraIds.sorted().joinToString().ifEmpty { "(none)" }}")
                appendReport("  YUV output sizes: ${sizes?.size ?: 0}")
                appendReport("  zoom range: ${c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}")
                if (slot.spec.zoomRatio != null) {
                    val range = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                        ?: throw IllegalStateException("ID ${slot.spec.id} has no CONTROL_ZOOM_RATIO_RANGE")
                    if (slot.spec.zoomRatio < range.lower || slot.spec.zoomRatio > range.upper) {
                        throw IllegalStateException("Requested zoom ${slot.spec.zoomRatio} is outside ID ${slot.spec.id} range $range")
                    }
                    appendReport("  requested zoom: ${slot.spec.zoomRatio}×")
                }
                if (sizes.isNullOrEmpty()) {
                    throw IllegalStateException("ID ${slot.spec.id} does not advertise YUV_420_888 output")
                }
            }
        } catch (e: Exception) {
            appendReport("PRECHECK FAILED: ${errorText(e)}")
            running = false
            statusText.text = "Precheck failed • ${errorText(e)}"
            updateReportUi()
            return
        }

        startCameraThread()
        val handler = cameraHandler ?: run {
            appendReport("Could not start camera handler thread.")
            running = false
            updateReportUi()
            return
        }

        openTimeout = Runnable {
            if (running && slots.any { it.device == null }) {
                appendReport("OPEN TIMEOUT: not all CameraDevices returned onOpened within ${OPEN_TIMEOUT_MS} ms.")
                appendReport("Opened IDs: ${slots.filter { it.device != null }.joinToString { it.spec.id }.ifEmpty { "(none)" }}")
                statusText.text = "Timeout opening both CameraDevices. See diagnostics."
                updateReportUi()
                stopTest("Open timeout", true)
            }
        }.also { mainHandler.postDelayed(it, OPEN_TIMEOUT_MS) }

        statusText.text = "Opening CameraDevice instances: ${specs.joinToString { it.id }}…"
        stopButton.isEnabled = true
        specs.forEach { spec ->
            try {
                appendReport("openCamera(${spec.id}): request submitted")
                cameraManager.openCamera(spec.id, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (!running) {
                            device.close()
                            return
                        }
                        val slot = slots.firstOrNull { it.spec.id == spec.id }
                        if (slot == null) {
                            device.close()
                            return
                        }
                        slot.device = device
                        appendReport("openCamera(${spec.id}): onOpened SUCCESS")
                        updateReportUi()
                        if (!configuringSessions && slots.all { it.device != null }) {
                            openTimeout?.let(mainHandler::removeCallbacks)
                            openTimeout = null
                            appendReport("ALL DEVICES OPEN: ${slots.joinToString { it.spec.id }}")
                            appendReport("Only now will independent sessions be configured.")
                            configureAllSessions()
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        appendReport("CameraDevice ${spec.id}: onDisconnected")
                        device.close()
                        failTest("CameraDevice ${spec.id} disconnected")
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        appendReport("CameraDevice ${spec.id}: onError $error (${cameraErrorName(error)})")
                        device.close()
                        failTest("CameraDevice ${spec.id} returned ${cameraErrorName(error)}")
                    }
                }, handler)
            } catch (e: Exception) {
                appendReport("openCamera(${spec.id}): EXCEPTION ${errorText(e)}")
                failTest("openCamera(${spec.id}) failed")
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

    private fun configureAllSessions() {
        if (!running || configuringSessions) return
        configuringSessions = true
        val handler = cameraHandler ?: return

        try {
            // Create all readers first; the HAL sees both CameraDevices already open.
            slots.forEach { slot ->
                val c = slot.characteristics ?: throw IllegalStateException("Missing characteristics for ${slot.spec.id}")
                val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?: throw IllegalStateException("No YUV output map for ID ${slot.spec.id}")
                val selectedSize = chooseYuvSize(sizes)
                val reader = ImageReader.newInstance(selectedSize.width, selectedSize.height, ImageFormat.YUV_420_888, 4)
                slot.reader = reader
                reader.setOnImageAvailableListener({ source ->
                    handleImage(slot, source)
                }, handler)
                appendReport("ID ${slot.spec.id} ImageReader: ${selectedSize.width}×${selectedSize.height}")
            }
        } catch (e: Exception) {
            appendReport("ImageReader setup failed: ${errorText(e)}")
            failTest("Could not create YUV readers")
            return
        }

        // All devices were opened before this loop. Each gets its own session.
        slots.forEach { slot ->
            try {
                val device = slot.device ?: throw IllegalStateException("ID ${slot.spec.id} is not open")
                val reader = slot.reader ?: throw IllegalStateException("ID ${slot.spec.id} has no ImageReader")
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
                                    slot.spec.zoomRatio?.let { zoom ->
                                        if (Build.VERSION.SDK_INT >= 30) {
                                            set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                                        }
                                    }
                                }.build()

                                session.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                                    override fun onCaptureCompleted(
                                        session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        result: TotalCaptureResult
                                    ) {
                                        val activeId = try {
                                            result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                                        } catch (_: Exception) {
                                            null
                                        }
                                        if (activeId != null && activeId != slot.activePhysicalId) {
                                            slot.activePhysicalId = activeId
                                            appendReport("ID ${slot.spec.id} active physical sensor: $activeId")
                                            mainHandler.post { updateReportUi() }
                                        }
                                    }

                                    override fun onCaptureFailed(
                                        session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        failure: CaptureFailure
                                    ) {
                                        appendReport("ID ${slot.spec.id} capture failed: frame=${failure.frameNumber}, reason=${failure.reason}")
                                        mainHandler.post { updateReportUi() }
                                    }
                                }, handler)

                                slot.sessionReady = true
                                appendReport("ID ${slot.spec.id} session CONFIGURED; repeating request started.")
                                if (slots.all { it.sessionReady } && !allSessionsStarted) {
                                    allSessionsStarted = true
                                    statusText.text = "Both sessions configured • waiting for frames…"
                                    appendReport("BOTH INDEPENDENT CAPTURE SESSIONS ARE STREAMING.")
                                    mainHandler.post { updateReportUi() }
                                }
                            } catch (e: Exception) {
                                appendReport("ID ${slot.spec.id} repeating request failed: ${errorText(e)}")
                                failTest("Could not start repeating request for ID ${slot.spec.id}")
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            session.close()
                            appendReport("ID ${slot.spec.id} session REJECTED by HAL (onConfigureFailed).")
                            failTest("HAL rejected session for ID ${slot.spec.id}")
                        }
                    },
                    handler
                )
                appendReport("ID ${slot.spec.id}: createCaptureSession submitted")
            } catch (e: Exception) {
                appendReport("ID ${slot.spec.id} createCaptureSession exception: ${errorText(e)}")
                failTest("Could not configure session for ID ${slot.spec.id}")
            }
        }
        updateReportUi()
    }

    private fun chooseYuvSize(sizes: Array<Size>): Size {
        return sizes
            .filter { it.width <= 1280 && it.height <= 960 }
            .minByOrNull {
                abs(it.width - TARGET_WIDTH) + abs(it.height - TARGET_HEIGHT)
            }
            ?: sizes.minByOrNull {
                abs(it.width - TARGET_WIDTH) + abs(it.height - TARGET_HEIGHT)
            }
            ?: throw IllegalStateException("No usable YUV sizes")
    }

    private fun handleImage(slot: CameraSlot, source: ImageReader) {
        var image: Image? = null
        try {
            image = source.acquireLatestImage() ?: return
            slot.frameCount++
            slot.timestamps.addLast(image.timestamp)
            while (slot.timestamps.size > 30) slot.timestamps.removeFirst()

            val now = SystemClock.elapsedRealtime()
            var bitmap: Bitmap? = null
            if (now - slot.lastPreviewUpdateMs >= 350L) {
                slot.lastPreviewUpdateMs = now
                bitmap = yuvToBitmap(image)
            }

            if (slots.size == 2) {
                val other = slots.firstOrNull { it !== slot }
                if (other != null && other.timestamps.isNotEmpty()) {
                    val nearest = other.timestamps.minOf { abs(it - image.timestamp) }
                    lastTimestampDeltaMs = nearest / 1_000_000.0
                }
            }

            if (slot.frameCount == 1 || slot.frameCount % 30 == 0) {
                appendReport("ID ${slot.spec.id} delivered frame ${slot.frameCount} • ${image.width}×${image.height} • ts=${image.timestamp}")
            }

            mainHandler.post {
                val index = slots.indexOf(slot)
                if (bitmap != null) {
                    if (index == 0) preview0.setImageBitmap(bitmap) else if (index == 1) preview1.setImageBitmap(bitmap)
                }
                if (slots.size == 2 && slots.all { it.frameCount > 0 }) {
                    val counts = slots.joinToString(" | ") { "ID ${it.spec.id}: ${it.frameCount} frames" }
                    val delta = if (lastTimestampDeltaMs.isNaN()) "pending" else String.format(Locale.US, "%.3f ms", lastTimestampDeltaMs)
                    statusText.text = "BOTH STREAMS DELIVERING • $counts • nearest timestamp Δ $delta"
                } else {
                    statusText.text = "Receiving ID ${slot.spec.id}: ${slot.frameCount} frames"
                }
                if (slot.frameCount == 1 || slot.frameCount % 30 == 0) updateReportUi()
            }
        } catch (e: Exception) {
            appendReport("ImageReader ID ${slot.spec.id} error: ${errorText(e)}")
            mainHandler.post { updateReportUi() }
        } finally {
            image?.close()
        }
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
                for (col in 0 until width) {
                    nv21[out++] = yBuffer.get(rowStart + col)
                }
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
        if (!running && cameraThread == null && slots.all { it.device == null && it.reader == null }) {
            if (updateStatus) statusText.text = reason
            return
        }
        running = false
        openTimeout?.let(mainHandler::removeCallbacks)
        openTimeout = null

        slots.forEach { slot ->
            try { slot.session?.stopRepeating() } catch (_: Exception) {}
            try { slot.session?.abortCaptures() } catch (_: Exception) {}
            try { slot.session?.close() } catch (_: Exception) {}
            slot.session = null
            try { slot.reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
            try { slot.reader?.close() } catch (_: Exception) {}
            slot.reader = null
            try { slot.device?.close() } catch (_: Exception) {}
            slot.device = null
        }

        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        stopButton.isEnabled = false

        val counts = slots.joinToString(" | ") { "ID ${it.spec.id}: ${it.frameCount} frames" }
        if (updateStatus) {
            statusText.text = "$reason • $counts"
            appendReport("Stopped: $reason • $counts")
            if (lastTimestampDeltaMs.isNaN()) {
                appendReport("Cross-stream timestamp delta: unavailable")
            } else {
                appendReport("Last nearest cross-stream timestamp delta: ${String.format(Locale.US, "%.4f", lastTimestampDeltaMs)} ms")
            }
        }
        updateReportUi()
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
                "Permission granted • tap the test again"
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
