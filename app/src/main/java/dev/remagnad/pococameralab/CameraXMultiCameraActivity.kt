package dev.remagnad.pococameralab

import android.Manifest
import android.app.Activity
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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.ExperimentalCameraFilter
import androidx.annotation.OptIn
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.ByteArrayOutputStream
import java.util.Locale

@OptIn(ExperimentalCamera2Interop::class, ExperimentalCameraFilter::class)
/**
 * CameraX physical-camera experiment plus a separate Camera2 experiment that
 * opens the two hidden logical IDs (4 and 5) as independent CameraDevices.
 *
 * The hidden-ID test is intentionally separate from the old physical
 * OutputConfiguration test: it asks the HAL a different question.
 */
class CameraXMultiCameraActivity : Activity(), LifecycleOwner {

    companion object {
        private const val PERMISSION_REQUEST = 2601
        private val LOGICAL_DEVICE_IDS = listOf("4", "5")
        private val PHYSICAL_IDS = setOf("0", "2")
    }

    private lateinit var lifecycleRegistry: LifecycleRegistry
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    private lateinit var cameraManager: CameraManager
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var cameraXButton: Button
    private lateinit var logicalButton: Button
    private lateinit var stopButton: Button
    private lateinit var copyButton: Button
    private lateinit var cameraXPreview0: PreviewView
    private lateinit var cameraXPreview2: PreviewView
    private lateinit var logicalImage0: ImageView
    private lateinit var logicalImage2: ImageView
    private lateinit var cameraXRow: View
    private lateinit var logicalRow: View

    private val mainHandler = Handler(Looper.getMainLooper())
    private val report = StringBuilder()
    private var processCameraProvider: ProcessCameraProvider? = null
    private var cameraXLogicalCandidate: String? = null
    private var cameraXConcurrent: ConcurrentCamera? = null

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private val logicalDevices = linkedMapOf<String, CameraDevice>()
    private val logicalSessions = linkedMapOf<String, CameraCaptureSession>()
    private val logicalReaders = linkedMapOf<String, ImageReader>()
    private val frameCounts = mutableMapOf("4" to 0, "5" to 0)
    private val activePhysicalIds = mutableMapOf<String, String>()
    private val lastPreviewUpdateMs = mutableMapOf("4" to 0L, "5" to 0L)
    private var logicalTestRunning = false
    private var logicalSessionsConfigured = 0
    private var distinctSensorPairReported = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleRegistry = LifecycleRegistry(this)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        buildUi()

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            inspectCameraXInventory()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST)
        }
    }

    private fun buildUi() {
        val title = TextView(this).apply {
            text = "CAMERAX + DUAL LOGICAL CAMERA LAB"
            textSize = 19f
            setTextColor(Color.BLACK)
            setPadding(16, 18, 16, 8)
        }
        val description = TextView(this).apply {
            text = "Dois experimentos independentes: CameraX com dois seletores físicos (quando a câmera lógica estiver visível no provider) e dois CameraDevice lógicos 4 + 5 abertos ao mesmo tempo. O segundo teste usa uma saída lógica por dispositivo e zoom para pedir sensores diferentes."
            textSize = 13f
            setPadding(16, 0, 16, 12)
        }

        cameraXButton = Button(this).apply {
            text = "Try CameraX physical 0 + 2"
            isEnabled = false
            setOnClickListener { startCameraXPhysicalTest() }
        }
        logicalButton = Button(this).apply {
            text = "Try logical devices 4 + 5 together"
            isEnabled = false
            setOnClickListener { startDualLogicalDeviceTest() }
        }
        stopButton = Button(this).apply {
            text = "Stop"
            isEnabled = false
            setOnClickListener { stopActiveTest("Stopped by user") }
        }
        copyButton = Button(this).apply {
            text = "Copy diagnostics"
            isEnabled = false
            setOnClickListener { copyReport() }
        }

        cameraXPreview0 = PreviewView(this).apply {
            setBackgroundColor(Color.rgb(24, 24, 24))
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
        cameraXPreview2 = PreviewView(this).apply {
            setBackgroundColor(Color.rgb(24, 24, 24))
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
        logicalImage0 = streamImage()
        logicalImage2 = streamImage()

        cameraXRow = makeImageRow("CameraX • physical ID 0", cameraXPreview0, "CameraX • physical ID 2", cameraXPreview2)
        logicalRow = makeImageRow("Logical ID 4 • requested main (1×)", logicalImage0, "Logical ID 5 • requested ultrawide (<1×)", logicalImage2)
        cameraXRow.visibility = View.GONE
        logicalRow.visibility = View.GONE

        statusText = TextView(this).apply {
            text = "Inspecting CameraX camera provider…"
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
            addView(cameraXButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(logicalButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(LinearLayout(this@CameraXMultiCameraActivity).apply {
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
            addView(cameraXRow)
            addView(logicalRow)
            addView(reportText)
        }
        setContentView(ScrollView(this).apply { addView(content) })
    }

    private fun streamImage() = ImageView(this).apply {
        setBackgroundColor(Color.rgb(24, 24, 24))
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        minimumHeight = dp(150)
    }

    private fun makeImageRow(
        title0: String,
        view0: View,
        title2: String,
        view2: View
    ): View {
        val col0 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@CameraXMultiCameraActivity).apply {
                text = title0
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(2, 8, 2, 4)
            })
            addView(view0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)))
        }
        val col2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@CameraXMultiCameraActivity).apply {
                text = title2
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(2, 8, 2, 4)
            })
            addView(view2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(col0, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(col2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun inspectCameraXInventory() {
        appendReport("================================================")
        appendReport("CAMERAX PROVIDER INVENTORY")
        appendReport("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendReport("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendReport("CameraManager.cameraIdList: ${cameraManager.cameraIdList.joinToString()}")
        appendReport("CameraX artifact target: androidx.camera 1.6.2")
        updateReportUi()

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                processCameraProvider = provider
                val infos = provider.availableCameraInfos
                val visibleIds = infos.mapNotNull { info ->
                    try {
                        Camera2CameraInfo.from(info).cameraId
                    } catch (_: Exception) {
                        null
                    }
                }.distinct().sorted()
                val concurrentCombos = provider.availableConcurrentCameraInfos.map { combo ->
                    combo.mapNotNull { info ->
                        try {
                            Camera2CameraInfo.from(info).cameraId
                        } catch (_: Exception) {
                            null
                        }
                    }.joinToString(" + ")
                }

                appendReport("CameraX availableCameraInfos IDs: ${visibleIds.joinToString().ifEmpty { "(none)" }}")
                appendReport("CameraX concurrent top-level combinations: ${concurrentCombos.joinToString(" | ").ifEmpty { "(none)" }}")
                val candidates = visibleIds.filter { id ->
                    try {
                        val c = cameraManager.getCameraCharacteristics(id)
                        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                        caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) &&
                            c.physicalCameraIds.containsAll(PHYSICAL_IDS)
                    } catch (_: Exception) {
                        false
                    }
                }
                cameraXLogicalCandidate = candidates.firstOrNull()
                appendReport("CameraX-visible logical cameras exposing physical 0 + 2: ${candidates.joinToString().ifEmpty { "(none)" }}")

                val probedButHidden = LOGICAL_DEVICE_IDS.filter { it !in visibleIds }
                appendReport("Known probed logical IDs missing from CameraX provider: ${probedButHidden.joinToString().ifEmpty { "(none)" }}")
                if (cameraXLogicalCandidate == null) {
                    appendReport("CameraX physical test is unavailable: the provider has no CameraInfo for a logical camera that owns physical IDs 0 and 2.")
                    appendReport("This is a discovery boundary, not yet a sensor-concurrency result. The Camera2 dual-logical test below still probes IDs 4 + 5.")
                    statusText.text = "CameraX provider does not expose logical 4/5 with physical IDs 0 + 2. Use the separate logical-device experiment."
                    cameraXButton.isEnabled = false
                } else {
                    appendReport("CameraX candidate logical ID: ${cameraXLogicalCandidate}")
                    statusText.text = "CameraX found logical camera ${cameraXLogicalCandidate}; physical selector test is available."
                    cameraXButton.isEnabled = true
                }
                logicalButton.isEnabled = true
                updateReportUi()
            } catch (e: Exception) {
                appendReport("CameraX initialization failed: ${errorText(e)}")
                statusText.text = "CameraX initialization failed; Camera2 logical-device test remains available."
                logicalButton.isEnabled = true
                updateReportUi()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun selectorForPhysical(logicalId: String, physicalId: String): CameraSelector {
        val exactLogicalCameraFilter = CameraFilter { cameraInfos ->
            cameraInfos.filter { info ->
                try {
                    Camera2CameraInfo.from(info).cameraId == logicalId
                } catch (_: Exception) {
                    false
                }
            }
        }
        return CameraSelector.Builder()
            .addCameraFilter(exactLogicalCameraFilter)
            .setPhysicalCameraId(physicalId)
            .build()
    }

    private fun startCameraXPhysicalTest() {
        val provider = processCameraProvider
        val logicalId = cameraXLogicalCandidate
        if (provider == null || logicalId == null) {
            appendReport("CameraX test skipped: no CameraX-visible logical camera for physical IDs 0 + 2.")
            updateReportUi()
            return
        }

        stopActiveTest("Preparing CameraX physical streams", updateStatus = false)
        showCameraXViews()
        appendReport("================================================")
        appendReport("CAMERAX PHYSICAL CONCURRENT TEST")
        appendReport("Logical CameraInfo ID: ${logicalId}")
        appendReport("Physical selectors: 0 + 2")
        appendReport("UseCase: one Preview (PRIVATE stream) per physical camera.")
        appendReport("The selectors are anchored to the exact logical CameraInfo, not to the default back camera.")
        updateReportUi()

        try {
            val preview0 = Preview.Builder().build().also {
                it.setSurfaceProvider(cameraXPreview0.surfaceProvider)
            }
            val preview2 = Preview.Builder().build().also {
                it.setSurfaceProvider(cameraXPreview2.surfaceProvider)
            }
            val selector0 = selectorForPhysical(logicalId, "0")
            val selector2 = selectorForPhysical(logicalId, "2")
            val config0 = ConcurrentCamera.SingleCameraConfig(
                selector0,
                UseCaseGroup.Builder().addUseCase(preview0).build(),
                this
            )
            val config2 = ConcurrentCamera.SingleCameraConfig(
                selector2,
                UseCaseGroup.Builder().addUseCase(preview2).build(),
                this
            )
            cameraXConcurrent = provider.bindToLifecycle(listOf(config0, config2))
            appendReport("CameraX bindToLifecycle returned ${cameraXConcurrent?.cameras?.size ?: 0} camera(s).")
            appendReport("CameraX accepted both physical Preview use cases. Waiting for visible frames on the device.")
            statusText.text = "CameraX bound physical 0 + 2. Check whether both preview panels show live images."
            stopButton.isEnabled = true
            updateReportUi()
        } catch (e: Exception) {
            appendReport("CameraX physical binding failed: ${errorText(e)}")
            statusText.text = "CameraX could not bind physical 0 + 2: ${e.javaClass.simpleName}"
            cameraXButton.isEnabled = cameraXLogicalCandidate != null
            logicalButton.isEnabled = true
            updateReportUi()
        }
    }

    private fun showCameraXViews() {
        logicalRow.visibility = View.GONE
        cameraXRow.visibility = View.VISIBLE
    }

    private fun showLogicalViews() {
        cameraXRow.visibility = View.GONE
        logicalRow.visibility = View.VISIBLE
        logicalImage0.setImageDrawable(null)
        logicalImage2.setImageDrawable(null)
    }

    private fun startDualLogicalDeviceTest() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), PERMISSION_REQUEST)
            return
        }

        stopActiveTest("Preparing two logical Camera2 devices", updateStatus = false)
        showLogicalViews()
        logicalTestRunning = true
        logicalSessionsConfigured = 0
        distinctSensorPairReported = false
        frameCounts["4"] = 0
        frameCounts["5"] = 0
        activePhysicalIds.clear()
        lastPreviewUpdateMs["4"] = 0L
        lastPreviewUpdateMs["5"] = 0L

        appendReport("================================================")
        appendReport("TWO INDEPENDENT LOGICAL CAMERAS TEST")
        appendReport("Opening CameraDevice 4 and CameraDevice 5 concurrently.")
        appendReport("ID 4 request: zoom 1.0× (expected main route).")
        appendReport("ID 5 request: minimum advertised zoom below 1× (expected ultrawide route).")
        appendReport("Each logical device gets its own YUV ImageReader and CaptureSession.")
        appendReport("This is deliberately different from two physical OutputConfigurations in one session.")
        updateReportUi()
        statusText.text = "Opening logical CameraDevice 4 + 5…"

        val thread = HandlerThread("DualLogicalCameraTest").apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler

        try {
            for (id in LOGICAL_DEVICE_IDS) {
                val characteristics = cameraManager.getCameraCharacteristics(id)
                val physical = characteristics.physicalCameraIds
                appendReport("Logical ID ${id} physicalCameraIds: ${physical.sorted().joinToString()}")
                if (!physical.containsAll(PHYSICAL_IDS)) {
                    throw IllegalStateException("Logical ID ${id} does not expose physical 0 + 2")
                }
                val zoomRange = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                appendReport("Logical ID ${id} zoom ratio range: ${zoomRange}")
                if (Build.VERSION.SDK_INT >= 30 && (zoomRange == null || zoomRange.lower >= 1.0f)) {
                    throw IllegalStateException("Logical ID ${id} does not advertise zoom below 1×")
                }
            }

            handler.postDelayed({
                if (logicalTestRunning) {
                    appendReport("TIMEOUT: 15 seconds elapsed. ID 4 frames=${frameCounts["4"]}, ID 5 frames=${frameCounts["5"]}.")
                    statusText.text = "Timeout waiting for both logical streams. See diagnostics."
                    updateReportUi()
                }
            }, 15_000L)

            LOGICAL_DEVICE_IDS.forEach { id ->
                cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (!logicalTestRunning) {
                            device.close()
                            return
                        }
                        logicalDevices[id] = device
                        appendReport("openCamera(${id}): SUCCESS")
                        if (logicalDevices.keys.containsAll(LOGICAL_DEVICE_IDS)) {
                            appendReport("Both logical CameraDevice instances opened. Configuring independent sessions.")
                            try {
                                configureLogicalDevice("4")
                                configureLogicalDevice("5")
                            } catch (e: Exception) {
                                appendReport("Logical session setup threw: ${errorText(e)}")
                                failLogicalTest("Could not configure both logical camera sessions")
                            }
                        }
                        updateReportUi()
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        appendReport("CameraDevice ${id} disconnected.")
                        device.close()
                        logicalDevices.remove(id)
                        failLogicalTest("CameraDevice ${id} disconnected")
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        appendReport("CameraDevice ${id} onError: ${error} (${cameraErrorName(error)})")
                        device.close()
                        logicalDevices.remove(id)
                        failLogicalTest("CameraDevice ${id} failed with error ${error}")
                    }
                }, handler)
            }
        } catch (e: Exception) {
            appendReport("Dual logical setup failed: ${errorText(e)}")
            failLogicalTest("Could not prepare logical IDs 4 + 5")
        }
    }

    private fun configureLogicalDevice(id: String) {
        val device = logicalDevices[id] ?: return
        val handler = cameraHandler ?: return
        val characteristics = cameraManager.getCameraCharacteristics(id)
        val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)
            ?: throw IllegalStateException("Logical ID ${id} does not advertise YUV output")
        val size = sizes.minByOrNull {
            kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480)
        } ?: throw IllegalStateException("Logical ID ${id} has no YUV size")

        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
        logicalReaders[id] = reader
        reader.setOnImageAvailableListener({ source ->
            var image: Image? = null
            try {
                image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                processLogicalImage(id, image)
            } catch (e: Exception) {
                appendReport("ImageReader ${id} error: ${errorText(e)}")
                mainHandler.post { updateReportUi() }
            } finally {
                image?.close()
            }
        }, handler)

        appendReport("Logical ID ${id} YUV output: ${size.width}×${size.height}")
        device.createCaptureSession(
            listOf(reader.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!logicalTestRunning) {
                        session.close()
                        return
                    }
                    logicalSessions[id] = session
                    logicalSessionsConfigured++
                    try {
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                            if (afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) {
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            if (Build.VERSION.SDK_INT >= 30) {
                                val range = characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                                val requestedZoom = if (id == "4") {
                                    1.0f
                                } else {
                                    range?.lower ?: 1.0f
                                }
                                set(CaptureRequest.CONTROL_ZOOM_RATIO, requestedZoom)
                                appendReport("Logical ID ${id} requested zoom: ${String.format(Locale.US, "%.3f", requestedZoom)}×")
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
                                if (activeId != null && activePhysicalIds[id] != activeId) {
                                    activePhysicalIds[id] = activeId
                                    appendReport("Logical ID ${id} active physical sensor: ${activeId}")
                                    evaluateActiveSensors()
                                    mainHandler.post { updateReportUi() }
                                }
                            }

                            override fun onCaptureFailed(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                failure: CaptureFailure
                            ) {
                                appendReport("Logical ID ${id} capture failed: frame=${failure.frameNumber} reason=${failure.reason}")
                                mainHandler.post { updateReportUi() }
                            }
                        }, handler)

                        appendReport("Logical ID ${id} session configured; repeating request started.")
                        if (logicalSessionsConfigured == 2) {
                            statusText.text = "Two logical sessions configured. Waiting for frames from both cameras…"
                            stopButton.isEnabled = true
                        }
                        updateReportUi()
                    } catch (e: Exception) {
                        appendReport("Logical ID ${id} repeating request failed: ${errorText(e)}")
                        failLogicalTest("Could not start logical ID ${id}")
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    session.close()
                    appendReport("Logical ID ${id} session configuration rejected by HAL.")
                    failLogicalTest("HAL rejected logical ID ${id} session")
                }
            },
            handler
        )
    }

    private fun evaluateActiveSensors() {
        val id4 = activePhysicalIds["4"]
        val id5 = activePhysicalIds["5"]
        if (id4 != null && id5 != null && !distinctSensorPairReported) {
            if (id4 != id5) {
                distinctSensorPairReported = true
                appendReport("SUCCESS CANDIDATE: logical ID 4 routes to physical ${id4}, while logical ID 5 routes to physical ${id5}.")
                appendReport("The two metadata routes are distinct. Image frame counters must also be non-zero to prove simultaneous buffer delivery.")
                mainHandler.post {
                    statusText.text = "Distinct active sensors reported: 4→${id4}, 5→${id5}. Checking both frame streams."
                }
            } else {
                appendReport("Both logical devices currently report the same active sensor (${id4}).")
            }
        }
    }

    private fun processLogicalImage(id: String, image: Image) {
        val count = (frameCounts[id] ?: 0) + 1
        frameCounts[id] = count
        var bitmap: Bitmap? = null
        val now = SystemClock.elapsedRealtime()
        val last = lastPreviewUpdateMs[id] ?: 0L
        if (now - last >= 450L) {
            lastPreviewUpdateMs[id] = now
            bitmap = yuvToBitmap(image)
        }
        if (count == 1 || count % 30 == 0) {
            appendReport("Logical ID ${id} delivered frame ${count} • ${image.width}×${image.height} • ts=${image.timestamp}")
        }
        mainHandler.post {
            if (bitmap != null) {
                if (id == "4") logicalImage0.setImageBitmap(bitmap) else logicalImage2.setImageBitmap(bitmap)
            }
            if ((frameCounts["4"] ?: 0) > 0 && (frameCounts["5"] ?: 0) > 0) {
                statusText.text = "Frames from both logical devices • ID 4: ${frameCounts["4"]} • ID 5: ${frameCounts["5"]}"
            }
            updateReportUi()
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

    private fun failLogicalTest(reason: String) {
        if (!logicalTestRunning) return
        logicalTestRunning = false
        appendReport("DUAL LOGICAL TEST FAILED: ${reason}")
        val handler = cameraHandler
        handler?.post {
            closeLogicalResources()
            mainHandler.post {
                statusText.text = reason
                stopButton.isEnabled = false
                updateReportUi()
            }
        } ?: run {
            closeLogicalResources()
            statusText.text = reason
            stopButton.isEnabled = false
            updateReportUi()
        }
    }

    private fun closeLogicalResources() {
        logicalSessions.values.forEach {
            try { it.stopRepeating() } catch (_: Exception) {}
            try { it.close() } catch (_: Exception) {}
        }
        logicalSessions.clear()
        logicalReaders.values.forEach {
            try { it.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
            try { it.close() } catch (_: Exception) {}
        }
        logicalReaders.clear()
        logicalDevices.values.forEach { try { it.close() } catch (_: Exception) {} }
        logicalDevices.clear()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
    }

    private fun stopActiveTest(reason: String, updateStatus: Boolean = true) {
        logicalTestRunning = false
        try { processCameraProvider?.unbindAll() } catch (_: Exception) {}
        cameraXConcurrent = null
        closeLogicalResources()
        if (updateStatus) {
            statusText.text = reason
        }
        stopButton.isEnabled = false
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
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CameraX Multi-Camera Lab", value))
        android.widget.Toast.makeText(this, "Diagnostics copied", android.widget.Toast.LENGTH_SHORT).show()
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
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            inspectCameraXInventory()
        } else if (requestCode == PERMISSION_REQUEST) {
            statusText.text = "Camera permission denied."
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    override fun onResume() {
        super.onResume()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onPause() {
        stopActiveTest("Activity paused")
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        super.onPause()
    }

    override fun onStop() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onStop()
    }

    override fun onDestroy() {
        stopActiveTest("Activity destroyed", updateStatus = false)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }
}
