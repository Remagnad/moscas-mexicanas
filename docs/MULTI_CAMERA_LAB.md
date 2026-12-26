# Multi-Camera Lab

## Current working route: independent Camera2 devices 0 + 2

The POCO X6 Pro (2311DRK48G, Android 16 / API 36) has now demonstrated simultaneous streaming from two independently opened Camera2 devices:

- Camera ID `0`: public main-camera path.
- Camera ID `2`: probed ultra-wide path. It is not returned by `CameraManager.cameraIdList`, but `getCameraCharacteristics("2")` succeeds and `openCamera("2")` succeeds.

The app opens both CameraDevices before creating either capture session. Each device owns its own YUV_420_888 ImageReader and its own CameraCaptureSession. No logical camera and no `OutputConfiguration.setPhysicalCameraId()` are involved.

### Confirmed on-device result — 2026-12-26

The user ran Test A from the Independent Camera2 Lab:

- `openCamera(0)`: `onOpened SUCCESS`
- `openCamera(2)`: `onOpened SUCCESS`
- Both independent ImageReaders were created at 640×480.
- Both independent capture sessions configured successfully.
- Both repeating requests started.
- Both ImageReaders delivered hundreds of frames while the other stream was active.
- Final counters at manual stop: ID 0 = 345 frames; ID 2 = 242 frames.

This is direct evidence that the POCO can stream the main and ultra-wide cameras simultaneously through two independent Camera2 CameraDevices, despite ID 2 not appearing in the public camera ID list and despite `getConcurrentCameraIds()` only declaring the public combination `0 + 1`.

The original report also contained:
- `ImageReader ID 0 error: IllegalStateException: Image is already closed` near manual stop.
- ID 2 `CaptureFailure reason=1` as the user stopped the streams.

These occurred around teardown, after sustained frame delivery. They do not invalidate the successful simultaneous-stream result. The lab has since been changed to serialize ImageReader callbacks and resource teardown on the same camera Handler, avoid `abortCaptures()` during normal stop, and ignore expected capture cancellations after stop. This cleanup fix still needs a fresh on-device run.

### Why CameraX and logical IDs 4/5 are not the active route

CameraX's provider inventory on this firmware reports only public IDs `0, 1`; its concurrent public combination is `0 + 1`. The logical devices `4, 5` and probed ID `2` are not available as CameraX CameraInfo entries. CameraX therefore cannot select hidden ID 2 directly through its normal provider.

IDs `4` and `5` both describe logical cameras containing physical IDs `0` and `2`; they are not separate main/ultra-wide devices. Opening public ID `0` alongside logical ID `4` caused the app to crash in the user's test. The reason is not yet established; this combination has been removed from the normal test UI so it cannot interrupt the proven 0 + 2 route.

The earlier logical-session experiment using two physical OutputConfigurations also failed on this HAL with `CameraDevice ERROR_CAMERA_DEVICE`. That is a separate API route and does not contradict the successful independent-device route.

## Current implementation

The Independent Camera2 Lab offers two tests using the same proven device pair:

1. **Standard stream:** ID 0 + ID 2, YUV sizes closest to 640×480.
2. **Higher-resolution stress:** ID 0 + ID 2, choosing each device's largest advertised YUV size up to 1920×1080 (falling back to its largest advertised size if none fit).

Both tests record:
- Metadata lookup success and whether each ID appears in `cameraIdList`.
- `openCamera` requests, `onOpened`, disconnects and errors.
- Per-camera YUV dimensions.
- Independent session configuration and repeating-request results.
- ImageReader frame counts, dimensions and timestamps.
- Timestamp pairing statistics: median, p95, minimum and maximum absolute delta for paired image timestamps.
- Unmatched frames discarded outside the 50 ms pairing window.

Timestamp pairing is diagnostic. It does not yet establish hardware-calibrated exposure synchronization or geometric alignment.

## Next engineering milestones

1. Re-test standard 640×480 streaming and verify a clean Stop with no ImageReader double-close error.
2. Run the higher-resolution stress test and identify the largest stable YUV size for both sensors.
3. Measure sustained frame rates, dropped/unmatched frames and timestamp-delta distribution over longer sessions.
4. Add a controlled dual still-capture path (JPEG first, then RAW only where advertised and accepted).
5. Preserve actual per-camera buffers and timestamps for future calibration, alignment and computational fusion.

## What is not implemented yet

- Sensor-to-sensor geometric calibration and image alignment.
- Simultaneous JPEG/RAW still capture from both independent devices.
- Multi-frame or multi-camera denoise, deblur, super-resolution or ML reconstruction.
- A custom autofocus algorithm for the two-sensor pipeline.

## Android API references

- CameraManager.getConcurrentCameraIds: https://developer.android.com/reference/android/hardware/camera2/CameraManager#getConcurrentCameraIds()
- CameraManager.openCamera: https://developer.android.com/reference/android/hardware/camera2/CameraManager#openCamera(java.lang.String,android.hardware.camera2.CameraDevice.StateCallback,android.os.Handler)
- ImageReader: https://developer.android.com/reference/android/media/ImageReader
