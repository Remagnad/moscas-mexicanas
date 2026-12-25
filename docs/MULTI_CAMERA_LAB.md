# Multi-Camera Lab

## Goal

Verify whether the POCO X6 Pro can deliver physical rear-camera streams 0 and 2 simultaneously through one logical Camera2 device. This is the first hardware experiment for the computational-photography track.

This lab is intentionally separate from Focus Lab. Focus Lab investigates lens focus behavior. Multi-Camera Lab investigates whether the HAL can deliver synchronized, separately routed sensor frames that a future image-fusion pipeline could consume.

## Current implementation

The app searches for logical camera IDs that expose physical IDs 0 and 2. On the tested POCO firmware, IDs 4 and 5 were previously observed with this relationship.

For a selected logical ID, the lab:

1. Reads the logical multi-camera sync type.
2. Reads stream characteristics for physical IDs 0 and 2.
3. Chooses a YUV_420_888 size near 640x360 (preferably no larger than 1280x720).
4. Creates one ImageReader for each physical sensor.
5. Creates two OutputConfigurations and calls setPhysicalCameraId("0") and setPhysicalCameraId("2").
6. Opens only the logical CameraDevice.
7. Configures one regular CameraCaptureSession with both physical outputs.
8. Submits one repeating request targeting both outputs.
9. Displays actual YUV frames from each ImageReader and records frame counts, receive-rate estimates, image timestamps, and physical CaptureResult IDs.

The lab also calls isSessionConfigurationSupported where available. A false result is recorded but does not prevent the real session-creation attempt, because the observed HAL behavior is itself part of the experiment.

## What counts as evidence

- onConfigured means the HAL accepted the session configuration, but does not alone prove that both streams deliver frames.
- Frames received by ImageReader 0 and ImageReader 2 prove that both routed outputs are producing buffers.
- TotalCaptureResult.getPhysicalCameraTotalResults() (or the API 28–30 equivalent) should expose per-physical-camera metadata for the requested physical outputs. The report records the IDs returned.
- Image timestamps are recorded from each physical buffer. Camera2 documents that physical outputs from one capture request carry the same timestamp; the logical sensor sync type explains whether exposure timing is hardware-calibrated or approximate.
- FPS values are measured from ImageReader arrival time, not sensor exposure timing. They are diagnostic estimates and include framework/consumer scheduling effects.

A positive result should include non-zero frame counts from both IDs, the per-physical CaptureResult map, and timestamp-delta statistics. Preserve the full copied report for each logical ID tested.

## What this lab does not do yet

- It does not open physical ID 0 or 2 as standalone CameraDevices.
- It does not test CameraManager.getConcurrentCameraIds() for independent top-level camera devices; that is a separate concurrency path and will be added after the logical physical-output path is characterized.
- It does not capture RAW or JPEG.
- It does not save image files.
- It does not align, fuse, denoise, deblur, super-resolve, or otherwise modify the images.
- It does not replace the stock AF algorithm. The repeating request uses continuous-picture AF only to keep the preview outputs usable.

## Test procedure

1. Close the stock Camera app and any other app using the camera.
2. Open POCO Camera Lab.
3. Open Multi-Camera Lab — fluxos físicos 0 + 2.
4. Select logical ID 4 first and tap Start dual physical streams.
5. Confirm that both preview panes show live images and that both frame counters increase.
6. Leave it running for approximately 15–20 seconds, then tap Stop.
7. Copy the diagnostics and preserve the entire report.
8. Repeat with logical ID 5, if it is offered.
9. Compare whether both logical IDs deliver the same physical streams, the frame rates, physical-result metadata, and timestamp deltas.

Keep the phone stable and point it at a detailed, well-lit scene. The two images are not expected to look identical: the sensors have different fields of view, focal lengths, distortion, and image processing.

## First expected findings

The earlier inventory observed logical IDs 4 and 5 exposing physical IDs 0 and 2, and reported active physical ID 0 during prior zoom testing. That does not establish whether physical output routing can deliver ID 2 at the same time. This lab is designed to answer that exact question.

## Official Android references

- OutputConfiguration.setPhysicalCameraId: https://developer.android.com/reference/android/hardware/camera2/params/OutputConfiguration#setPhysicalCameraId(java.lang.String)
- CameraCharacteristics.getPhysicalCameraIds: https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#getPhysicalCameraIds()
- TotalCaptureResult.getPhysicalCameraTotalResults: https://developer.android.com/reference/android/hardware/camera2/TotalCaptureResult#getPhysicalCameraTotalResults()
- CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE: https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE
- CameraManager.getConcurrentCameraIds: https://developer.android.com/reference/android/hardware/camera2/CameraManager#getConcurrentCameraIds()
