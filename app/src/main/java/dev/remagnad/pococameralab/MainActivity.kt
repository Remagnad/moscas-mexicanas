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
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.reflect.Array as ReflectArray

class MainActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var copyButton: Button
    private lateinit var shareButton: Button
    private var latestReport: String = ""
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

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12, 8, 12, 0)
            addView(copyButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(shareButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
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
            return value.take(128).joinToString(prefix = "[", postfix = if (value.count() > 128) ", …]" else "]") {
                formatValue(it)
            }
        }
        return value.toString().replace("\\n", " ").take(2000)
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
        report.appendLine("Camera2 IDs exposed to this app: ${cameraIds.joinToString().ifEmpty { "(none)" }}")
        report.appendLine("Camera2 ID count: ${cameraIds.size}")
        report.appendLine()

        for (id in cameraIds) {
            report.appendLine("================================================")
            report.appendLine("CAMERA ID: $id")
            try {
                val c = manager.getCameraCharacteristics(id)
                val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                    CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                    else -> "UNKNOWN"
                }
                val capabilities = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?: intArrayOf()
                val isLogical = capabilities.contains(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
                )

                report.appendLine("Facing: $facing")
                report.appendLine("Hardware level: ${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
                report.appendLine("Capabilities: ${capabilities.joinToString()}")
                report.appendLine("Logical multi-camera: $isLogical")
                report.appendLine("Physical IDs: ${c.physicalCameraIds.joinToString().ifEmpty { "(none exposed)" }}")
                if (isLogical) {
                    val syncType = c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE)
                    val syncLabel = when (syncType) {
                        CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED -> "CALIBRATED"
                        CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_APPROXIMATE -> "APPROXIMATE"
                        else -> "UNKNOWN"
                    }
                    report.appendLine("Logical sensor sync type: $syncType ($syncLabel)")
                }
                report.appendLine("Physical request keys: ${c.availablePhysicalCameraRequestKeys?.joinToString { it.name } ?: "(none)"}")
                report.appendLine("Focal lengths: ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()}")
                report.appendLine("Physical sensor size: ${c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)}")
                report.appendLine("Pixel array: ${c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)}")
                report.appendLine("Active array: ${c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)}")
                report.appendLine("Flash available: ${c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)}")
                report.appendLine("Max digital zoom: ${c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)}")
                report.appendLine("AF modes: ${c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.joinToString()}")
                report.appendLine("AE modes: ${c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.joinToString()}")
                report.appendLine("AWB modes: ${c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.joinToString()}")

                val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                if (map != null) {
                    report.appendLine("JPEG sizes: ${map.getOutputSizes(android.graphics.ImageFormat.JPEG)?.joinToString()}")
                    report.appendLine("YUV sizes: ${map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)?.joinToString()}")
                    report.appendLine("RAW sizes: ${map.getOutputSizes(android.graphics.ImageFormat.RAW_SENSOR)?.joinToString() ?: "(not advertised)"}")
                    report.appendLine("High speed FPS ranges: ${map.highSpeedVideoFpsRanges?.distinct()?.joinToString()}")
                } else {
                    report.appendLine("Stream configuration map: unavailable")
                }

                val vendorKeys = c.keys
                    .filter { it.name.startsWith("com.") || it.name.startsWith("org.") }
                    .sortedBy { it.name }
                report.appendLine("Vendor characteristic values (${vendorKeys.size}):")
                vendorKeys.forEach { key ->
                    report.appendLine("  - ${key.name} = ${formatValue(readCharacteristic(c, key))}")
                }
            } catch (e: Exception) {
                report.appendLine("ERROR reading camera characteristics: ${e.javaClass.simpleName}: ${e.message}")
            }
            report.appendLine()
        }

        report.appendLine("NOTE: physical IDs are listed only when the HAL exposes them through Camera2.")
        report.appendLine("NOTE: vendor values are raw metadata representations; undocumented numeric codes are not automatically decoded.")
        report.appendLine("NOTE: advertised capabilities do not guarantee every stream combination.")
        latestReport = report.toString()
        output.text = latestReport
        copyButton.isEnabled = true
        shareButton.isEnabled = true
    }
}
