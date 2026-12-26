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
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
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
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.abs

/**
 * Physical multi-camera diagnostic for logical camera IDs 4/5 on the target POCO.
 *
 * Opens ONE logical CameraDevice and routes two YUV ImageReader outputs to
 * physical cameras 0 and 2 using OutputConfiguration.setPhysicalCameraId().
 * It does not attempt image fusion or alter vendor/system camera settings.
 */
class MultiCameraLabActivity : Activity() {

    private data class PhysicalStream(
        val id: String,
        val characteristics: CameraCharacteristics,
        val size: Size,
        val reader: ImageReader,
        val output: OutputConfiguration
    )

    private lateinit var cameraManager: CameraManager
    private lateinit var logicalSpinner: Spinner
    private lateinit var modeSpinner: Spinner
    private lateinit var resolutionSpinner: Spinner
    private var resolutionChoices: List<Size?> = listOf(null)
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var copyButton: Button
    private lateinit var statusText: TextView
    private lateinit var reportText: TextView
    private lateinit var image0: ImageView
    private lateinit var image2: ImageView
    private lateinit var label0: TextView
    private lateinit var label2: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private val streams = linkedMapOf<String, PhysicalStream>()

    private var logicalIds: List<String> = emptyList()
    private var selectedLogicalId: String? = null
    private var activePhysicalIds: List<String> = listOf("0")
    private var useLogicalZoomStream = false
    private var logicalZoomRatio = 1.0f
    private var currentSyncLabel = "unknown"
    private var running = false
    private var opening = false
    private var sessionReady = false
    private var resultCount = 0
    private var lastPhysicalResultKeys = ""
    private var lastUiUpdateNs = mutableMapOf("0" to 0L, "2" to 0L)
    private var receivedCounts = mutableMapOf("0" to 0, "2" to 0)
    private var firstReceivedNs = mutableMapOf("0" to 0L, "2" to 0L)
    private var lastReceivedNs = mutableMapOf("0" to 0L, "2" to 0L)
    private val recentTimestamps = mutableMapOf(
        "0" to ArrayDeque<Long>(),
        "2" to ArrayDeque<Long>()
    )
    private val timestampDeltasMs = ArrayDeque<Double>()
    private val report = StringBuilder()
    private val permissionRequest = 2401
    private var lastReportUiNs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        buildUi()

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            discoverLogicalCameras()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), permissionRequest)
        }
    }

    private fun buildUi() {
        val title = TextView(this).apply {
            text = "MULTI-CAMERA LAB\nSelectable physical streams"
            textSize = 20f
            setTextColor(Color.BLACK)
            setPadding(16, 16, 16, 8)
        }
        val description = TextView(this).apply {
            text = "Selecione o sensor físico 0, o 2 ou ambos. O teste abre uma única câmera lógica e tenta receber os fluxos YUV diretamente dos sensores selecionados. Os quadros exibidos são os buffers reais recebidos."
            textSize = 13f
            setPadding(16, 0, 16, 12)
        }

        modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MultiCameraLabActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    "Physical camera 0 only",
                    "Physical camera 2 only",
                    "Physical cameras 0 + 2",
                    "Logical stream • zoom below 1× (ultrawide route)"
                )
            )
            setSelection(0, false)
        }
        resolutionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MultiCameraLabActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Auto • closest to 640×360")
            )
        }
        modeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (logicalIds.isNotEmpty()) updateResolutionOptions()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        logicalSpinner = Spinner(this)
        startButton = Button(this).apply {
            text = "Start selected stream(s)"
            isEnabled = false
            setOnClickListener { startSelectedStreams() }
        }
        stopButton = Button(this).apply {
            text = "Stop"
            isEnabled = false
            setOnClickListener { stopDualStreams("Stopped by user", keepReport = true) }
        }
        copyButton = Button(this).apply {
            text = "Copy diagnostics"
            isEnabled = false
            setOnClickListener { copyReport() }
        }

        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(startButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
            addView(stopButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f))
            addView(copyButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        label0 = streamLabel("Physical camera 0")
        label2 = streamLabel("Physical camera 2")
        image0 = streamImage()
        image2 = streamImage()

        val imageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makeImageColumn(label0, image0), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeImageColumn(label2, image2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        statusText = TextView(this).apply {
            text = "Discovering logical cameras…"
            textSize = 14f
            setPadding(16, 10, 16, 10)
        }
        reportText = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(16, 8, 16, 24)
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(description)
            addView(TextView(this@MultiCameraLabActivity).apply {
                text = "Physical stream mode"
                textSize = 13f
                setPadding(16, 8, 16, 0)
            })
            addView(modeSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@MultiCameraLabActivity).apply {
                text = "YUV output resolution"
                textSize = 13f
                setPadding(16, 8, 16, 0)
            })
            addView(resolutionSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@MultiCameraLabActivity).apply {
                text = "Logical multi-camera session"
                textSize = 13f
                setPadding(16, 8, 16, 0)
            })
            addView(logicalSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(controlRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(statusText)
            addView(imageRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(reportText)
        }
        setContentView(ScrollView(this).apply { addView(content) })

        logicalSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!running && position in logicalIds.indices) {
                    selectedLogicalId = logicalIds[position]
                    updateResolutionOptions()
                    showLogicalSummary(selectedLogicalId!!)
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private fun streamLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setPadding(4, 8, 4, 4)
    }

    private fun streamImage() = ImageView(this).apply {
        setBackgroundColor(Color.rgb(24, 24, 24))
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
        contentDescription = "Physical camera stream"
        minimumHeight = dp(150)
        setImageDrawable(null)
    }

    private fun makeImageColumn(label: TextView, image: ImageView): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            addView(label)
            addView(image, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(170)
            ))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun discoverLogicalCameras() {
        val candidates = (cameraManager.cameraIdList.toList() + (0..8).map { it.toString() }).distinct()
        val found = candidates.filter { id ->
            try {
                val c = cameraManager.getCameraCharacteristics(id)
                val isLogical = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
                isLogical && c.physicalCameraIds.containsAll(listOf("0", "2"))
            } catch (_: Exception) {
                false
            }
        }
        logicalIds = found
        logicalSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            found.map { "Logical ID " + it + " • physical 0 + 2" }
        )

        if (found.isEmpty()) {
            statusText.text = "No logical camera exposing physical IDs 0 and 2 was found."
            appendReport("Discovery: no candidate logical camera exposes both physical IDs 0 and 2.")
            startButton.isEnabled = false
            updateReportUi()
            return
        }

        selectedLogicalId = found.firstOrNull { it == "4" } ?: found.first()
        logicalSpinner.setSelection(found.indexOf(selectedLogicalId), false)
        startButton.isEnabled = true
        updateResolutionOptions()
        showLogicalSummary(selectedLogicalId!!)
    }

    private fun showLogicalSummary(logicalId: String) {
        try {
            val c = cameraManager.getCameraCharacteristics(logicalId)
            val sync = c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE)
            currentSyncLabel = when (sync) {
                CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED -> "CALIBRATED"
                CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_APPROXIMATE -> "APPROXIMATE"
                else -> "UNKNOWN(" + sync + ")"
            }
            statusText.text = "Ready • logical " + logicalId + " • sync " + currentSyncLabel +
                " • physical IDs " + c.physicalCameraIds.sorted().joinToString()
        } catch (e: Exception) {
            statusText.text = "Could not inspect logical camera " + logicalId + ": " + errorText(e)
        }
    }

    private fun updateResolutionOptions() {
        val logicalRoute = modeSpinner.selectedItemPosition == 3
        val physicalIds = when (modeSpinner.selectedItemPosition) {
            0 -> listOf("0")
            1 -> listOf("2")
            2 -> listOf("0", "2")
            else -> emptyList()
        }
        try {
            val sizeSets = if (logicalRoute) {
                val logicalId = selectedLogicalId ?: return
                val sizes = cameraManager.getCameraCharacteristics(logicalId)
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.toSet() ?: emptySet()
                listOf(sizes)
            } else {
                physicalIds.map { id ->
                    cameraManager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        ?.getOutputSizes(ImageFormat.YUV_420_888)
                        ?.toSet() ?: emptySet()
                }
            }
            val common = if (sizeSets.isEmpty()) emptySet() else sizeSets.drop(1)
                .fold(sizeSets.first()) { acc, sizes -> acc.intersect(sizes) }
            val sorted = common.sortedWith(compareBy<Size> { it.width.toLong() * it.height.toLong() }.thenBy { it.width })
            resolutionChoices = listOf(null) + sorted
            val labels = listOf("Auto • closest to 640×360") + sorted.map { "${it.width}×${it.height}" }
            resolutionSpinner.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            resolutionSpinner.setSelection(0, false)
        } catch (e: Exception) {
            resolutionChoices = listOf(null)
            resolutionSpinner.adapter = ArrayAdapter(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Auto • closest to 640×360")
            )
            appendReport("Resolution discovery failed: " + errorText(e))
        }
    }

    private fun startCameraThread() {
        if (cameraThread != null) return
        val thread = HandlerThread("MultiCameraLabCamera").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
    }

    private fun startSelectedStreams() {
        if (running || opening) return
        useLogicalZoomStream = modeSpinner.selectedItemPosition == 3
        activePhysicalIds = when (modeSpinner.selectedItemPosition) {
            0 -> listOf("0")
            1 -> listOf("2")
            2 -> listOf("0", "2")
            else -> emptyList()
        }
        val logicalId = selectedLogicalId ?: return
        val logical = try {
            cameraManager.getCameraCharacteristics(logicalId)
        } catch (e: Exception) {
            appendReport("Logical characteristics failed: " + errorText(e))
            updateReportUi()
            return
        }

        if (!useLogicalZoomStream && !logical.physicalCameraIds.containsAll(activePhysicalIds)) {
            appendReport("Logical camera " + logicalId + " does not expose all selected physical IDs: " + activePhysicalIds.joinToString())
            updateReportUi()
            return
        }

        clearMeasurements()
        appendReport("================================================")
        appendReport("MULTI-CAMERA PHYSICAL STREAM TEST")
        appendReport("Device: " + Build.MANUFACTURER + " " + Build.MODEL)
        appendReport("Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
        appendReport("Logical camera: " + logicalId)
        appendReport("Available physical IDs: " + logical.physicalCameraIds.sorted().joinToString())
        appendReport("Selected physical IDs: " + if (useLogicalZoomStream) "(logical output; no physical ID routing)" else activePhysicalIds.joinToString())
        appendReport("Logical sync type: " + currentSyncLabel)
        appendReport(if (useLogicalZoomStream)
            "Method: one regular logical YUV output; request CONTROL_ZOOM_RATIO below 1×."
        else
            "Method: one logical CameraDevice, " + activePhysicalIds.size + " physical OutputConfiguration(s), " + activePhysicalIds.size + " YUV ImageReader(s).")
        appendReport("No image fusion, file saving, or vendor key writes are performed.")
        appendReport("")

        try {
            val requestedSize = resolutionChoices.getOrNull(resolutionSpinner.selectedItemPosition)
            if (useLogicalZoomStream) {
                val stream = createLogicalStream(logical, requestedSize)
                streams["L"] = stream
                val range = logical.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                appendReport("Logical camera output:")
                appendReport("  selected YUV: " + stream.size.width + "x" + stream.size.height)
                appendReport("  zoom ratio range: " + range)
                if (range == null || range.lower >= 1.0f) {
                    throw IllegalStateException("Logical camera does not advertise zoom-out below 1× (range=" + range + ")")
                }
                logicalZoomRatio = range.lower
                appendReport("  requested zoom ratio: " + logicalZoomRatio + "×")
                label0.text = "Logical • " + stream.size.width + "×" + stream.size.height
                label2.text = "Active physical sensor ID via CaptureResult"
            } else {
                activePhysicalIds.forEach { physicalId ->
                    val characteristics = cameraManager.getCameraCharacteristics(physicalId)
                    val stream = createPhysicalStream(physicalId, characteristics, requestedSize)
                    streams[physicalId] = stream
                    appendPhysicalDetails(stream)
                }
                val stream0 = streams["0"]
                val stream2 = streams["2"]
                label0.text = stream0?.let { "ID 0 • " + it.size.width + "×" + it.size.height } ?: "ID 0 • NOT SELECTED"
                label2.text = stream2?.let { "ID 2 • " + it.size.width + "×" + it.size.height } ?: "ID 2 • NOT SELECTED"
            }
            image0.setImageDrawable(null)
            image2.setImageDrawable(null)
            updateReportUi()
        } catch (e: Exception) {
            appendReport("Physical stream preparation failed: " + errorText(e))
            closeReaders()
            updateReportUi()
            return
        }

        opening = true
        startButton.isEnabled = false
        logicalSpinner.isEnabled = false
        modeSpinner.isEnabled = false
        resolutionSpinner.isEnabled = false
        stopButton.isEnabled = true
        statusText.text = "Opening logical camera " + logicalId + "…"
        startCameraThread()
        val handler = cameraHandler ?: return

        try {
            cameraManager.openCamera(logicalId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    opening = false
                    if (isFinishing || isDestroyed) {
                        device.close()
                        return
                    }
                    camera = device
                    appendReport("openCamera(" + logicalId + "): SUCCESS")
                    configurePhysicalSession(device, logical)
                }

                override fun onDisconnected(device: CameraDevice) {
                    appendReport("CameraDevice disconnected.")
                    mainHandler.post { stopDualStreams("Camera disconnected", keepReport = true) }
                    device.close()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    val errorName = when (error) {
                        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "ERROR_CAMERA_IN_USE"
                        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "ERROR_MAX_CAMERAS_IN_USE"
                        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "ERROR_CAMERA_DISABLED"
                        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "ERROR_CAMERA_DEVICE"
                        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "ERROR_CAMERA_SERVICE"
                        else -> "UNKNOWN_CAMERA_ERROR"
                    }
                    appendReport("CameraDevice onError: " + error + " (" + errorName + ")")
                    mainHandler.post { stopDualStreams("CameraDevice error " + error, keepReport = true) }
                    device.close()
                }
            }, handler)
        } catch (e: Exception) {
            opening = false
            appendReport("openCamera exception: " + errorText(e))
            stopDualStreams("Could not open logical camera", keepReport = true)
        }
    }

    private fun createLogicalStream(
        characteristics: CameraCharacteristics,
        requestedSize: Size?
    ): PhysicalStream {
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw IllegalStateException("Logical camera has no stream configuration map")
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        if (sizes.isEmpty()) throw IllegalStateException("Logical camera advertises no YUV_420_888 sizes")
        val size = if (requestedSize != null) {
            sizes.firstOrNull { it == requestedSize }
                ?: throw IllegalStateException("Requested logical YUV size " + requestedSize + " is not advertised")
        } else {
            sizes.filter { it.width <= 1280 && it.height <= 720 }
                .minByOrNull { abs(it.width - 640) + abs(it.height - 360) }
                ?: sizes.minByOrNull { abs(it.width - 640) + abs(it.height - 360) }
                ?: throw IllegalStateException("No usable logical YUV size")
        }
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
        return PhysicalStream("L", characteristics, size, reader, OutputConfiguration(reader.surface))
    }

    private fun createPhysicalStream(
        physicalId: String,
        characteristics: CameraCharacteristics,
        requestedSize: Size?
    ): PhysicalStream {
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: throw IllegalStateException("Physical camera " + physicalId + " has no stream configuration map")
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        if (sizes.isEmpty()) throw IllegalStateException("Physical camera " + physicalId + " advertises no YUV_420_888 sizes")

        val size = if (requestedSize != null) {
            sizes.firstOrNull { it == requestedSize }
                ?: throw IllegalStateException("Requested YUV size " + requestedSize + " is not advertised by physical camera " + physicalId)
        } else {
            sizes
                .filter { it.width <= 1280 && it.height <= 720 }
                .minByOrNull { abs(it.width - 640) + abs(it.height - 360) }
                ?: sizes.minByOrNull { abs(it.width - 640) + abs(it.height - 360) }
                ?: throw IllegalStateException("No usable YUV size for physical camera " + physicalId)
        }

        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
        val output = OutputConfiguration(reader.surface).apply {
            setPhysicalCameraId(physicalId)
        }
        return PhysicalStream(physicalId, characteristics, size, reader, output)
    }

    private fun appendPhysicalDetails(stream: PhysicalStream) {
        val c = stream.characteristics
        appendReport("Physical camera " + stream.id + ":")
        appendReport("  selected YUV: " + stream.size.width + "x" + stream.size.height)
        val advertisedSizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        appendReport("  selected size advertised: " + advertisedSizes.contains(stream.size))
        appendReport("  available YUV sizes (" + advertisedSizes.size + "): " +
            (advertisedSizes.joinToString() .ifEmpty { "(unavailable)" }))
        appendReport("  pixel array: " + c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE))
        appendReport("  active array: " + c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE))
        appendReport("  focal lengths: " + c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString())
        appendReport("  timestamp source: " + c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE))
    }

    private fun configurePhysicalSession(device: CameraDevice, logical: CameraCharacteristics) {
        val handler = cameraHandler ?: return
        val outputConfigs = if (useLogicalZoomStream) listOfNotNull(streams["L"]?.output)
            else activePhysicalIds.mapNotNull { streams[it]?.output }
        val expectedOutputCount = if (useLogicalZoomStream) 1 else activePhysicalIds.size
        if (outputConfigs.size != expectedOutputCount) {
            appendReport("Session setup aborted: expected " + activePhysicalIds.size + " selected physical output(s).")
            stopDualStreams("Missing physical outputs", keepReport = true)
            return
        }

        val callbackExecutor = Executor { command -> handler.post(command) }
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(newSession: CameraCaptureSession) {
                if (camera !== device || isFinishing || isDestroyed) {
                    newSession.close()
                    return
                }
                session = newSession
                sessionReady = true
                running = true
                installImageListeners()
                try {
                    val requestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        outputConfigs.forEach { addTarget(it.surface ?: throw IllegalStateException("Output surface is null")) }
                        if (useLogicalZoomStream) {
                            if (Build.VERSION.SDK_INT < 30) throw IllegalStateException("CONTROL_ZOOM_RATIO requires API 30+")
                            set(CaptureRequest.CONTROL_ZOOM_RATIO, logicalZoomRatio)
                        }
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        val afModes = logical.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        if (afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) {
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        }
                    }
                    newSession.setRepeatingRequest(requestBuilder.build(), captureCallback, handler)
                    appendReport("Physical session (" + activePhysicalIds.joinToString(" + ") + "): CONFIGURED.")
                    appendReport("Repeating request: active on physical outputs " + activePhysicalIds.joinToString(" + ") + ".")
                    mainHandler.post {
                        statusText.text = "Streaming • logical " + (selectedLogicalId ?: "?") + " • physical " + activePhysicalIds.joinToString(" + ")
                        updateReportUi()
                    }
                } catch (e: Exception) {
                    appendReport("Repeating request failed: " + errorText(e))
                    mainHandler.post { stopDualStreams("Could not start repeating request", keepReport = true) }
                }
            }

            override fun onConfigureFailed(failedSession: CameraCaptureSession) {
                failedSession.close()
                appendReport("Physical session (" + activePhysicalIds.joinToString(" + ") + "): REJECTED by HAL (onConfigureFailed).")
                mainHandler.post { stopDualStreams("HAL rejected selected physical session", keepReport = true) }
            }
        }

        try {
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputConfigs,
                callbackExecutor,
                callback
            )
            val supported = if (Build.VERSION.SDK_INT >= 29) {
                try {
                    device.isSessionConfigurationSupported(config)
                } catch (e: Exception) {
                    appendReport("Session support query threw: " + errorText(e))
                    null
                }
            } else null
            appendReport("isSessionConfigurationSupported: " + (supported?.toString() ?: "not available"))
            if (supported == false) {
                appendReport("NOTE: query returned false; still attempting createCaptureSession to record actual HAL behavior.")
            }
            device.createCaptureSession(config)
        } catch (e: Exception) {
            appendReport("createCaptureSession exception: " + errorText(e))
            mainHandler.post { stopDualStreams("Session creation exception", keepReport = true) }
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            timestamp: Long,
            frameNumber: Long
        ) {
            if (resultCount == 0 && frameNumber < 8L) {
                appendReport("Capture started: frame=" + frameNumber + " • timestamp=" + timestamp)
            }
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: android.hardware.camera2.CaptureFailure
        ) {
            appendReport("Capture failed: frame=" + failure.frameNumber +
                " • reason=" + failure.reason +
                " • wasImageCaptured=" + failure.wasImageCaptured())
            mainHandler.post { updateReportUi() }
        }

        override fun onCaptureSequenceAborted(
            session: CameraCaptureSession,
            sequenceId: Int
        ) {
            appendReport("Capture sequence aborted: sequence=" + sequenceId)
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            resultCount++
            val physicalResults = try {
                if (Build.VERSION.SDK_INT >= 31) result.physicalCameraTotalResults
                else result.physicalCameraResults
            } catch (_: Exception) {
                emptyMap()
            }
            val keys = physicalResults.keys.sorted().joinToString()
            if (keys != lastPhysicalResultKeys) {
                lastPhysicalResultKeys = keys
                appendReport("Physical CaptureResult metadata IDs: " + (keys.ifEmpty { "(empty)" }))
            }
            if (resultCount == 1 || resultCount % 60 == 0) {
                val activePhysicalId = try {
                    result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                } catch (_: Exception) { null }
                val physicalSummary = physicalResults.entries.joinToString(" | ") { entry ->
                    val af = entry.value.get(CaptureResult.CONTROL_AF_MODE)
                    val focus = entry.value.get(android.hardware.camera2.CaptureResult.LENS_FOCUS_DISTANCE)
                    entry.key + " AFmode=" + af + " focus=" + focus
                }
                appendReport("CaptureResult frames=" + resultCount +
                    " logicalFrame=" + result.frameNumber +
                    " activePhysicalId=" + (activePhysicalId ?: "(unavailable)") +
                    " physical={" + (physicalSummary.ifEmpty { "no physical metadata" }) + "}")
                mainHandler.post { updateReportUi() }
            }
        }

    }

    private fun installImageListeners() {
        val handler = cameraHandler ?: return
        streams.values.forEach { stream ->
            stream.reader.setOnImageAvailableListener({ source ->
                var image: Image? = null
                try {
                    image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                    onPhysicalImage(stream.id, image)
                } catch (e: Exception) {
                    appendReport("ImageReader " + stream.id + " error: " + errorText(e))
                    mainHandler.post { updateReportUi() }
                } finally {
                    image?.close()
                }
            }, handler)
        }
    }

    private fun onPhysicalImage(physicalId: String, image: Image) {
        val now = SystemClock.elapsedRealtimeNanos()
        val count = (receivedCounts[physicalId] ?: 0) + 1
        receivedCounts[physicalId] = count
        if ((firstReceivedNs[physicalId] ?: 0L) == 0L) firstReceivedNs[physicalId] = now
        lastReceivedNs[physicalId] = now
        recordTimestamp(physicalId, image.timestamp)

        val lastUi = lastUiUpdateNs[physicalId] ?: 0L
        var previewBitmap: Bitmap? = null
        if (now - lastUi >= 600_000_000L) {
            lastUiUpdateNs[physicalId] = now
            previewBitmap = yuvToBitmap(image)
        }

        if (count == 1 || count % 30 == 0) {
            appendReport((if (physicalId == "L") "Logical output" else "Physical ID " + physicalId) + " received frame " + count +
                " • " + image.width + "x" + image.height +
                " • imageTimestamp=" + image.timestamp)
        }

        val statsText = buildLiveStats()
        mainHandler.post {
            if (previewBitmap != null) {
                if (physicalId == "0" || physicalId == "L") image0.setImageBitmap(previewBitmap)
                else if (physicalId == "2") image2.setImageBitmap(previewBitmap)
            }
            if (running) statusText.text = statsText
            if (count == 1 || count % 30 == 0) updateReportUi()
        }
    }

    private fun recordTimestamp(physicalId: String, timestampNs: Long) {
        if (physicalId != "0" && physicalId != "2") return
        val otherId = if (physicalId == "0") "2" else "0"
        val own = recentTimestamps[physicalId] ?: return
        val other = recentTimestamps[otherId] ?: return
        if (other.isNotEmpty()) {
            val nearest = other.minOf { abs(it - timestampNs) }
            timestampDeltasMs.addLast(nearest / 1_000_000.0)
            while (timestampDeltasMs.size > 60) timestampDeltasMs.removeFirst()
        }
        own.addLast(timestampNs)
        while (own.size > 20) own.removeFirst()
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
            val chromaHeight = height / 2
            val chromaWidth = width / 2
            for (row in 0 until chromaHeight) {
                val uRow = row * uPlane.rowStride
                val vRow = row * vPlane.rowStride
                for (col in 0 until chromaWidth) {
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

    private fun buildLiveStats(): String {
        if (useLogicalZoomStream) {
            val count = receivedCounts["L"] ?: 0
            return String.format(Locale.US, "Logical stream: %d frames %.1f fps • zoom %.3f×", count, calculateFps("L"), logicalZoomRatio)
        }
        val count0 = receivedCounts["0"] ?: 0
        val count2 = receivedCounts["2"] ?: 0
        val fps0 = calculateFps("0")
        val fps2 = calculateFps("2")
        val delta = timestampDeltasMs.toList().sorted()
        val medianDelta = if (delta.isNotEmpty()) delta[delta.size / 2] else Double.NaN
        return String.format(
            Locale.US,
            "Streaming • ID 0: %d frames %.1f fps • ID 2: %d frames %.1f fps • nearest timestamp Δ median: %s",
            count0, fps0, count2, fps2,
            if (medianDelta.isNaN()) "pending" else String.format(Locale.US, "%.3f ms", medianDelta)
        )
    }

    private fun calculateFps(physicalId: String): Double {
        val count = receivedCounts[physicalId] ?: 0
        val first = firstReceivedNs[physicalId] ?: 0L
        val last = lastReceivedNs[physicalId] ?: 0L
        if (count < 2 || last <= first) return 0.0
        return (count - 1).toDouble() / ((last - first).toDouble() / 1_000_000_000.0)
    }

    private fun clearMeasurements() {
        resultCount = 0
        lastPhysicalResultKeys = ""
        receivedCounts = mutableMapOf("0" to 0, "2" to 0, "L" to 0)
        firstReceivedNs = mutableMapOf("0" to 0L, "2" to 0L)
        lastReceivedNs = mutableMapOf("0" to 0L, "2" to 0L)
        lastUiUpdateNs = mutableMapOf("0" to 0L, "2" to 0L)
        recentTimestamps["0"]?.clear()
        recentTimestamps["2"]?.clear()
        timestampDeltasMs.clear()
        report.clear()
        image0.setImageDrawable(null)
        image2.setImageDrawable(null)
    }

    private fun stopDualStreams(reason: String, keepReport: Boolean) {
        if (!running && !opening && camera == null && streams.isEmpty()) {
            mainHandler.post {
                startButton.isEnabled = logicalIds.isNotEmpty()
                stopButton.isEnabled = false
                logicalSpinner.isEnabled = true
                modeSpinner.isEnabled = true
                resolutionSpinner.isEnabled = true
            }
            return
        }

        running = false
        opening = false
        sessionReady = false
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.abortCaptures() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null

        closeReaders()
        try { camera?.close() } catch (_: Exception) {}
        camera = null

        if (cameraThread != null) {
            cameraThread?.quitSafely()
            cameraThread = null
            cameraHandler = null
        }

        if (keepReport) {
            appendReport("Stopped: " + reason)
            appendFinalSummary()
        }
        mainHandler.post {
            startButton.isEnabled = logicalIds.isNotEmpty()
            stopButton.isEnabled = false
            logicalSpinner.isEnabled = true
            modeSpinner.isEnabled = true
            resolutionSpinner.isEnabled = true
            statusText.text = reason + " • " + buildFinalStats()
            updateReportUi()
        }
    }

    private fun closeReaders() {
        streams.values.forEach {
            try { it.reader.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
            try { it.reader.close() } catch (_: Exception) {}
        }
        streams.clear()
    }

    private fun buildFinalStats(): String {
        if (useLogicalZoomStream) {
            return "Logical output=" + (receivedCounts["L"] ?: 0) + " frames"
        }
        return "ID 0=" + (receivedCounts["0"] ?: 0) +
            " frames, ID 2=" + (receivedCounts["2"] ?: 0) + " frames"
    }

    private fun appendFinalSummary() {
        appendReport("----- FINAL SUMMARY -----")
        appendReport("CaptureResult frames: " + resultCount)
        appendReport("Physical CaptureResult IDs: " + (lastPhysicalResultKeys.ifEmpty { "(no physical result metadata)" }))
        appendReport("ID 0 frames: " + (receivedCounts["0"] ?: 0) + " • average FPS: " + String.format(Locale.US, "%.2f", calculateFps("0")))
        appendReport("ID 2 frames: " + (receivedCounts["2"] ?: 0) + " • average FPS: " + String.format(Locale.US, "%.2f", calculateFps("2")))
        appendReport("Logical output frames: " + (receivedCounts["L"] ?: 0) + " • average FPS: " + String.format(Locale.US, "%.2f", calculateFps("L")))
        if (timestampDeltasMs.isNotEmpty()) {
            val values = timestampDeltasMs.toList().sorted()
            appendReport("Nearest cross-stream image timestamp delta (ms): min=" +
                String.format(Locale.US, "%.4f", values.first()) +
                " median=" + String.format(Locale.US, "%.4f", values[values.size / 2]) +
                " max=" + String.format(Locale.US, "%.4f", values.last()))
        } else {
            appendReport("Cross-stream timestamp delta: unavailable (no paired frames)")
        }
        appendReport("Logical sensor sync type: " + currentSyncLabel)
        appendReport("Selected physical streams: " + activePhysicalIds.joinToString(" + "))
        appendReport("Interpretation: frame counts prove delivery; physical result IDs and timestamps provide additional routing/synchronization evidence.")
    }

    private fun appendReport(line: String) {
        synchronized(report) {
            report.append(line).append('\n')
        }
    }

    private fun updateReportUi() {
        val value = synchronized(report) { report.toString() }
        reportText.text = value
        copyButton.isEnabled = value.isNotBlank()
    }

    private fun copyReport() {
        val value = synchronized(report) { report.toString() }
        if (value.isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("POCO Multi-Camera Lab", value))
        Toast.makeText(this, "Multi-camera diagnostics copied", Toast.LENGTH_SHORT).show()
    }

    private fun errorText(error: Throwable): String =
        error.javaClass.simpleName + ": " + (error.message ?: "(no message)")

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            discoverLogicalCameras()
        } else if (requestCode == permissionRequest) {
            statusText.text = "Camera permission denied."
        }
    }

    override fun onPause() {
        stopDualStreams("Activity paused", keepReport = true)
        super.onPause()
    }

    override fun onDestroy() {
        stopDualStreams("Activity destroyed", keepReport = false)
        super.onDestroy()
    }
}
