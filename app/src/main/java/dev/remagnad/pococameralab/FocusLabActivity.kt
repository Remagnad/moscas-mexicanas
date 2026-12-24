package dev.remagnad.pococameralab

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class FocusLabActivity : Activity() {
    companion object {
        const val EXTRA_CAMERA_IDS = "focus_lab_camera_ids"
        const val EXTRA_SELECTED_CAMERA_ID = "focus_lab_selected_camera_id"
    }

    private lateinit var preview: TextureView
    private lateinit var previewOverlay: FocusPeakingOverlay
    private lateinit var peakingToggleButton: Button
    private lateinit var peakingSensitivityText: TextView
    private lateinit var peakingSensitivitySeek: SeekBar
    private lateinit var cameraSpinner: Spinner
    private lateinit var zoomText: TextView
    private lateinit var zoomSeek: SeekBar
    private lateinit var zoomResetButton: Button
    private lateinit var zoom2xButton: Button
    private lateinit var zoom4xButton: Button
    private lateinit var zoomMaxButton: Button
    private lateinit var capabilityText: TextView
    private lateinit var statusText: TextView
    private lateinit var lensText: TextView
    private lateinit var metricText: TextView
    private lateinit var afText: TextView
    private lateinit var distanceText: TextView
    private lateinit var distanceSeek: SeekBar
    private lateinit var sweepButton: Button
    private lateinit var stopButton: Button
    private lateinit var chart: FocusChartView
    private lateinit var reportText: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private lateinit var cameraManager: CameraManager

    private var cameraIds: List<String> = emptyList()
    private var selectedCameraId: String? = null
    private var characteristics: CameraCharacteristics? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var imageReader: ImageReader? = null
    private var requestBuilder: CaptureRequest.Builder? = null

    private var previewSizeLabel = "—"
    private var yuvAnalysisAvailable = false
    private var manualFocusMaxDiopters = 0f
    private var focusDistanceCalibration: Int? = null
    private var manualFocusAvailable = false
    private var zoomRatioRequestSupported = false
    private var zoomMinRatio = 1f
    private var zoomMaxRatio = 1f
    private var zoomAvailable = false
    @Volatile private var lastRequestedZoomRatio = 1f
    @Volatile private var lastReportedZoomRatio: Float? = null
    private var lastLoggedZoomTuple: String? = null
    @Volatile private var peakingEnabled = false
    @Volatile private var peakingSensitivity = 55
    private var activityResumed = false
    private var openGeneration = 0
    private var afModes = intArrayOf()
    private var isLogicalCamera = false
    private var physicalCameraIds: Set<String> = emptySet()
    private var activePhysicalId: String? = null
    private var activePhysicalIdResultAvailable = false
    private var lastLoggedFocusTuple: String? = null
    private var lastLoggedAfStateKey: String? = null
    private var lastLoggedLensStateKey: String? = null
    private var afMetricWindowActive = false
    private var afMetricWindowKey: String? = null
    private var afMetricLastSettledKey: String? = null
    private var afMetricWindowZoom = 1f
    private var afMetricWindowMode: Int? = null
    private var afMetricWindowState: Int? = null
    private var afMetricWindowPhysicalId: String? = null
    private var afMetricWindowTimestampNs = -1L
    private val afMetricWindowSamples = ArrayList<FocusMetric>(5)
    @Volatile private var lastLensState: Int? = null
    @Volatile private var lastAfState: Int? = null
    @Volatile private var lastReportedFocus: Float? = null
    @Volatile private var lastRequestedFocus: Float? = null
    @Volatile private var lastMetric: FocusMetric? = null
    @Volatile private var lastMetricAt = 0L
    private var imageFrameCount = 0
    private var currentModeLabel = "Camera default"

    private var sweeping = false
    private var sweepSampling = false
    private var sweepIndex = 0
    private val sweepPositions = 9
    private val sweepSamples = ArrayList<FocusMetric>()
    private val sweepPoints = ArrayList<FocusPoint>()
    private var sweepStartedAt = 0L
    private var sweepGeneration = 0
    private var sweepCurrentTarget = 0f
    private var sweepPositionResultCount = 0
    private var sweepPositionMovingFrames = 0
    private var sweepPositionStationaryFrames = 0
    private var sweepPositionConsecutiveStationary = 0
    private var sweepPositionMatchingFocusFrames = 0
    private var sweepPositionOutOfToleranceFrames = 0
    private var sweepPositionConsecutiveSettledFrames = 0
    private var sweepPositionStableTimestampNs = -1L
    private var sweepPositionStableFocus: Float? = null
    private var sweepPositionReturnedMin = Float.POSITIVE_INFINITY
    private var sweepPositionReturnedMax = Float.NEGATIVE_INFINITY
    private val sweepPositionActivePhysicalIds = linkedSetOf<String>()
    private var sweepBestPoint: FocusPoint? = null

    private val report = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        cameraThread = HandlerThread("FocusLabCamera").apply { start() }
        cameraHandler = Handler(cameraThread!!.looper)

        cameraIds = intent.getStringArrayListExtra(EXTRA_CAMERA_IDS)?.toList()
            ?.distinct()
            .orEmpty()
            .ifEmpty {
                try {
                    (cameraManager.cameraIdList.toList() + (0..5).map(Int::toString)).distinct()
                } catch (_: Exception) {
                    emptyList()
                }
            }
        selectedCameraId = intent.getStringExtra(EXTRA_SELECTED_CAMERA_ID)
            ?.takeIf { it in cameraIds }
            ?: cameraIds.firstOrNull()

        try {
            buildUi()
            refreshCameraOptions()
        } catch (error: Throwable) {
            Log.e("FocusLab", "Focus Lab initialization failed", error)
            showInitializationError(error)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(18))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backButton = Button(this).apply {
            text = "Voltar"
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = "FOCUS LAB"
            textSize = 20f
            setPadding(dp(10), 0, 0, 0)
            setTextColor(Color.BLACK)
        }
        header.addView(backButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        preview = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    try {
                        openSelectedCamera()
                    } catch (error: Throwable) {
                        reportRuntimeError("Preview surface initialization failed", error)
                    }
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    closeCamera()
                    return true
                }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
            }
        }
        val previewContainer = FrameLayout(this)
        previewContainer.addView(
            preview,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        previewOverlay = FocusPeakingOverlay(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        previewContainer.addView(
            previewOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.addView(previewContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)))

        root.addView(sectionTitle("CÂMERA DO PREVIEW"))
        cameraSpinner = Spinner(this)
        root.addView(cameraSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(sectionTitle("ZOOM DO PREVIEW"))
        zoomText = bodyText("Zoom: aguardando capacidades da câmera…")
        root.addView(zoomText)
        zoomSeek = SeekBar(this).apply {
            max = 1000
            progress = 0
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && zoomAvailable) {
                        zoomText.text = "Zoom selecionado: " + formatZoomRatio(zoomProgressToRatio(progress))
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (zoomAvailable) applyZoom(zoomProgressToRatio(zoomSeek.progress))
                }
            })
        }
        root.addView(zoomSeek)
        val zoomPresets = horizontalButtons()
        zoomResetButton = Button(this).apply {
            text = "BASE"
            isEnabled = false
            setOnClickListener { setZoomPreset(zoomMinRatio) }
        }
        zoom2xButton = Button(this).apply {
            text = "2×"
            isEnabled = false
            setOnClickListener { setZoomPreset(2f) }
        }
        zoom4xButton = Button(this).apply {
            text = "4×"
            isEnabled = false
            setOnClickListener { setZoomPreset(4f) }
        }
        zoomMaxButton = Button(this).apply {
            text = "MAX"
            isEnabled = false
            setOnClickListener { setZoomPreset(zoomMaxRatio) }
        }
        zoomPresets.addView(zoomResetButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        zoomPresets.addView(zoom2xButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        zoomPresets.addView(zoom4xButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        zoomPresets.addView(zoomMaxButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(zoomPresets)

        peakingToggleButton = Button(this).apply {
            text = "Focus peaking: OFF"
            isEnabled = false
            setOnClickListener {
                peakingEnabled = !peakingEnabled
                previewOverlay.visibility = if (peakingEnabled) View.VISIBLE else View.GONE
                text = if (peakingEnabled) "Focus peaking: ON" else "Focus peaking: OFF"
                if (!peakingEnabled) previewOverlay.setPoints(FloatArray(0))
                setStatus(if (peakingEnabled) "Focus peaking ativo. As bordas destacadas são uma ajuda visual, não uma medição calibrada." else "Focus peaking desativado.")
            }
        }
        root.addView(peakingToggleButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        peakingSensitivityText = bodyText("Sensibilidade do focus peaking: 55%")
        root.addView(peakingSensitivityText)
        peakingSensitivitySeek = SeekBar(this).apply {
            max = 100
            progress = peakingSensitivity
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    peakingSensitivity = progress.coerceIn(0, 100)
                    peakingSensitivityText.text = "Sensibilidade do focus peaking: " + peakingSensitivity + "% • maior = mais bordas destacadas"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        root.addView(peakingSensitivitySeek)

        statusText = bodyText("Aguardando câmera…")
        root.addView(statusText)
        capabilityText = bodyText("Lendo capacidades de foco…")
        root.addView(capabilityText)

        val manualTitle = sectionTitle("CONTROLE MANUAL")
        root.addView(manualTitle)
        distanceText = bodyText("Posição: —")
        root.addView(distanceText)
        distanceSeek = SeekBar(this).apply {
            max = 1000
            progress = 0
            isEnabled = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) updateDistanceLabel(progressToDiopters(progress))
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    if (manualFocusAvailable) applyManualFocus(progressToDiopters(distanceSeek.progress))
                }
            })
        }
        root.addView(distanceSeek)

        val manualRow = horizontalButtons()
        val applyManualButton = Button(this).apply {
            text = "Ativar foco manual"
            setOnClickListener {
                if (manualFocusAvailable) applyManualFocus(progressToDiopters(distanceSeek.progress))
                else setStatus("Esta câmera não anunciou uma faixa de foco manual utilizável.")
            }
        }
        val infinityButton = Button(this).apply {
            text = "Infinito"
            setOnClickListener {
                if (manualFocusAvailable) {
                    distanceSeek.progress = 0
                    applyManualFocus(0f)
                }
            }
        }
        manualRow.addView(applyManualButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        manualRow.addView(infinityButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(manualRow)

        val afTitle = sectionTitle("AUTOFOCUS NATIVO")
        root.addView(afTitle)
        afText = bodyText("AF state: —")
        root.addView(afText)
        val afRow = horizontalButtons()
        val afOnceButton = Button(this).apply {
            text = "AF único"
            setOnClickListener { triggerSingleAf() }
        }
        val afContinuousButton = Button(this).apply {
            text = "AF contínuo"
            setOnClickListener { enableContinuousAf() }
        }
        afRow.addView(afOnceButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        afRow.addView(afContinuousButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(afRow)

        val analysisTitle = sectionTitle("ANÁLISE DE NITIDEZ")
        root.addView(analysisTitle)
        metricText = bodyText("Tenengrad: —   •   Modified Laplacian: —")
        root.addView(metricText)
        chart = FocusChartView(this)
        root.addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)))

        val sweepRow = horizontalButtons()
        sweepButton = Button(this).apply {
            text = "Executar sweep (9 posições)"
            isEnabled = false
            setOnClickListener { confirmAndStartSweep() }
        }
        stopButton = Button(this).apply {
            text = "Parar"
            isEnabled = false
            setOnClickListener { stopSweep("Sweep interrompido pelo usuário.", restoreBest = false) }
        }
        sweepRow.addView(sweepButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        sweepRow.addView(stopButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(sweepRow)

        val resultsTitle = sectionTitle("RESULTADOS DO TESTE")
        root.addView(resultsTitle)
        lensText = bodyText("Lente: —")
        root.addView(lensText)
        reportText = bodyText("Nenhum teste executado.")
        reportText.typeface = android.graphics.Typeface.MONOSPACE
        root.addView(reportText)

        val copyButton = Button(this).apply {
            text = "Copiar relatório"
            setOnClickListener { copyReport() }
        }
        root.addView(copyButton)

        val disclaimer = bodyText("A escala de foco pode ser uma unidade não calibrada da HAL: 0 é o extremo distante e o limite anunciado é o extremo próximo. Focus peaking destaca bordas de contraste para ajudar visualmente; não mede distância nem substitui a confirmação de nitidez. O sweep descarta posições que não estabilizam no alvo. Não há gravação de fotos.")
        disclaimer.setTextColor(Color.DKGRAY)
        root.addView(disclaimer)

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        cameraSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in cameraIds.indices) {
                    val newId = cameraIds[position]
                    if (newId != selectedCameraId) {
                        selectedCameraId = newId
                        openSelectedCamera()
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun refreshCameraOptions() {
        val labels = cameraIds.map { id ->
            val c = try { cameraManager.getCameraCharacteristics(id) } catch (_: Exception) { null }
            val facing = when (c?.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "Traseira"
                CameraCharacteristics.LENS_FACING_FRONT -> "Frontal"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "Externa"
                else -> "Desconhecida"
            }
            val logical = c?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
            "ID " + id + " • " + facing + (if (logical) " • lógica" else "")
        }
        cameraSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val selectedIndex = cameraIds.indexOf(selectedCameraId).coerceAtLeast(0)
        if (labels.isNotEmpty()) cameraSpinner.setSelection(selectedIndex, false)
        cameraSpinner.isEnabled = cameraIds.size > 1
        if (cameraIds.isEmpty()) setStatus("Nenhuma câmera candidata foi recebida do preview principal.")
    }

    private fun openSelectedCamera() {
        val id = selectedCameraId ?: return
        if (!activityResumed || !preview.isAvailable) return
        if (sweeping) stopSweep("Câmera alterada; sweep cancelado.", restoreBest = false)
        closeCamera()
        peakingEnabled = false
        previewOverlay.visibility = View.GONE
        previewOverlay.setPoints(FloatArray(0))
        peakingToggleButton.text = "Focus peaking: OFF"
        peakingToggleButton.isEnabled = false
        peakingSensitivitySeek.isEnabled = false
        val generation = ++openGeneration

        val callbackHandler = cameraHandler ?: return
        val c = try {
            cameraManager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            setStatus("Não foi possível ler ID " + id + ": " + e.javaClass.simpleName + ": " + e.message)
            return
        }
        characteristics = c
        readFocusCapabilities(c, id)

        val streamMap = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val previewSizes = streamMap?.getOutputSizes(SurfaceTexture::class.java)
        val yuvSizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888)
        val previewSize = previewSizes
            ?.filter { it.width <= 1920 && it.height <= 1080 }
            ?.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) }
            ?: previewSizes?.minByOrNull { abs(it.width - 1280) + abs(it.height - 720) }

        if (previewSize == null) {
            setStatus("ID " + id + " não anuncia uma saída de preview TextureView.")
            return
        }
        previewSizeLabel = previewSize.width.toString() + "×" + previewSize.height
        val texture = preview.surfaceTexture ?: return
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)

        setStatus("Abrindo câmera ID " + id + "…")
        try {
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (generation != openGeneration || selectedCameraId != id || !activityResumed || !preview.isAvailable) {
                        device.close()
                        return
                    }
                    camera = device
                    try {
                        configureSession(device, previewSize, yuvSizes, allowYuv = true)
                    } catch (error: Throwable) {
                        reportRuntimeError("Camera session configuration failed", error)
                        try { device.close() } catch (_: Exception) {}
                        if (camera === device) camera = null
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    if (camera === device) {
                        camera = null
                        setStatus("Câmera ID " + id + " desconectada.")
                    }
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    if (camera === device) camera = null
                    setStatus("Falha ao abrir ID " + id + " (CameraDevice error " + error + ").")
                }
            }, callbackHandler)
        } catch (e: Exception) {
            setStatus("Não foi possível abrir ID " + id + ": " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun readFocusCapabilities(c: CameraCharacteristics, id: String) {
        manualFocusMaxDiopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        focusDistanceCalibration = c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
        val calibration = when (focusDistanceCalibration) {
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "CALIBRATED"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "APPROXIMATE"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "UNCALIBRATED"
            else -> "indisponível"
        }
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val manualSensor = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        isLogicalCamera = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
        physicalCameraIds = c.physicalCameraIds
        activePhysicalIdResultAvailable = android.os.Build.VERSION.SDK_INT >= 29 &&
            (c.availableCaptureResultKeys?.any {
                it.name == CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID.name
            } == true)
        val physicalRequestKeys = c.availablePhysicalCameraRequestKeys.orEmpty()
        val physicalFocusRequestAvailable = physicalRequestKeys.any {
            it.name == CaptureRequest.LENS_FOCUS_DISTANCE.name
        }

        val zoomRatioRange = if (android.os.Build.VERSION.SDK_INT >= 30) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else null
        zoomRatioRequestSupported = zoomRatioRange != null
        zoomMinRatio = if (zoomRatioRange != null) max(1f, zoomRatioRange.lower) else 1f
        zoomMaxRatio = zoomRatioRange?.upper
            ?: (c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)
        if (zoomMaxRatio < zoomMinRatio) zoomMaxRatio = zoomMinRatio
        zoomAvailable = zoomMaxRatio > zoomMinRatio + 0.01f &&
            (zoomRatioRequestSupported || c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) != null)
        lastRequestedZoomRatio = zoomMinRatio
        lastReportedZoomRatio = null
        lastLoggedZoomTuple = null
        zoomSeek.progress = 0
        zoomSeek.isEnabled = zoomAvailable
        zoomResetButton.isEnabled = zoomAvailable
        zoomResetButton.text = "BASE"
        zoom2xButton.isEnabled = zoomAvailable && zoomMaxRatio >= 2f
        zoom4xButton.isEnabled = zoomAvailable && zoomMaxRatio >= 4f
        zoomMaxButton.isEnabled = zoomAvailable
        updateZoomReadout()
        // A positive range advertises a movable lens. The actual actuator response
        // is verified from CaptureResult during manual focus and sweep tests.
        manualFocusAvailable = manualFocusMaxDiopters > 0f
        distanceSeek.progress = 0
        sweepButton.isEnabled = false
        currentModeLabel = "Camera default"
        val fixedOrUnknown = if (manualFocusMaxDiopters <= 0f) "Foco fixo ou faixa não anunciada" else "Faixa manual anunciada"
        val afLabel = afModes.joinToString { afModeName(it) }.ifEmpty { "nenhum modo AF anunciado" }

        val focusRangeLabel = if (manualFocusMaxDiopters > 0f) formatFocusValue(manualFocusMaxDiopters) else "0 / indisponível"
        val manualLabel = if (manualFocusAvailable) "candidato (será testado na prática)" else fixedOrUnknown
        capabilityText.text =
            "CÂMERA ID " + id + "\n" +
            "Faixa de foco anunciada: " + focusRangeLabel + "\n" +
            "Calibração de distância: " + calibration + "\n" +
            "MANUAL_SENSOR: " + manualSensor + "\n" +
            "Logical multi-camera: " + isLogicalCamera + "\n" +
            "Physical IDs: " + physicalCameraIds.joinToString().ifEmpty { "(none)" } + "\n" +
            "Active physical ID result: " + activePhysicalIdResultAvailable + "\n" +
            "Physical LENS_FOCUS_DISTANCE override: " + physicalFocusRequestAvailable + "\n" +
            "LENS_FOCUS_DISTANCE: validado por CaptureResult durante o teste" + "\n" +
            "Controle manual: " + manualLabel + "\n" +
            "Zoom control: " + (if (zoomRatioRequestSupported) "CONTROL_ZOOM_RATIO" else "SCALER_CROP_REGION") + "\n" +
            "Zoom range: " + formatZoomRatio(zoomMinRatio) + " – " + formatZoomRatio(zoomMaxRatio) + "\n" +
            "Modos AF: " + afLabel

        distanceSeek.isEnabled = manualFocusAvailable
        sweepButton.isEnabled = manualFocusAvailable
        if (manualFocusAvailable) {
            updateDistanceLabel(0f)
            setStatus("ID " + id + " anuncia foco manual. Ainda precisamos validar a resposta física da lente.")
        } else {
            distanceText.text = "Foco manual indisponível segundo os metadados."
            setStatus("ID " + id + " não anunciou todos os requisitos para foco manual.")
        }

        afText.text = "AF state: aguardando preview"
        lensText.text = "Lente: solicitada — • retornada — • estado —"
        imageFrameCount = 0
        lastMetric = null
        lastRequestedFocus = null
        lastReportedFocus = null
        lastLensState = null
        lastAfState = null
        lastLoggedFocusTuple = null
        lastLoggedAfStateKey = null
        lastLoggedLensStateKey = null
        cancelAfMetricWindow(resetSettledKey = true)
        activePhysicalId = null
        report.appendLine("=== Câmera ID " + id + " ===")
        report.appendLine("LENS_INFO_MINIMUM_FOCUS_DISTANCE=" + manualFocusMaxDiopters)
        report.appendLine("Focus distance calibration=" + calibration + " • unit=" + focusUnitLabel())
        report.appendLine("MANUAL_SENSOR=" + manualSensor)
        report.appendLine("Logical multi-camera=" + isLogicalCamera)
        report.appendLine("Physical IDs=" + physicalCameraIds.joinToString().ifEmpty { "(none)" })
        report.appendLine("Active physical ID result key available=" + activePhysicalIdResultAvailable)
        report.appendLine("Physical LENS_FOCUS_DISTANCE override available=" + physicalFocusRequestAvailable)
        report.appendLine("LENS_FOCUS_DISTANCE request key=runtime validation (CaptureResult)")
        report.appendLine("AF modes=" + afLabel)
        report.appendLine("Zoom control=" + if (zoomRatioRequestSupported) "CONTROL_ZOOM_RATIO" else "SCALER_CROP_REGION")
        report.appendLine("Zoom range=" + formatZoomRatio(zoomMinRatio) + "… " + formatZoomRatio(zoomMaxRatio))
        updateReportText()
    }

    private fun configureSession(
        device: CameraDevice,
        previewSize: android.util.Size,
        yuvSizes: Array<android.util.Size>?,
        allowYuv: Boolean
    ) {
        val texture = preview.surfaceTexture ?: return
        val surface = Surface(texture)
        previewSurface = surface
        val yuvSize = if (allowYuv && !yuvSizes.isNullOrEmpty()) {
            val candidates = yuvSizes.filter { it.width <= 1280 && it.height <= 960 }.ifEmpty { yuvSizes.toList() }
            val previewAspect = previewSize.width.toFloat() / previewSize.height.toFloat()
            val sameAspect = candidates.filter {
                abs(it.width.toFloat() / it.height.toFloat() - previewAspect) <= 0.04f
            }
            (sameAspect.ifEmpty { candidates })
                .minByOrNull { abs(it.width - 640) + abs(it.height - 360) }
        } else null
        val reader: ImageReader? = if (yuvSize != null) {
            ImageReader.newInstance(yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 3)
        } else null
        if (reader != null) {
            imageReader = reader
            reader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
                try {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastMetricAt >= 120L) {
                        lastMetricAt = now
                        val analysis = FocusMetrics.calculate(image, peakingSensitivity, peakingEnabled)
                        val imageTimestampNs = image.timestamp
                        mainHandler.post {
                            try {
                                onFocusAnalysis(analysis, imageTimestampNs)
                            } catch (error: Throwable) {
                                reportRuntimeError("YUV analysis UI callback failed", error)
                            }
                        }
                    }
                } catch (e: Exception) {
                    mainHandler.post { setStatus("Falha na análise YUV: " + e.javaClass.simpleName + ": " + e.message) }
                } finally {
                    image.close()
                }
            }, cameraHandler)
        }

        val outputs = if (reader != null) listOf(surface, reader.surface) else listOf(surface)
        try {
            device.createCaptureSession(outputs, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(newSession: CameraCaptureSession) {
                    if (camera !== device || selectedCameraId == null) {
                        newSession.close()
                        return
                    }
                    session = newSession
                    yuvAnalysisAvailable = reader != null
                    mainHandler.post {
                        // Camera2 invokes this callback on FocusLabCamera. Every View
                        // mutation must be marshalled back to the main/UI thread.
                        if (isFinishing || isDestroyed || camera !== device || session !== newSession) {
                            return@post
                        }
                        sweepButton.isEnabled = manualFocusAvailable && yuvAnalysisAvailable
                        peakingToggleButton.isEnabled = yuvAnalysisAvailable
                        peakingSensitivitySeek.isEnabled = yuvAnalysisAvailable
                        if (!yuvAnalysisAvailable) {
                            peakingEnabled = false
                            previewOverlay.visibility = View.GONE
                            previewOverlay.setPoints(FloatArray(0))
                            peakingToggleButton.text = "Focus peaking indisponível (sem YUV)"
                            metricText.text = "Análise de nitidez indisponível: HAL não anunciou saída YUV."
                        } else {
                            peakingToggleButton.text = if (peakingEnabled) "Focus peaking: ON" else "Focus peaking: OFF"
                            metricText.text = "Aguardando quadros YUV para calcular nitidez…"
                            report.appendLine("YUV analysis output: enabled")
                            report.appendLine("YUV analysis size: " + yuvSize?.width + "×" + yuvSize?.height)
                            updateReportText()
                        }
                    }
                    try {
                        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        builder.addTarget(surface)
                        if (reader != null) builder.addTarget(reader.surface)
                        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        val defaultAf = when {
                            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                            afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) -> CaptureRequest.CONTROL_AF_MODE_AUTO
                            else -> CaptureRequest.CONTROL_AF_MODE_OFF
                        }
                        builder.set(CaptureRequest.CONTROL_AF_MODE, defaultAf)
                        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                        applyZoomToBuilder(builder, lastRequestedZoomRatio)
                        requestBuilder = builder
                        currentModeLabel = "AF: " + afModeName(defaultAf)
                        newSession.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
                        setStatus("Preview ID " + selectedCameraId + " • " + previewSizeLabel + if (reader != null) " • YUV ativo" else " • somente preview")
                    } catch (e: Exception) {
                        setStatus("Falha ao iniciar preview/teste: " + e.javaClass.simpleName + ": " + e.message)
                    }
                }

                override fun onConfigureFailed(failedSession: CameraCaptureSession) {
                    failedSession.close()
                    if (reader != null && camera === device) {
                        mainHandler.post {
                            report.appendLine("YUV preview+analysis session: HAL rejected; falling back to preview-only.")
                            updateReportText()
                            closeImageReader()
                            try { previewSurface?.release() } catch (_: Exception) {}
                            previewSurface = null
                            metricText.text = "HAL recusou preview + YUV. Testes de AF e resposta manual continuam disponíveis."
                            configureSession(device, previewSize, yuvSizes, allowYuv = false)
                        }
                    } else {
                        mainHandler.post { setStatus("HAL recusou a sessão de preview da câmera ID " + selectedCameraId + ".") }
                    }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            if (reader != null) {
                closeImageReader()
                if (allowYuv) {
                    try { previewSurface?.release() } catch (_: Exception) {}
                    previewSurface = null
                    configureSession(device, previewSize, yuvSizes, allowYuv = false)
                    return
                }
            }
            setStatus("Não foi possível configurar a sessão: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            captureSession: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val lensState = result.get(CaptureResult.LENS_STATE)
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val reportedFocus = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
            val requestedFocus = request.get(CaptureRequest.LENS_FOCUS_DISTANCE)
            val afMode = request.get(CaptureRequest.CONTROL_AF_MODE)
            val requestedZoom = if (zoomRatioRequestSupported && android.os.Build.VERSION.SDK_INT >= 30) {
                try { request.get(CaptureRequest.CONTROL_ZOOM_RATIO) } catch (_: Exception) { null }
            } else {
                zoomRatioFromCrop(request.get(CaptureRequest.SCALER_CROP_REGION)) ?: lastRequestedZoomRatio
            }
            val reportedZoom = if (zoomRatioRequestSupported && android.os.Build.VERSION.SDK_INT >= 30) {
                try { result.get(CaptureResult.CONTROL_ZOOM_RATIO) } catch (_: Exception) { null }
            } else {
                zoomRatioFromCrop(result.get(CaptureResult.SCALER_CROP_REGION))
            }
            val activeId = if (activePhysicalIdResultAvailable && android.os.Build.VERSION.SDK_INT >= 29) {
                try { result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) } catch (_: Exception) { null }
            } else null

            lastLensState = lensState
            lastAfState = afState
            lastReportedFocus = reportedFocus
            if (reportedZoom != null) lastReportedZoomRatio = reportedZoom
            mainHandler.post {
                if (activeId != null) activePhysicalId = activeId

                if (requestedZoom != null) {
                    val zoomTuple = requestedZoom.toString() + "|" + reportedZoom.toString() + "|" + activeId
                    if (zoomTuple != lastLoggedZoomTuple) {
                        report.appendLine(
                            "Zoom result frame=" + result.frameNumber +
                                " • requested=" + formatZoomRatio(requestedZoom) +
                                " • returned=" + (reportedZoom?.let { formatZoomRatio(it) } ?: "not reported") +
                                " • activePhysicalId=" + (activeId ?: "not reported")
                        )
                        lastLoggedZoomTuple = zoomTuple
                    }
                }

                // LENS_FOCUS_DISTANCE is not a manual command while an AF mode is active.
                // Some HALs return the default request value (often 0) even as AF moves the lens.
                // Only call it "requested" when AF is explicitly OFF.
                if (afMode == CaptureRequest.CONTROL_AF_MODE_OFF && requestedFocus != null) {
                    val focusTuple = requestedFocus.toString() + "|" +
                        reportedFocus.toString() + "|" + lensState.toString() + "|" + activeId
                    if (focusTuple != lastLoggedFocusTuple) {
                        report.appendLine(
                            "Manual focus result frame=" + result.frameNumber +
                                " • requested=" + formatFocusValue(requestedFocus) +
                                " • returned=" + (reportedFocus?.let { formatFocusValue(it) } ?: "not reported") +
                                " • lensState=" + lensStateName(lensState) +
                                " • activePhysicalId=" + (activeId ?: "not reported")
                        )
                        lastLoggedFocusTuple = focusTuple
                    }
                }

                // During AF, keep the report compact: record lens state changes,
                // not every tiny per-frame focus-distance fluctuation.
                if (afMode != null && afMode != CaptureRequest.CONTROL_AF_MODE_OFF && lensState != null) {
                    val lensKey = afMode.toString() + "|" + requestedZoom + "|" + activeId + "|" + lensState
                    if (lensKey != lastLoggedLensStateKey) {
                        report.appendLine(
                            "AF lens state: " + lensStateName(lensState) +
                                " • mode=" + afModeName(afMode) +
                                " • zoom=" + (requestedZoom?.let { formatZoomRatio(it) } ?: "not reported") +
                                " • reportedFocus=" + (reportedFocus?.let { formatFocusValue(it) } ?: "not reported") +
                                " • activePhysicalId=" + (activeId ?: "not reported")
                        )
                        lastLoggedLensStateKey = lensKey
                    }
                }

                if (afState != null) {
                    val afStateKey = afMode.toString() + "|" + requestedZoom + "|" + activeId + "|" + afState
                    if (afStateKey != lastLoggedAfStateKey) {
                        report.appendLine(
                            "AF state: " + afStateName(afState) +
                                " • mode=" + (afMode?.let { afModeName(it) } ?: "not reported") +
                                " • zoom=" + (requestedZoom?.let { formatZoomRatio(it) } ?: "not reported") +
                                " • reportedFocus=" + (reportedFocus?.let { formatFocusValue(it) } ?: "not reported") +
                                " • lensState=" + lensStateName(lensState) +
                                " • activePhysicalId=" + (activeId ?: "not reported")
                        )
                        lastLoggedAfStateKey = afStateKey
                    }
                }

                if (afMode != null && afMode != CaptureRequest.CONTROL_AF_MODE_OFF &&
                    requestedZoom != null && yuvAnalysisAvailable
                ) {
                    val isScanning = afState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
                        lensState == CaptureResult.LENS_STATE_MOVING
                    if (isScanning) {
                        cancelAfMetricWindow(resetSettledKey = true)
                    } else if (
                        lensState == CaptureResult.LENS_STATE_STATIONARY &&
                        (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                            afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                            afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED)
                    ) {
                        val metricKey = afMode.toString() + "|" + requestedZoom + "|" + activeId + "|" + afState
                        if (!afMetricWindowActive && metricKey != afMetricLastSettledKey) {
                            startAfMetricWindow(
                                metricKey,
                                requestedZoom,
                                afMode,
                                afState,
                                activeId,
                                result.get(CaptureResult.SENSOR_TIMESTAMP)
                            )
                        }
                    }
                } else if (afMode == CaptureRequest.CONTROL_AF_MODE_OFF) {
                    cancelAfMetricWindow(resetSettledKey = true)
                }

                if (sweeping && requestedFocus != null &&
                    abs(requestedFocus - sweepCurrentTarget) <= 0.001f &&
                    afMode == CaptureRequest.CONTROL_AF_MODE_OFF
                ) {
                    recordSweepCaptureResult(
                        reportedFocus,
                        lensState,
                        activeId,
                        result.get(CaptureResult.SENSOR_TIMESTAMP)
                    )
                }
                updateLensReadout()
                updateZoomReadout()
                updateReportText()
            }
        }

        override fun onCaptureFailed(
            captureSession: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            mainHandler.post {
                val reason = when (failure.reason) {
                    CaptureFailure.REASON_FLUSHED -> "FLUSHED (abortCaptures/cancelamento da sessão)"
                    CaptureFailure.REASON_ERROR -> "ERROR (frame descartado pelo framework)"
                    else -> "UNKNOWN(" + failure.reason + ")"
                }
                val requested = request.get(CaptureRequest.LENS_FOCUS_DISTANCE)
                    ?.let { formatFocusValue(it) } ?: "not set"
                report.appendLine(
                    "Capture failure: " + reason +
                        " • frame=" + failure.frameNumber +
                        " • sequence=" + failure.sequenceId +
                        " • wasImageCaptured=" + failure.wasImageCaptured() +
                        " • requestedFocus=" + requested
                )
                updateReportText()
            }
        }
    }

    private fun sweepFocusTolerance(): Float = max(0.08f, manualFocusMaxDiopters * 0.01f)

    private fun recordSweepCaptureResult(
        reportedFocus: Float?,
        lensState: Int?,
        activeId: String?,
        sensorTimestampNs: Long?
    ) {
        sweepPositionResultCount++
        if (reportedFocus != null) {
            sweepPositionReturnedMin = min(sweepPositionReturnedMin, reportedFocus)
            sweepPositionReturnedMax = max(sweepPositionReturnedMax, reportedFocus)
        }
        if (activeId != null) sweepPositionActivePhysicalIds.add(activeId)

        if (lensState == CaptureResult.LENS_STATE_MOVING) {
            sweepPositionMovingFrames++
            sweepPositionConsecutiveStationary = 0
        } else if (lensState == CaptureResult.LENS_STATE_STATIONARY) {
            sweepPositionStationaryFrames++
            sweepPositionConsecutiveStationary++
        } else {
            sweepPositionConsecutiveStationary = 0
        }

        val focusMatchesTarget = reportedFocus != null &&
            abs(reportedFocus - sweepCurrentTarget) <= sweepFocusTolerance()
        if (!focusMatchesTarget) {
            sweepPositionOutOfToleranceFrames++
            sweepPositionConsecutiveSettledFrames = 0
            sweepPositionStableTimestampNs = -1L
            sweepPositionStableFocus = null
            return
        }

        sweepPositionMatchingFocusFrames++
        if (lensState == CaptureResult.LENS_STATE_MOVING) {
            sweepPositionConsecutiveSettledFrames = 0
            sweepPositionStableTimestampNs = -1L
            sweepPositionStableFocus = null
            return
        }
        sweepPositionConsecutiveSettledFrames++
        sweepPositionStableFocus = reportedFocus
        if (sweepPositionConsecutiveSettledFrames == 3) {
            // Camera2 SENSOR_TIMESTAMP shares the image timestamp timebase.
            // A negative sentinel means the HAL omitted it, so only result-based gating is possible.
            sweepPositionStableTimestampNs = sensorTimestampNs ?: -1L
        }
    }

    private fun onFocusAnalysis(analysis: FocusAnalysis, imageTimestampNs: Long) {
        val metric = analysis.metric
        lastMetric = metric
        imageFrameCount++
        metricText.text = String.format(
            "Tenengrad: %.4f   •   Modified Laplacian: %.4f   •   frames: %d",
            metric.tenengrad,
            metric.modifiedLaplacian,
            imageFrameCount
        )
        if (peakingEnabled) previewOverlay.setPoints(analysis.peakingPoints)

        if (afMetricWindowActive &&
            (afMetricWindowTimestampNs < 0L || imageTimestampNs >= afMetricWindowTimestampNs)
        ) {
            afMetricWindowSamples.add(metric)
            if (afMetricWindowSamples.size >= 5) {
                val count = afMetricWindowSamples.size.toFloat()
                val meanTenengrad = afMetricWindowSamples.sumOf { it.tenengrad.toDouble() }.toFloat() / count
                val meanLaplacian = afMetricWindowSamples.sumOf { it.modifiedLaplacian.toDouble() }.toFloat() / count
                val metricSummary = String.format(
                    "AF sharpness • zoom=%s • mode=%s • state=%s • physicalId=%s • n=%d • Tenengrad=%.4f • ModifiedLaplacian=%.4f",
                    formatZoomRatio(afMetricWindowZoom),
                    afMetricWindowMode?.let { afModeName(it) } ?: "not reported",
                    afStateName(afMetricWindowState),
                    afMetricWindowPhysicalId ?: "not reported",
                    afMetricWindowSamples.size,
                    meanTenengrad,
                    meanLaplacian
                )
                report.appendLine(metricSummary)
                afMetricWindowActive = false
                afMetricWindowSamples.clear()
                afMetricWindowKey = null
                updateReportText()
            }
        }

        if (sweeping && sweepSampling) {
            val stableTimestamp = sweepPositionStableTimestampNs
            if (stableTimestamp < 0L || imageTimestampNs >= stableTimestamp) {
                sweepSamples.add(metric)
            }
        }
    }

    private fun startAfMetricWindow(
        key: String,
        zoom: Float,
        mode: Int,
        state: Int,
        physicalId: String?,
        sensorTimestampNs: Long?
    ) {
        afMetricWindowActive = true
        afMetricWindowKey = key
        afMetricLastSettledKey = key
        afMetricWindowZoom = zoom
        afMetricWindowMode = mode
        afMetricWindowState = state
        afMetricWindowPhysicalId = physicalId
        afMetricWindowTimestampNs = sensorTimestampNs ?: -1L
        afMetricWindowSamples.clear()
    }

    private fun cancelAfMetricWindow(resetSettledKey: Boolean) {
        afMetricWindowActive = false
        afMetricWindowKey = null
        afMetricWindowSamples.clear()
        afMetricWindowTimestampNs = -1L
        if (resetSettledKey) afMetricLastSettledKey = null
    }

    private fun updateLensReadout() {
        val requested = lastRequestedFocus?.let { formatFocusValue(it) } ?: "—"
        val returned = lastReportedFocus?.let { formatFocusValue(it) } ?: "—"
        val state = lensStateName(lastLensState)
        val physical = activePhysicalId?.let { " • physical ID " + it } ?: ""
        lensText.text = "Lente: solicitada " + requested + " • retornada " + returned + " • " + state + physical
        afText.text = "AF state: " + afStateName(lastAfState) + " • modo atual: " + currentModeLabel
    }

    private fun applyManualFocus(diopters: Float): Boolean {
        if (!manualFocusAvailable) {
            setStatus("Foco manual não disponível para esta câmera.")
            return false
        }
        val builder = requestBuilder
        val activeSession = session
        if (builder == null || activeSession == null) {
            setStatus("A sessão da câmera ainda não está pronta.")
            return false
        }
        val clamped = diopters.coerceIn(0f, manualFocusMaxDiopters)
        try {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            activeSession.capture(builder.build(), captureCallback, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, clamped)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            activeSession.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
            lastRequestedFocus = clamped
            currentModeLabel = "Manual"
            report.appendLine("Manual focus request: " + formatFocusValue(clamped))
            updateLensReadout()
            updateReportText()
            setStatus("Comando manual enviado: " + formatFocusValue(clamped) + ". Verifique a posição retornada e a imagem.")
            return true
        } catch (e: Exception) {
            report.appendLine("Manual focus request failed: " + e.javaClass.simpleName + ": " + e.message)
            updateReportText()
            setStatus("HAL recusou o foco manual: " + e.javaClass.simpleName + ": " + e.message)
            return false
        }
    }

    private fun triggerSingleAf() {
        val autoMode = when {
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) -> CaptureRequest.CONTROL_AF_MODE_AUTO
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO) -> CaptureRequest.CONTROL_AF_MODE_MACRO
            else -> {
                setStatus("Esta câmera não anunciou AF_AUTO nem AF_MACRO.")
                return
            }
        }
        val builder = requestBuilder
        val activeSession = session
        if (builder == null || activeSession == null) {
            setStatus("A sessão da câmera ainda não está pronta.")
            return
        }
        try {
            lastLoggedAfStateKey = null
            lastLoggedLensStateKey = null
            cancelAfMetricWindow(resetSettledKey = true)
            lastRequestedFocus = null
            builder.set(CaptureRequest.CONTROL_AF_MODE, autoMode)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            activeSession.capture(builder.build(), captureCallback, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            activeSession.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
            currentModeLabel = "AF único: " + afModeName(autoMode)
            report.appendLine("Triggered single AF using " + afModeName(autoMode) + " • zoom=" + formatZoomRatio(lastRequestedZoomRatio))
            setStatus("AF único disparado. Observe a transição do AF state e a imagem.")
        } catch (e: Exception) {
            report.appendLine("Single AF failed: " + e.javaClass.simpleName + ": " + e.message)
            updateReportText()
            setStatus("Falha no AF único: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun enableContinuousAf() {
        val mode = when {
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO) -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else -> {
                setStatus("Esta câmera não anunciou autofocus contínuo.")
                return
            }
        }
        val builder = requestBuilder
        val activeSession = session
        if (builder == null || activeSession == null) {
            setStatus("A sessão da câmera ainda não está pronta.")
            return
        }
        try {
            lastLoggedAfStateKey = null
            lastLoggedLensStateKey = null
            cancelAfMetricWindow(resetSettledKey = true)
            lastRequestedFocus = null
            builder.set(CaptureRequest.CONTROL_AF_MODE, mode)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            activeSession.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
            currentModeLabel = "AF contínuo: " + afModeName(mode)
            report.appendLine("Continuous AF enabled: " + afModeName(mode) + " • zoom=" + formatZoomRatio(lastRequestedZoomRatio))
            updateLensReadout()
            setStatus("AF contínuo habilitado. Observe se a lente se move e quando o AF state estabiliza.")
        } catch (e: Exception) {
            report.appendLine("Continuous AF failed: " + e.javaClass.simpleName + ": " + e.message)
            updateReportText()
            setStatus("Falha ao ativar AF contínuo: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun confirmAndStartSweep() {
        if (!manualFocusAvailable) {
            setStatus("Esta câmera não permite sweep manual segundo os metadados.")
            return
        }
        if (!yuvAnalysisAvailable) {
            setStatus("O sweep precisa de quadros YUV para medir nitidez; esta sessão não conseguiu abrir a saída YUV.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Executar focus sweep?")
            .setMessage(
                "A lente será movimentada por 9 posições ao longo de toda a faixa anunciada pela HAL. " +
                "A análise usa uma região central do preview YUV e não salva imagens. " +
                "Apoie o telefone e aponte para uma cena com detalhes."
            )
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Executar") { _, _ -> startSweep() }
            .show()
    }

    private fun startSweep() {
        if (sweeping) return
        val builder = requestBuilder
        if (builder == null || session == null) {
            setStatus("A sessão da câmera ainda não está pronta.")
            return
        }
        sweeping = true
        sweepSampling = false
        sweepIndex = 0
        sweepGeneration++
        sweepPoints.clear()
        sweepSamples.clear()
        sweepBestPoint = null
        chart.setPoints(emptyList())
        sweepButton.isEnabled = false
        stopButton.isEnabled = true
        report.appendLine(
            "Focus sweep started: " + sweepPositions + " positions, max=" +
                formatFocusValue(manualFocusMaxDiopters) + " • zoom=" + formatZoomRatio(lastRequestedZoomRatio)
        )
        updateReportText()
        setStatus("Iniciando sweep de foco…")
        runSweepPoint(sweepGeneration)
    }

    private fun runSweepPoint(generation: Int) {
        if (!sweeping || generation != sweepGeneration) return
        if (sweepIndex >= sweepPositions) {
            finishSweep(generation)
            return
        }
        val fraction = if (sweepPositions <= 1) 0f else sweepIndex.toFloat() / (sweepPositions - 1).toFloat()
        val diopters = manualFocusMaxDiopters * fraction
        sweepCurrentTarget = diopters
        sweepPositionResultCount = 0
        sweepPositionMovingFrames = 0
        sweepPositionStationaryFrames = 0
        sweepPositionConsecutiveStationary = 0
        sweepPositionMatchingFocusFrames = 0
        sweepPositionOutOfToleranceFrames = 0
        sweepPositionConsecutiveSettledFrames = 0
        sweepPositionStableTimestampNs = -1L
        sweepPositionStableFocus = null
        sweepPositionReturnedMin = Float.POSITIVE_INFINITY
        sweepPositionReturnedMax = Float.NEGATIVE_INFINITY
        sweepPositionActivePhysicalIds.clear()
        sweepSamples.clear()
        sweepSampling = false
        sweepStartedAt = SystemClock.elapsedRealtime()
        if (!applyManualFocus(diopters)) {
            stopSweep("Sweep cancelado porque a HAL não aceitou o comando de foco manual.", restoreBest = false)
            return
        }
        setStatus("Sweep: posição " + (sweepIndex + 1) + "/" + sweepPositions + " • " + formatFocusValue(diopters))

        waitForLensToSettle(generation, sweepStartedAt)
    }

    private fun waitForLensToSettle(generation: Int, startedAt: Long) {
        mainHandler.postDelayed({
            if (!sweeping || generation != sweepGeneration) return@postDelayed
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val settled = sweepPositionConsecutiveSettledFrames >= 3 &&
                sweepPositionStableFocus != null
            when {
                settled -> beginSweepSampling(generation)
                elapsed >= 2500L -> {
                    report.appendLine(
                        "Sweep point " + (sweepIndex + 1) + ": TIMEOUT — target=" +
                            formatFocusValue(sweepCurrentTarget) +
                            " • matchingFocusFrames=" + sweepPositionMatchingFocusFrames +
                            " • outOfToleranceFrames=" + sweepPositionOutOfToleranceFrames +
                            " • settleFrames=" + sweepPositionConsecutiveSettledFrames +
                            " • returned=" + if (sweepPositionReturnedMin.isFinite() && sweepPositionReturnedMax.isFinite())
                                formatFocusValue(sweepPositionReturnedMin) + "…" + formatFocusValue(sweepPositionReturnedMax)
                            else "not reported"
                    )
                    updateReportText()
                    sweepIndex++
                    runSweepPoint(generation)
                }
                else -> waitForLensToSettle(generation, startedAt)
            }
        }, 100L)
    }

    private fun beginSweepSampling(generation: Int) {
        if (!sweeping || generation != sweepGeneration) return
        sweepSamples.clear()
        sweepSampling = true
        mainHandler.postDelayed({
            if (!sweeping || generation != sweepGeneration) return@postDelayed
            sweepSampling = false
            val point = averageSweepSamples(lastRequestedFocus ?: 0f)
            if (point != null) {
                sweepPoints.add(point)
                chart.setPoints(sweepPoints.toList())
                val returnedRange = if (
                    sweepPositionReturnedMin.isFinite() && sweepPositionReturnedMax.isFinite()
                ) {
                    formatFocusValue(sweepPositionReturnedMin) + "…" + formatFocusValue(sweepPositionReturnedMax)
                } else "not reported"
                val activeIds = sweepPositionActivePhysicalIds.joinToString().ifEmpty { "not reported" }
                report.appendLine(
                    "Sweep point " + (sweepIndex + 1) + ": target=" + formatFocusValue(point.diopters) +
                        " • returned=" + returnedRange +
                        " • stableReturned=" + (sweepPositionStableFocus?.let { formatFocusValue(it) } ?: "not confirmed") +
                        " • resultFrames=" + sweepPositionResultCount +
                        " • matchingFocusFrames=" + sweepPositionMatchingFocusFrames +
                        " • outOfToleranceFrames=" + sweepPositionOutOfToleranceFrames +
                        " • movingFrames=" + sweepPositionMovingFrames +
                        " • stationaryFrames=" + sweepPositionStationaryFrames +
                        " • settleFrames=" + sweepPositionConsecutiveSettledFrames +
                        " • activePhysicalIds=" + activeIds +
                        String.format(" • Tenengrad %.5f • Modified Laplacian %.5f • metricSamples %d",
                            point.tenengrad, point.modifiedLaplacian, sweepSamples.size)
                )
            } else {
                report.appendLine("Sweep point " + (sweepIndex + 1) + ": no usable YUV metric samples")
            }
            updateReportText()
            sweepIndex++
            runSweepPoint(generation)
        }, 650L)
    }

    private fun averageSweepSamples(diopters: Float): FocusPoint? {
        if (sweepSamples.size < 3) return null
        val t = sweepSamples.map { it.tenengrad }.average().toFloat()
        val l = sweepSamples.map { it.modifiedLaplacian }.average().toFloat()
        return FocusPoint(diopters, t, l)
    }

    private fun finishSweep(generation: Int) {
        if (!sweeping || generation != sweepGeneration) return
        sweeping = false
        sweepSampling = false
        sweepButton.isEnabled = manualFocusAvailable && yuvAnalysisAvailable
        stopButton.isEnabled = false

        if (sweepPoints.size < 5) {
            report.appendLine("Sweep result rejected: only " + sweepPoints.size + " of " + sweepPositions + " positions produced enough metric samples.")
            updateReportText()
            setStatus("Sweep sem dados suficientes (" + sweepPoints.size + "/" + sweepPositions + " posições válidas). Não foi escolhido um foco.")
            return
        }

        val maxTenengrad = max(0.000001f, sweepPoints.maxOf { it.tenengrad })
        val maxLaplacian = max(0.000001f, sweepPoints.maxOf { it.modifiedLaplacian })
        val best = sweepPoints.maxByOrNull {
            (it.tenengrad / maxTenengrad + it.modifiedLaplacian / maxLaplacian) / 2f
        }
        sweepBestPoint = best
        if (best != null) {
            report.appendLine(
                "Sweep best point: " + formatFocusValue(best.diopters) +
                    String.format(" • Tenengrad %.5f • Modified Laplacian %.5f", best.tenengrad, best.modifiedLaplacian)
            )
            applyManualFocus(best.diopters)
            setStatus("Sweep concluído. Melhor ponto estimado: " + formatFocusValue(best.diopters) + ". O gráfico mostra a curva medida.")
        } else {
            setStatus("Sweep concluído, mas não foi possível estimar o melhor foco.")
        }
        report.appendLine("Note: this is a contrast-based estimate from preview frames, not a calibrated distance measurement.")
        updateReportText()
    }

    private fun stopSweep(message: String, restoreBest: Boolean) {
        if (!sweeping) return
        sweeping = false
        sweepSampling = false
        sweepGeneration++
        sweepButton.isEnabled = manualFocusAvailable && yuvAnalysisAvailable
        stopButton.isEnabled = false
        if (restoreBest && sweepBestPoint != null) applyManualFocus(sweepBestPoint!!.diopters)
        report.appendLine(message)
        updateReportText()
        setStatus(message)
    }

    private fun progressToDiopters(progress: Int): Float {
        return manualFocusMaxDiopters * (progress.coerceIn(0, 1000) / 1000f)
    }

    private fun updateDistanceLabel(diopters: Float) {
        distanceText.text = "Posição manual: " + formatFocusValue(diopters) +
            " • 0 = foco mais distante • " + formatFocusValue(manualFocusMaxDiopters) + " = limite próximo anunciado"
    }

    private fun zoomProgressToRatio(progress: Int): Float {
        val fraction = progress.coerceIn(0, 1000) / 1000f
        return zoomMinRatio + (zoomMaxRatio - zoomMinRatio) * fraction
    }

    private fun formatZoomRatio(ratio: Float): String = String.format("%.2f×", ratio)

    private fun zoomRatioFromCrop(crop: android.graphics.Rect?): Float? {
        val active = characteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        if (crop == null || crop.width() <= 0 || crop.height() <= 0) return null
        return max(
            active.width().toFloat() / crop.width().toFloat(),
            active.height().toFloat() / crop.height().toFloat()
        )
    }

    private fun updateZoomReadout() {
        if (!::zoomText.isInitialized) return
        val requested = formatZoomRatio(lastRequestedZoomRatio)
        val returned = lastReportedZoomRatio?.let { formatZoomRatio(it) } ?: "aguardando"
        zoomText.text = if (zoomAvailable) {
            "Zoom solicitado: " + requested + " • retornado: " + returned
        } else {
            "Zoom acima da base não anunciado. Base: " + formatZoomRatio(zoomMinRatio) + "."
        }
    }

    private fun applyZoomToBuilder(builder: CaptureRequest.Builder, ratio: Float) {
        if (!zoomAvailable) return
        val clamped = ratio.coerceIn(zoomMinRatio, zoomMaxRatio)
        if (zoomRatioRequestSupported && android.os.Build.VERSION.SDK_INT >= 30) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
        } else {
            val activeArray = characteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: throw IllegalStateException("Active sensor array unavailable for crop zoom")
            val cropWidth = (activeArray.width() / clamped).toInt().coerceAtLeast(1)
            val cropHeight = (activeArray.height() / clamped).toInt().coerceAtLeast(1)
            val centerX = activeArray.centerX()
            val centerY = activeArray.centerY()
            val left = (centerX - cropWidth / 2).coerceAtLeast(activeArray.left)
            val top = (centerY - cropHeight / 2).coerceAtLeast(activeArray.top)
            val right = (left + cropWidth).coerceAtMost(activeArray.right)
            val bottom = (top + cropHeight).coerceAtMost(activeArray.bottom)
            builder.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(left, top, right, bottom))
        }
    }

    private fun setZoomPreset(ratio: Float) {
        if (!zoomAvailable) return
        val clamped = ratio.coerceIn(zoomMinRatio, zoomMaxRatio)
        val fraction = if (zoomMaxRatio <= zoomMinRatio) 0f
            else (clamped - zoomMinRatio) / (zoomMaxRatio - zoomMinRatio)
        zoomSeek.progress = (fraction * 1000f).toInt().coerceIn(0, 1000)
        applyZoom(clamped)
    }

    private fun applyZoom(ratio: Float) {
        if (!zoomAvailable) {
            setStatus("Zoom acima de 1× não foi anunciado por esta câmera.")
            return
        }
        if (sweeping) stopSweep("Zoom alterado; sweep cancelado para não misturar amostras.", restoreBest = false)
        val builder = requestBuilder
        val activeSession = session
        if (builder == null || activeSession == null) {
            setStatus("A sessão da câmera ainda não está pronta para aplicar zoom.")
            return
        }
        val clamped = ratio.coerceIn(zoomMinRatio, zoomMaxRatio)
        try {
            applyZoomToBuilder(builder, clamped)
            activeSession.setRepeatingRequest(builder.build(), captureCallback, cameraHandler)
            lastRequestedZoomRatio = clamped
            lastReportedZoomRatio = null
            lastLoggedZoomTuple = null
            lastLoggedAfStateKey = null
            lastLoggedLensStateKey = null
            cancelAfMetricWindow(resetSettledKey = false)
            report.appendLine("Zoom request: " + formatZoomRatio(clamped))
            updateZoomReadout()
            updateReportText()
            setStatus("Zoom aplicado: " + formatZoomRatio(clamped) + ". Verifique nitidez, AF state e active physical ID.")
        } catch (e: Exception) {
            report.appendLine("Zoom request failed: " + e.javaClass.simpleName + ": " + e.message)
            updateReportText()
            setStatus("Falha ao aplicar zoom: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun focusUnitLabel(): String = when (focusDistanceCalibration) {
        CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED,
        CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "dioptrias"
        CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "unidades não calibradas da HAL"
        else -> "unidade não confirmada"
    }

    private fun formatFocusValue(value: Float): String {
        val suffix = when (focusDistanceCalibration) {
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED,
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "D"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "u"
            else -> "unid."
        }
        return String.format("%.3f %s", value, suffix)
    }

    private fun showInitializationError(error: Throwable) {
        val message = "O Focus Lab encontrou um erro ao iniciar. O detalhe foi registrado para diagnóstico.\n\n" +
            error.javaClass.name + ": " + (error.message ?: "(sem mensagem)") +
            "\n\n" + error.stackTraceToString().take(5000)
        val errorView = TextView(this).apply {
            text = message
            textSize = 13f
            setTextColor(Color.RED)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        setContentView(ScrollView(this).apply { addView(errorView) })
    }

    private fun reportRuntimeError(context: String, error: Throwable) {
        Log.e("FocusLab", context, error)
        val details = context + ": " + error.javaClass.name + ": " + (error.message ?: "(sem mensagem)")
        mainHandler.post {
            if (report.isNotEmpty()) report.appendLine("RUNTIME ERROR: " + details)
            if (::reportText.isInitialized) updateReportText()
            setStatus(details)
        }
    }

    private fun setStatus(message: String) {
        if (!::statusText.isInitialized) return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            statusText.text = message
        } else {
            mainHandler.post { if (::statusText.isInitialized) statusText.text = message }
        }
    }

    private fun updateReportText() {
        if (::reportText.isInitialized) {
            reportText.text = report.toString().takeLast(7000).ifBlank { "Nenhum teste executado." }
        }
    }

    private fun copyReport() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val text = buildString {
            appendLine("POCO CAMERA LAB — FOCUS LAB")
            appendLine("Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
            appendLine("Android: " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")")
            appendLine()
            append(report)
            appendLine()
            appendLine("Latest lens state: " + lensStateName(lastLensState))
            appendLine("Latest AF state: " + afStateName(lastAfState))
            appendLine("Latest requested focus: " + lastRequestedFocus)
            appendLine("Latest reported focus: " + lastReportedFocus)
            appendLine("Latest requested zoom ratio: " + lastRequestedZoomRatio)
            appendLine("Latest reported zoom ratio: " + lastReportedZoomRatio)
            appendLine("Latest active physical ID: " + activePhysicalId)
            appendLine("Latest Tenengrad: " + (lastMetric?.tenengrad?.let { String.format("%.4f", it) } ?: "not available"))
            appendLine("Latest Modified Laplacian: " + (lastMetric?.modifiedLaplacian?.let { String.format("%.4f", it) } ?: "not available"))
            appendLine("Preview size: " + previewSizeLabel)
            appendLine("YUV analysis available: " + yuvAnalysisAvailable)
            appendLine("Focus peaking enabled: " + peakingEnabled + " • sensitivity=" + peakingSensitivity + "%")
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("POCO Camera Lab Focus Lab", text))
        Toast.makeText(this, "Relatório do Focus Lab copiado.", Toast.LENGTH_SHORT).show()
    }

    private fun updateReportTextIfAvailable() {
        if (::reportText.isInitialized) updateReportText()
    }

    private fun closeImageReader() {
        try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        yuvAnalysisAvailable = false
    }

    private fun closeCamera() {
        openGeneration++
        cancelAfMetricWindow(resetSettledKey = true)
        if (sweeping) stopSweep("Câmera fechada; sweep cancelado.", restoreBest = false)
        try { session?.stopRepeating() } catch (_: Exception) {}
        try { session?.abortCaptures() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
        requestBuilder = null
        closeImageReader()
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (::preview.isInitialized && preview.isAvailable && camera == null) openSelectedCamera()
    }

    override fun onPause() {
        activityResumed = false
        closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        closeCamera()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        super.onDestroy()
    }

    private fun afModeName(mode: Int): String = when (mode) {
        CaptureRequest.CONTROL_AF_MODE_OFF -> "OFF"
        CaptureRequest.CONTROL_AF_MODE_AUTO -> "AUTO"
        CaptureRequest.CONTROL_AF_MODE_MACRO -> "MACRO"
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "CONTINUOUS_VIDEO"
        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "CONTINUOUS_PICTURE"
        else -> "UNKNOWN(" + mode + ")"
    }

    private fun afStateName(state: Int?): String = when (state) {
        CaptureResult.CONTROL_AF_STATE_INACTIVE -> "INACTIVE"
        CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> "PASSIVE_SCAN"
        CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "PASSIVE_FOCUSED"
        CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "ACTIVE_SCAN"
        CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "FOCUSED_LOCKED"
        CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "NOT_FOCUSED_LOCKED"
        CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> "PASSIVE_UNFOCUSED"
        else -> "—"
    }

    private fun lensStateName(state: Int?): String = when (state) {
        CaptureResult.LENS_STATE_STATIONARY -> "STATIONARY"
        CaptureResult.LENS_STATE_MOVING -> "MOVING"
        else -> "UNKNOWN / não reportado"
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(Color.rgb(30, 80, 125))
        setPadding(0, dp(15), 0, dp(4))
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.DKGRAY)
        setPadding(0, dp(4), 0, dp(5))
    }

    private fun horizontalButtons(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    data class FocusMetric(val tenengrad: Float, val modifiedLaplacian: Float)
    data class FocusAnalysis(val metric: FocusMetric, val peakingPoints: FloatArray)
}

private data class FocusPoint(
    val diopters: Float,
    val tenengrad: Float,
    val modifiedLaplacian: Float
)

private object FocusMetrics {
    fun calculate(image: Image, sensitivity: Int, includePeaking: Boolean): FocusLabActivity.FocusAnalysis {
        val plane = image.planes[0]
        val buffer: ByteBuffer = plane.buffer
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val left = width / 4
        val top = height / 4
        val roiWidth = max(8, width / 2)
        val roiHeight = max(8, height / 2)
        val targetWidth = min(320, roiWidth)
        val targetHeight = min(240, roiHeight)
        val gray = IntArray(targetWidth * targetHeight)
        val base = buffer.position()
        var sum = 0L

        for (y in 0 until targetHeight) {
            val sourceY = top + (y * roiHeight / targetHeight)
            for (x in 0 until targetWidth) {
                val sourceX = left + (x * roiWidth / targetWidth)
                val offset = base + sourceY * rowStride + sourceX * pixelStride
                val value = buffer.get(offset).toInt() and 0xFF
                gray[y * targetWidth + x] = value
                sum += value
            }
        }

        val mean = max(16f, sum.toFloat() / gray.size.toFloat())
        var gradientEnergy = 0.0
        var laplacianEnergy = 0.0
        var count = 0

        for (y in 1 until targetHeight - 1) {
            val row = y * targetWidth
            for (x in 1 until targetWidth - 1) {
                val p00 = gray[row - targetWidth + x - 1]
                val p01 = gray[row - targetWidth + x]
                val p02 = gray[row - targetWidth + x + 1]
                val p10 = gray[row + x - 1]
                val p12 = gray[row + x + 1]
                val p20 = gray[row + targetWidth + x - 1]
                val p21 = gray[row + targetWidth + x]
                val p22 = gray[row + targetWidth + x + 1]
                val gx = -p00 + p02 - 2 * p10 + 2 * p12 - p20 + p22
                val gy = -p00 - 2 * p01 - p02 + p20 + 2 * p21 + p22
                gradientEnergy += (gx * gx + gy * gy).toDouble()

                val center = gray[row + x]
                val horizontal = abs(2 * center - p10 - p12)
                val vertical = abs(2 * center - p01 - p21)
                laplacianEnergy += (horizontal + vertical).toDouble()
                count++
            }
        }

        if (count == 0) {
            return FocusLabActivity.FocusAnalysis(FocusLabActivity.FocusMetric(0f, 0f), FloatArray(0))
        }
        val normalizedTenengrad = (sqrt(gradientEnergy / count.toDouble()) / mean.toDouble()).toFloat()
        val normalizedLaplacian = ((laplacianEnergy / count.toDouble()) / mean.toDouble()).toFloat()
        val peaking = if (includePeaking) calculatePeakingPoints(image, sensitivity) else FloatArray(0)
        return FocusLabActivity.FocusAnalysis(
            FocusLabActivity.FocusMetric(normalizedTenengrad, normalizedLaplacian),
            peaking
        )
    }

    private fun calculatePeakingPoints(image: Image, sensitivity: Int): FloatArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val scale = min(1f, min(240f / width.toFloat(), 180f / height.toFloat()))
        val targetWidth = max(5, (width * scale).toInt())
        val targetHeight = max(5, (height * scale).toInt())
        if (targetWidth < 5 || targetHeight < 5) return FloatArray(0)

        val gray = IntArray(targetWidth * targetHeight)
        val base = buffer.position()
        for (y in 0 until targetHeight) {
            val sourceY = y * height / targetHeight
            for (x in 0 until targetWidth) {
                val sourceX = x * width / targetWidth
                val offset = base + sourceY * plane.rowStride + sourceX * plane.pixelStride
                gray[y * targetWidth + x] = buffer.get(offset).toInt() and 0xFF
            }
        }

        val magnitudes = IntArray(gray.size)
        for (y in 1 until targetHeight - 1) {
            val row = y * targetWidth
            for (x in 1 until targetWidth - 1) {
                val p00 = gray[row - targetWidth + x - 1]
                val p01 = gray[row - targetWidth + x]
                val p02 = gray[row - targetWidth + x + 1]
                val p10 = gray[row + x - 1]
                val p12 = gray[row + x + 1]
                val p20 = gray[row + targetWidth + x - 1]
                val p21 = gray[row + targetWidth + x]
                val p22 = gray[row + targetWidth + x + 1]
                val gx = -p00 + p02 - 2 * p10 + 2 * p12 - p20 + p22
                val gy = -p00 - 2 * p01 - p02 + p20 + 2 * p21 + p22
                magnitudes[row + x] = gx * gx + gy * gy
            }
        }

        // Lower threshold = more highlighted edges. The slider changes only visualization.
        val threshold = 580f - sensitivity.coerceIn(0, 100) * 4f
        val thresholdSquared = threshold * threshold
        val points = FloatArray((targetWidth * targetHeight) / 2)
        var count = 0
        for (y in 2 until targetHeight - 2 step 2) {
            val row = y * targetWidth
            for (x in 2 until targetWidth - 2 step 2) {
                val index = row + x
                val magnitude = magnitudes[index].toFloat()
                if (magnitude < thresholdSquared) continue
                if (magnitude < magnitudes[index - 1] || magnitude < magnitudes[index + 1] ||
                    magnitude < magnitudes[index - targetWidth] || magnitude < magnitudes[index + targetWidth]
                ) continue
                if (count + 1 >= points.size) break
                points[count++] = x.toFloat() / (targetWidth - 1).toFloat()
                points[count++] = y.toFloat() / (targetHeight - 1).toFloat()
            }
        }
        return points.copyOf(count)
    }
}

private class FocusPeakingOverlay(context: Context) : View(context) {
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(40, 255, 120)
        style = Paint.Style.FILL
        alpha = 230
    }
    private val pointRadius = max(1.2f, context.resources.displayMetrics.density * 1.15f)
    private var points: FloatArray = FloatArray(0)

    fun setPoints(newPoints: FloatArray) {
        points = newPoints
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var index = 0
        while (index + 1 < points.size) {
            canvas.drawCircle(points[index] * width, points[index + 1] * height, pointRadius, pointPaint)
            index += 2
        }
    }
}

private class FocusChartView(context: Context) : View(context) {
    private val lineTenengrad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(25, 112, 190)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val lineLaplacian = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 150, 95)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.LTGRAY
        strokeWidth = 1f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 11f
    }
    private var points: List<FocusPoint> = emptyList()

    fun setPoints(newPoints: List<FocusPoint>) {
        points = newPoints
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 42f
        val right = width - 12f
        val top = 22f
        val bottom = height - 32f
        if (right <= left || bottom <= top) return

        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        canvas.drawText("Nitidez relativa", left, 14f, textPaint)
        canvas.drawText("0 (mais distante)", left, height - 8f, textPaint)
        canvas.drawText("Limite próximo →", right - 98f, height - 8f, textPaint)

        if (points.isEmpty()) {
            canvas.drawText("Execute o sweep para gerar a curva.", left + 8f, (top + bottom) / 2f, textPaint)
            return
        }

        val maxTen = max(0.000001f, points.maxOf { it.tenengrad })
        val maxLap = max(0.000001f, points.maxOf { it.modifiedLaplacian })
        val pathTen = Path()
        val pathLap = Path()
        points.forEachIndexed { index, point ->
            val x = if (points.size == 1) left else left + (right - left) * index / (points.size - 1).toFloat()
            val yTen = bottom - (point.tenengrad / maxTen) * (bottom - top)
            val yLap = bottom - (point.modifiedLaplacian / maxLap) * (bottom - top)
            if (index == 0) {
                pathTen.moveTo(x, yTen)
                pathLap.moveTo(x, yLap)
            } else {
                pathTen.lineTo(x, yTen)
                pathLap.lineTo(x, yLap)
            }
            canvas.drawCircle(x, yTen, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineTenengrad.color })
            canvas.drawCircle(x, yLap, 4f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineLaplacian.color })
        }
        canvas.drawPath(pathTen, lineTenengrad)
        canvas.drawPath(pathLap, lineLaplacian)

        val legendY = top + 13f
        canvas.drawLine(right - 150f, legendY, right - 128f, legendY, lineTenengrad)
        canvas.drawText("Tenengrad", right - 123f, legendY + 4f, textPaint)
        canvas.drawLine(right - 70f, legendY, right - 48f, legendY, lineLaplacian)
        canvas.drawText("Laplacian", right - 43f, legendY + 4f, textPaint)
    }
}
