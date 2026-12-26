package dev.remagnad.pococameralab

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.media.Image
import java.io.File
import java.io.FileOutputStream
import android.graphics.ImageFormat
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import java.lang.reflect.Array as ReflectArray

class MainActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var copyButton: Button
    private lateinit var shareButton: Button
    private lateinit var testButton: Button
    private lateinit var focusLabButton: Button
    private lateinit var multiCameraLabButton: Button
    private lateinit var cameraXLabButton: Button
    private lateinit var previewView: TextureView
    private lateinit var cameraSelector: Spinner
    private lateinit var previewStatus: TextView
    private var selectorUpdating = false
    private var previewIds: List<String> = emptyList()
    private var selectedPreviewId: String? = null
    private var previewCamera: CameraDevice? = null
    private var previewSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewOpeningId: String? = null
    private var latestReport: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private var testIds: List<String> = emptyList()
    private var testIndex = 0
    private var testLog = StringBuilder()
    private var activeCamera: CameraDevice? = null
    private var activeSession: CameraCaptureSession? = null
    private var activeReader: ImageReader? = null
    private var timeoutRunnable: Runnable? = null
    private var previewFrameCount = 0
    private var currentTestId: String? = null
    private var phase = "idle"
    private var pendingRawImage: Image? = null
    private var pendingRawResult: TotalCaptureResult? = null
    private var rawCharacteristics: CameraCharacteristics? = null
    private var rawFinalizing = false
    private var physicalRouteIds: List<String> = emptyList()
    private var physicalRouteIndex = 0
    private var physicalRouteFrameCount = 0
    private val permissionRequest = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        output = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(28, 20, 28, 28)
            gravity = Gravity.START
            text = "POCO CAMERA LAB\\n\\nWaiting for camera permission…"
        }

        previewView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { startSelectedPreview() }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { stopSelectedPreview(); return true }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }
        cameraSelector = Spinner(this)
        previewStatus = TextView(this).apply { text = "Live preview — select a camera"; textSize = 13f; setPadding(16, 6, 16, 10) }

        copyButton = Button(this).apply {
            text = "Copy report"
            isEnabled = false
            setOnClickListener { copyReport() }
        }
        shareButton = Button(this).apply {
            text = "Share report"
            isEnabled = false
            setOnClickListener { shareReport() }
        }
        testButton = Button(this).apply {
            text = "Test open + capture"
            isEnabled = false
            setOnClickListener { runCameraAccessTests() }
        }
        focusLabButton = Button(this).apply {
            text = "Focus Lab — foco e nitidez"
            isEnabled = false
            setOnClickListener {
                val ids = ArrayList(previewIds)
                val launch = Intent(this@MainActivity, FocusLabActivity::class.java).apply {
                    putStringArrayListExtra(FocusLabActivity.EXTRA_CAMERA_IDS, ids)
                    putExtra(FocusLabActivity.EXTRA_SELECTED_CAMERA_ID, selectedPreviewId)
                }
                startActivity(launch)
            }
        }
        multiCameraLabButton = Button(this).apply {
            text = "Multi-Camera Lab — fluxos físicos 0 + 2"
            isEnabled = false
            setOnClickListener {
                startActivity(Intent(this@MainActivity, MultiCameraLabActivity::class.java))
            }
        }

        cameraXLabButton = Button(this).apply {
            text = "CameraX + Dual Logical Lab — sensores simultâneos"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, CameraXMultiCameraActivity::class.java))
            }
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 0)
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(copyButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(shareButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(testButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(focusLabButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(multiCameraLabButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(cameraXLabButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val previewPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 4)
            addView(TextView(this@MainActivity).apply { text = "LIVE CAMERA VIEW"; textSize = 14f; setPadding(4, 4, 4, 8) })
            addView(previewView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.density * 250).toInt()))
            addView(TextView(this@MainActivity).apply {
                text = "Selecionar câmera do preview"
                textSize = 13f
                setPadding(4, 8, 4, 2)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(cameraSelector, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(previewStatus, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(previewPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(actions, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(output, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(ScrollView(this).apply { addView(content) })

        cameraSelector.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (!selectorUpdating && position in previewIds.indices) {
                    selectedPreviewId = previewIds[position]
                    startSelectedPreview()
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            inspectCameras()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), permissionRequest)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            inspectCameras()
        } else {
            output.text = "Camera permission denied. Grant permission and reopen the app."
        }
    }

    private fun copyReport() {
        if (latestReport.isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("POCO Camera Lab report", latestReport))
        Toast.makeText(this, "Camera report copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareReport() {
        if (latestReport.isBlank()) return
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "POCO Camera Lab — camera inventory")
            putExtra(Intent.EXTRA_TEXT, latestReport)
        }
        startActivity(Intent.createChooser(sendIntent, "Share camera report"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun readCharacteristic(
        characteristics: CameraCharacteristics,
        key: CameraCharacteristics.Key<*>
    ): Any? {
        return try {
            characteristics.get(key as CameraCharacteristics.Key<Any>)
        } catch (e: Exception) {
            "<unreadable: ${e.javaClass.simpleName}: ${e.message}>"
        }
    }

    private fun formatValue(value: Any?): String {
        if (value == null) return "null"
        if (value is ByteArray) {
            val bytes = value.take(128).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
            val suffix = if (value.size > 128) " … (+${value.size - 128} bytes)" else ""
            return "byte[${value.size}] [$bytes]$suffix"
        }
        if (value.javaClass.isArray) {
            val length = ReflectArray.getLength(value)
            val limit = minOf(length, 128)
            val items = (0 until limit).joinToString { index -> formatValue(ReflectArray.get(value, index)) }
            val suffix = if (length > limit) " … (+${length - limit} items)" else ""
            return "${value.javaClass.componentType.simpleName}[$length] [$items]$suffix"
        }
        if (value is Iterable<*>) {
            val items = value.take(128).joinToString { formatValue(it) }
            return if (value.count() > 128) "[$items, …]" else "[$items]"
        }
        return value.toString().replace("\\n", " ").take(2000)
    }

    private fun appendCameraDetails(
        report: StringBuilder,
        id: String,
        characteristics: CameraCharacteristics
    ) {
        val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
            CameraCharacteristics.LENS_FACING_BACK -> "BACK"
            CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN"
        }
        val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?: intArrayOf()
        val isLogical = capabilities.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
        )

        report.appendLine("CAMERA ID: $id")
        report.appendLine("Facing: $facing")
        report.appendLine("Hardware level: ${characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
        report.appendLine("Capabilities: ${capabilities.joinToString()}")
        report.appendLine("Logical multi-camera: $isLogical")
        report.appendLine("Physical IDs: ${characteristics.physicalCameraIds.joinToString().ifEmpty { "(none exposed)" }}")
        if (isLogical) {
            val syncType = characteristics.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE)
            val syncLabel = when (syncType) {
                CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED -> "CALIBRATED"
                CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_APPROXIMATE -> "APPROXIMATE"
                else -> "UNKNOWN"
            }
            report.appendLine("Logical sensor sync type: $syncType ($syncLabel)")
        }
        report.appendLine("Physical request keys: ${characteristics.availablePhysicalCameraRequestKeys?.joinToString { it.name } ?: "(none)"}")
        report.appendLine("Focal lengths: ${characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()}")
        report.appendLine("Physical sensor size: ${characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)}")
        report.appendLine("Pixel array: ${characteristics.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)}")
        report.appendLine("Active array: ${characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)}")
        report.appendLine("Flash available: ${characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)}")
        report.appendLine("Max digital zoom: ${characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)}")
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            report.appendLine("Zoom ratio range: ${characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)}")
        }
        report.appendLine("AF modes: ${characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.joinToString()}")
        report.appendLine("AE modes: ${characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.joinToString()}")
        report.appendLine("AWB modes: ${characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.joinToString()}")

        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (map != null) {
            report.appendLine("JPEG sizes: ${map.getOutputSizes(android.graphics.ImageFormat.JPEG)?.joinToString()}")
            report.appendLine("YUV sizes: ${map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)?.joinToString()}")
            report.appendLine("RAW sizes: ${map.getOutputSizes(android.graphics.ImageFormat.RAW_SENSOR)?.joinToString() ?: "(not advertised)"}")
            report.appendLine("High speed FPS ranges: ${map.highSpeedVideoFpsRanges?.distinct()?.joinToString()}")
        } else {
            report.appendLine("Stream configuration map: unavailable")
        }

        val vendorKeys = characteristics.keys
            .filter { it.name.startsWith("com.") || it.name.startsWith("org.") }
            .sortedBy { it.name }
        report.appendLine("Vendor characteristic values (${vendorKeys.size}):")
        vendorKeys.forEach { key ->
            report.appendLine("  - ${key.name} = ${formatValue(readCharacteristic(characteristics, key))}")
        }
    }


    private fun runCameraAccessTests() {
        if (testIds.isNotEmpty() && testIndex < testIds.size) return
        val manager = getSystemService(CAMERA_SERVICE) as CameraManager
        testIds = listOf("5", "2", "3", "4", "5")
        testIndex = 0
        testLog = StringBuilder()
        testLog.appendLine("\n================================================")
        testLog.appendLine("CAMERA OPEN / PREVIEW / MAX JPEG / RAW-DNG / LOGICAL ROUTE TESTS")
        testLog.appendLine("ID 5 is tested first and repeated after IDs 2–4 to isolate HAL state/order effects.")
        testLog.appendLine("ID 5 uses only open + preview + JPEG; RAW/DNG and physical routing are skipped for this diagnostic.")
        testLog.appendLine("Each camera gets a 30-second timeout.")
        testLog.appendLine("No settings, firmware, or camera configuration are modified.")
        stopSelectedPreview()
        cameraSelector.isEnabled = false
        testButton.isEnabled = false
        output.text = latestReport + testLog.toString() + "\\nStarting tests…"
        runNextCameraTest(manager)
    }

    private fun runNextCameraTest(manager: CameraManager) {
        cleanupActiveCamera()
        if (testIndex >= testIds.size) {
            timeoutRunnable?.let(mainHandler::removeCallbacks)
            testLog.appendLine("\nTEST SEQUENCE FINISHED")
            latestReport += testLog.toString()
            output.text = latestReport
            testButton.text = "Run tests again"
            testButton.isEnabled = true
            cameraSelector.isEnabled = true
            startSelectedPreview()
            return
        }

        val id = testIds[testIndex++]
        currentTestId = id
        previewFrameCount = 0
        phase = "opening"
        testLog.appendLine("\n----------------------------------------")
        testLog.appendLine("CAMERA ID $id")
        pendingRawImage?.close()
        pendingRawImage = null
        pendingRawResult = null
        rawCharacteristics = null
        rawFinalizing = false
        physicalRouteIds = emptyList()
        physicalRouteIndex = 0
        output.text = latestReport + testLog.toString() + "\\nTesting camera $id…"

        timeoutRunnable?.let(mainHandler::removeCallbacks)
        timeoutRunnable = Runnable {
            testLog.appendLine("TIMEOUT during $phase (30 seconds elapsed).")
            finishCurrentCamera(manager)
        }.also { mainHandler.postDelayed(it, 30_000L) }

        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (currentTestId != id) {
                        camera.close()
                        return
                    }
                    activeCamera = camera
                    testLog.appendLine("openCamera: SUCCESS (onOpened)")
                    startPreviewFrameTest(camera, id, manager)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    testLog.appendLine("CameraDevice onDisconnected callback")
                    if (currentTestId == id) finishCurrentCamera(manager)
                    camera.close()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    testLog.appendLine("CameraDevice onError callback: code=$error")
                    if (currentTestId == id) finishCurrentCamera(manager)
                    camera.close()
                }
            }, mainHandler)
        } catch (e: Exception) {
            testLog.appendLine("openCamera: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
            finishCurrentCamera(manager)
        }
    }

    private fun startPreviewFrameTest(camera: CameraDevice, id: String, manager: CameraManager) {
        phase = "preview stream"
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSize = map?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.minByOrNull { kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480) }
            if (yuvSize == null) {
                testLog.appendLine("Preview stream: NOT TESTED (no YUV_420_888 output size advertised)")
                startJpegCaptureTest(camera, id, manager)
                return
            }

            val reader = ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 3)
            activeReader = reader
            reader.setOnImageAvailableListener({ source ->
                try {
                    val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                    image.close()
                    previewFrameCount++
                    if (previewFrameCount >= 3 && phase == "preview stream") {
                        testLog.appendLine("Preview stream: SUCCESS (received at least 3 YUV frames at ${yuvSize.width}x${yuvSize.height})")
                        activeSession?.stopRepeating()
                        activeSession?.close()
                        activeSession = null
                        activeReader?.close()
                        activeReader = null
                        startJpegCaptureTest(camera, id, manager)
                    }
                } catch (e: Exception) {
                    testLog.appendLine("Preview frame read: ERROR ${e.javaClass.simpleName}: ${e.message}")
                    if (phase == "preview stream") startJpegCaptureTest(camera, id, manager)
                }
            }, mainHandler)

            camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (currentTestId != id || phase != "preview stream") {
                        session.close()
                        return
                    }
                    activeSession = session
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }.build()
                        session.setRepeatingRequest(request, null, mainHandler)
                    } catch (e: Exception) {
                        testLog.appendLine("Preview stream: FAILED to start: ${e.javaClass.simpleName}: ${e.message}")
                        startJpegCaptureTest(camera, id, manager)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    testLog.appendLine("Preview stream: FAILED (session configuration rejected)")
                    session.close()
                    startJpegCaptureTest(camera, id, manager)
                }
            }, mainHandler)
        } catch (e: Exception) {
            testLog.appendLine("Preview stream: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
            startJpegCaptureTest(camera, id, manager)
        }
    }

    private fun startJpegCaptureTest(camera: CameraDevice, id: String, manager: CameraManager) {
        if (currentTestId != id) return
        phase = "JPEG capture"
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSize = map?.getOutputSizes(ImageFormat.JPEG)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            if (jpegSize == null) {
                testLog.appendLine("JPEG capture: NOT TESTED (no JPEG output size advertised)")
                finishCurrentCamera(manager)
                return
            }

            activeReader?.close()
            val reader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
            activeReader = reader
            reader.setOnImageAvailableListener({ source ->
                try {
                    val image = source.acquireNextImage() ?: return@setOnImageAvailableListener
                    val bytes = image.planes.firstOrNull()?.buffer?.remaining() ?: 0
                    image.close()
                    if (bytes > 0 && phase == "JPEG capture") {
                        testLog.appendLine("JPEG capture: SUCCESS (${jpegSize.width}x${jpegSize.height}, $bytes bytes)")
                        continueAfterJpeg(camera, id, manager)
                    }
                } catch (e: Exception) {
                    testLog.appendLine("JPEG image read: ERROR ${e.javaClass.simpleName}: ${e.message}")
                    finishCurrentCamera(manager)
                }
            }, mainHandler)

            camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (currentTestId != id || phase != "JPEG capture") {
                        session.close()
                        return
                    }
                    activeSession = session
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }.build()
                        session.capture(request, object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureFailed(
                                session: CameraCaptureSession,
                                request: CaptureRequest,
                                failure: android.hardware.camera2.CaptureFailure
                            ) {
                                testLog.appendLine("JPEG capture: FAILED (capture failure reason=${failure.reason})")
                                continueAfterJpeg(camera, id, manager)
                            }
                        }, mainHandler)
                    } catch (e: Exception) {
                        testLog.appendLine("JPEG capture: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
                        finishCurrentCamera(manager)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    testLog.appendLine("JPEG capture: FAILED (session configuration rejected)")
                    session.close()
                    finishCurrentCamera(manager)
                }
            }, mainHandler)
        } catch (e: Exception) {
            testLog.appendLine("JPEG capture: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
            finishCurrentCamera(manager)
        }
    }


    private fun continueAfterJpeg(camera: CameraDevice, id: String, manager: CameraManager) {
        if (id == "5") {
            testLog.appendLine("RAW/DNG + physical routing: SKIPPED for ID 5 diagnostic isolation")
            finishCurrentCamera(manager)
        } else {
            startRawCaptureTest(camera, id, manager)
        }
    }

    private fun startRawCaptureTest(camera: CameraDevice, id: String, manager: CameraManager) {
        if (currentTestId != id) return
        try { activeSession?.stopRepeating() } catch (_: Exception) {}
        try { activeSession?.close() } catch (_: Exception) {}
        activeSession = null
        try { activeReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { activeReader?.close() } catch (_: Exception) {}
        activeReader = null
        phase = "RAW capture / DNG"
        rawFinalizing = false
        pendingRawImage?.close()
        pendingRawImage = null
        pendingRawResult = null
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            rawCharacteristics = characteristics
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSize = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            if (rawSize == null) {
                testLog.appendLine("RAW/DNG: NOT SUPPORTED (no RAW_SENSOR output size advertised)")
                startPhysicalCameraRouteTests(camera, id, manager)
                return
            }
            val reader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
            activeReader = reader
            reader.setOnImageAvailableListener({ source ->
                try {
                    val image = source.acquireNextImage() ?: return@setOnImageAvailableListener
                    if (phase != "RAW capture / DNG" || currentTestId != id || rawFinalizing) {
                        image.close()
                        return@setOnImageAvailableListener
                    }
                    pendingRawImage?.close()
                    pendingRawImage = image
                    finalizeRawDngIfReady(id, camera, manager)
                } catch (e: Exception) {
                    testLog.appendLine("RAW image read: ERROR ${e.javaClass.simpleName}: ${e.message}")
                    startPhysicalCameraRouteTests(camera, id, manager)
                }
            }, mainHandler)
            camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (currentTestId != id || phase != "RAW capture / DNG") { session.close(); return }
                    activeSession = session
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }.build()
                        session.capture(request, object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                                if (currentTestId != id || phase != "RAW capture / DNG") return
                                pendingRawResult = result
                                finalizeRawDngIfReady(id, camera, manager)
                            }
                            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                                testLog.appendLine("RAW capture: FAILED (reason=${failure.reason})")
                                startPhysicalCameraRouteTests(camera, id, manager)
                            }
                        }, mainHandler)
                    } catch (e: Exception) {
                        testLog.appendLine("RAW capture: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
                        startPhysicalCameraRouteTests(camera, id, manager)
                    }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    testLog.appendLine("RAW capture: FAILED (session configuration rejected)")
                    session.close()
                    startPhysicalCameraRouteTests(camera, id, manager)
                }
            }, mainHandler)
        } catch (e: Exception) {
            testLog.appendLine("RAW/DNG: EXCEPTION ${e.javaClass.simpleName}: ${e.message}")
            startPhysicalCameraRouteTests(camera, id, manager)
        }
    }

    private fun finalizeRawDngIfReady(id: String, camera: CameraDevice, manager: CameraManager) {
        if (rawFinalizing || currentTestId != id || phase != "RAW capture / DNG") return
        val image = pendingRawImage ?: return
        val result = pendingRawResult ?: return
        val characteristics = rawCharacteristics ?: return
        rawFinalizing = true
        try {
            val directory = File(getExternalFilesDir(null) ?: filesDir, "raw-tests")
            if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("Could not create DNG output directory")
            val file = File(directory, "camera-${id}-${System.currentTimeMillis()}.dng")
            DngCreator(characteristics, result).use { creator ->
                FileOutputStream(file).use { stream -> creator.writeImage(stream, image) }
            }
            testLog.appendLine("RAW capture: SUCCESS (${image.width}x${image.height})")
            testLog.appendLine("DNG generation: SUCCESS (${file.length()} bytes)")
            testLog.appendLine("DNG file: ${file.absolutePath}")
        } catch (e: Exception) {
            testLog.appendLine("DNG generation: FAILED ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            pendingRawImage?.close()
            pendingRawImage = null
            pendingRawResult = null
            activeSession?.close()
            activeSession = null
            activeReader?.close()
            activeReader = null
        }
        startPhysicalCameraRouteTests(camera, id, manager)
    }

    private fun startPhysicalCameraRouteTests(camera: CameraDevice, id: String, manager: CameraManager) {
        if (currentTestId != id) return
        try { activeSession?.stopRepeating() } catch (_: Exception) {}
        try { activeSession?.close() } catch (_: Exception) {}
        activeSession = null
        try { activeReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { activeReader?.close() } catch (_: Exception) {}
        activeReader = null
        pendingRawImage?.close()
        pendingRawImage = null
        pendingRawResult = null

        val characteristics = try { manager.getCameraCharacteristics(id) } catch (_: Exception) { null }
        val logical = characteristics?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
        if (!logical) {
            testLog.appendLine("Physical output routing: NOT APPLICABLE (not a logical multi-camera)")
            finishCurrentCamera(manager)
            return
        }

        val physicalIds = characteristics?.physicalCameraIds?.toList() ?: emptyList()
        if (!physicalIds.containsAll(listOf("0", "2"))) {
            testLog.appendLine("Simultaneous physical routing: NOT TESTED (expected physical IDs 0 and 2; found ${physicalIds.joinToString()})")
            finishCurrentCamera(manager)
            return
        }

        phase = "simultaneous physical routing"
        testLog.appendLine("Simultaneous physical routing: testing physical IDs 0 + 2 in one capture session")
        val readers = mutableListOf<ImageReader>()
        val frameCounts = mutableMapOf("0" to 0, "2" to 0)
        var completed = false

        fun closeRouteResources() {
            readers.forEach { reader ->
                try { reader.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
                try { reader.close() } catch (_: Exception) {}
            }
            readers.clear()
            try { activeSession?.stopRepeating() } catch (_: Exception) {}
            try { activeSession?.close() } catch (_: Exception) {}
            activeSession = null
        }

        fun failRoute(message: String) {
            if (completed || currentTestId != id) return
            completed = true
            testLog.appendLine("Simultaneous physical routing: FAILED ($message)")
            closeRouteResources()
            finishCurrentCamera(manager)
        }

        try {
            val routeConfigs = physicalIds.filter { it == "0" || it == "2" }.map { physicalId ->
                val physical = manager.getCameraCharacteristics(physicalId)
                val sizes = physical.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(ImageFormat.YUV_420_888)
                val size = sizes?.minByOrNull {
                    kotlin.math.abs(it.width - 640) + kotlin.math.abs(it.height - 480)
                } ?: throw IllegalStateException("physical camera $physicalId has no YUV output size")
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
                readers.add(reader)
                reader.setOnImageAvailableListener({ source ->
                    try {
                        val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                        image.close()
                        if (completed || currentTestId != id || phase != "simultaneous physical routing") return@setOnImageAvailableListener
                        frameCounts[physicalId] = (frameCounts[physicalId] ?: 0) + 1
                        if (frameCounts.values.all { it >= 3 }) {
                            completed = true
                            testLog.appendLine("Simultaneous physical routing: SUCCESS (ID 0: ${frameCounts["0"]} frames; ID 2: ${frameCounts["2"]} frames)")
                            closeRouteResources()
                            finishCurrentCamera(manager)
                        }
                    } catch (e: Exception) {
                        failRoute("physical ID $physicalId image read: ${e.javaClass.simpleName}: ${e.message}")
                    }
                }, mainHandler)
                physicalId to OutputConfiguration(reader.surface).apply { setPhysicalCameraId(physicalId) }
            }

            camera.createCaptureSessionByOutputConfigurations(routeConfigs.map { it.second },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (currentTestId != id || phase != "simultaneous physical routing" || completed) {
                            session.close()
                            return
                        }
                        activeSession = session
                        try {
                            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                routeConfigs.forEach { (_, config) ->
                                    addTarget(config.surface ?: throw IllegalStateException("physical output surface unavailable"))
                                }
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            }.build()
                            session.setRepeatingRequest(request, null, mainHandler)
                        } catch (e: Exception) {
                            failRoute("could not start dual stream: ${e.javaClass.simpleName}: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        failRoute("HAL rejected the session containing physical outputs 0 and 2")
                    }
                }, mainHandler)
        } catch (e: Exception) {
            failRoute("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun finishCurrentCamera(manager: CameraManager) {
        if (currentTestId == null) return
        timeoutRunnable?.let(mainHandler::removeCallbacks)
        timeoutRunnable = null
        pendingRawImage?.close()
        pendingRawImage = null
        pendingRawResult = null
        cleanupActiveCamera()
        currentTestId = null
        mainHandler.postDelayed({ runNextCameraTest(manager) }, 350L)
    }

    private fun cleanupActiveCamera() {
        pendingRawImage?.close()
        pendingRawImage = null
        try { activeSession?.stopRepeating() } catch (_: Exception) {}
        try { activeSession?.close() } catch (_: Exception) {}
        activeSession = null
        try { activeReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { activeReader?.close() } catch (_: Exception) {}
        activeReader = null
        try { activeCamera?.close() } catch (_: Exception) {}
        activeCamera = null
    }

    private fun inspectCameras() {
        val manager = getSystemService(CAMERA_SERVICE) as CameraManager
        val report = StringBuilder()
        report.appendLine("POCO CAMERA LAB — CAMERA INVENTORY")
        report.appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        report.appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")

        val cameraIds = try {
            manager.cameraIdList
        } catch (e: Exception) {
            report.appendLine("ERROR enumerating Camera2 IDs: ${e.javaClass.simpleName}: ${e.message}")
            emptyArray()
        }
        val listedIds = cameraIds.toSet()
        report.appendLine("Camera2 IDs exposed by cameraIdList: ${cameraIds.joinToString().ifEmpty { "(none)" }}")
        report.appendLine("Public Camera2 ID count: ${cameraIds.size}")
        report.appendLine()

        val physicalOwners = linkedMapOf<String, MutableList<String>>()
        report.appendLine("================================================")
        report.appendLine("PUBLIC CAMERA2 DEVICES")
        for (id in cameraIds) {
            report.appendLine("----------------------------------------")
            try {
                val c = manager.getCameraCharacteristics(id)
                c.physicalCameraIds.forEach { physicalId ->
                    physicalOwners.getOrPut(physicalId) { mutableListOf() }.add(id)
                }
                appendCameraDetails(report, id, c)
            } catch (e: Exception) {
                report.appendLine("CAMERA ID: $id")
                report.appendLine("ERROR reading camera characteristics: ${e.javaClass.simpleName}: ${e.message}")
            }
            report.appendLine()
        }

        report.appendLine("================================================")
        report.appendLine("LOGICAL → PHYSICAL CAMERA RELATIONSHIPS")
        if (physicalOwners.isEmpty()) {
            report.appendLine("No physicalCameraIds were exposed by the public Camera2 logical devices.")
        } else {
            physicalOwners.forEach { (physicalId, owners) ->
                report.appendLine("Physical ID $physicalId belongs to logical camera(s): ${owners.joinToString()}")
            }
        }
        report.appendLine("Note: a physical ID listed here is not automatically an independently openable camera.")

        val candidates = (0..5).map(Int::toString) + physicalOwners.keys
        val extraIds = candidates.distinct().filterNot { it in listedIds }
        report.appendLine()
        report.appendLine("================================================")
        report.appendLine("EXTRA CAMERA2 ID PROBES (not in cameraIdList)")
        report.appendLine("Probe candidates: ${extraIds.joinToString().ifEmpty { "(none)" }}")
        report.appendLine("This tests metadata lookup only; it does not open or stream from a camera.")
        for (id in extraIds) {
            report.appendLine("----------------------------------------")
            try {
                val c = manager.getCameraCharacteristics(id)
                report.appendLine("PROBE RESULT: SUCCESS — getCameraCharacteristics(\"$id\") returned metadata.")
                appendCameraDetails(report, id, c)
            } catch (e: Exception) {
                report.appendLine("PROBE RESULT: FAILED — ${e.javaClass.simpleName}: ${e.message}")
            }
            report.appendLine()
        }

        report.appendLine("================================================")
        report.appendLine("NOTES")
        report.appendLine("• Public IDs come only from CameraManager.cameraIdList.")
        report.appendLine("• Extra probes are numeric Camera2 ID guesses plus physical IDs reported by logical cameras.")
        report.appendLine("• A successful metadata probe does not prove that openCamera() will accept or stream from that ID.")
        report.appendLine("• Physical IDs are not necessarily standalone devices; use the logical-camera relationship above.")
        report.appendLine("• Vendor values are raw metadata representations; undocumented numeric codes are not automatically decoded.")
        report.appendLine("• Advertised capabilities do not guarantee every stream combination.")

        latestReport = report.toString()
        output.text = latestReport
        copyButton.isEnabled = true
        shareButton.isEnabled = true
        testButton.isEnabled = true
        focusLabButton.isEnabled = true
        refreshPreviewCameraOptions(manager)
    }

    private fun refreshPreviewCameraOptions(manager: CameraManager) {
        val candidates = (manager.cameraIdList.toList() + (0..5).map(Int::toString)).distinct()
        val valid = candidates.filter { id ->
            try { manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(SurfaceTexture::class.java)?.isNotEmpty() == true }
            catch (_: Exception) { false }
        }
        previewIds = valid
        val labels = valid.map { id ->
            val c = try { manager.getCameraCharacteristics(id) } catch (_: Exception) { null }
            val facing = when (c?.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "Traseira"
                CameraCharacteristics.LENS_FACING_FRONT -> "Frontal"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "Externa"
                else -> "Desconhecida"
            }
            val logical = c?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
            "Câmera ID $id • $facing" + if (logical) " • lógica" else ""
        }
        selectorUpdating = true
        cameraSelector.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val preferred = selectedPreviewId?.takeIf { it in valid } ?: valid.firstOrNull()
        selectedPreviewId = preferred
        val index = valid.indexOf(preferred)
        if (index >= 0) cameraSelector.setSelection(index, false)
        selectorUpdating = false
        cameraSelector.isEnabled = valid.isNotEmpty()
        focusLabButton.isEnabled = valid.isNotEmpty()
        multiCameraLabButton.isEnabled = true
        previewStatus.text = if (valid.isEmpty()) "Nenhuma câmera com saída de preview encontrada." else "Encontradas ${valid.size} câmeras para visualização."
        startSelectedPreview()
    }

    private fun startSelectedPreview() {
        if (!::previewView.isInitialized || !previewView.isAvailable) return
        val id = selectedPreviewId ?: return
        if (testIds.isNotEmpty() && testIndex < testIds.size) return
        if (previewCamera != null && previewOpeningId == id) return
        stopSelectedPreview()
        previewOpeningId = id
        previewStatus.text = "Abrindo câmera ID $id…" 
        try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (selectedPreviewId != id || !previewView.isAvailable) { camera.close(); return }
                    previewCamera = camera
                    configureLivePreview(camera, id, manager)
                }
                override fun onDisconnected(camera: CameraDevice) {
                    if (previewCamera === camera) { previewStatus.text = "Câmera ID $id desconectada."; stopSelectedPreview() }
                    camera.close()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    if (previewCamera === camera || previewOpeningId == id) { previewStatus.text = "Falha ao abrir ID $id (CameraDevice error $error)."; stopSelectedPreview() }
                    camera.close()
                }
            }, mainHandler)
        } catch (e: Exception) { previewStatus.text = "Não foi possível abrir ID $id: ${e.javaClass.simpleName}: ${e.message}"; previewOpeningId = null }
    }

    private fun configureLivePreview(camera: CameraDevice, id: String, manager: CameraManager) {
        try {
            val characteristics = manager.getCameraCharacteristics(id)
            val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(SurfaceTexture::class.java) ?: throw IllegalStateException("HAL não anunciou saída para TextureView")
            val size = sizes.filter { it.width <= 1920 && it.height <= 1080 }.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) } ?: sizes.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) } ?: throw IllegalStateException("Nenhum tamanho de preview disponível")
            val texture = previewView.surfaceTexture ?: throw IllegalStateException("SurfaceTexture indisponível")
            texture.setDefaultBufferSize(size.width, size.height)
            val surface = Surface(texture)
            previewSurface = surface
            camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (previewCamera !== camera || selectedPreviewId != id) { session.close(); return }
                    previewSession = session
                    try {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                            if (afModes?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        }.build()
                        session.setRepeatingRequest(request, null, mainHandler)
                        previewStatus.text = "Ao vivo • ID $id • ${size.width}×${size.height}"
                    } catch (e: Exception) { previewStatus.text = "Preview ID $id falhou: ${e.javaClass.simpleName}: ${e.message}"; stopSelectedPreview() }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) { session.close(); previewStatus.text = "HAL recusou a sessão de preview da câmera ID $id."; stopSelectedPreview() }
            }, mainHandler)
        } catch (e: Exception) { previewStatus.text = "Erro no preview ID $id: ${e.javaClass.simpleName}: ${e.message}"; stopSelectedPreview() }
    }

    private fun stopSelectedPreview() {
        try { previewSession?.stopRepeating() } catch (_: Exception) {}
        try { previewSession?.close() } catch (_: Exception) {}
        previewSession = null
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { previewCamera?.close() } catch (_: Exception) {}
        previewCamera = null
        previewOpeningId = null
    }

    override fun onResume() { super.onResume(); if (::previewView.isInitialized && previewView.isAvailable) startSelectedPreview() }
    override fun onPause() { stopSelectedPreview(); super.onPause() }
    override fun onDestroy() { stopSelectedPreview(); super.onDestroy() }
}
