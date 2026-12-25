# Poco Camera Lab

Experimental open-source Android camera project targeting the POCO X6 Pro.

The initial hardware-discovery milestone has been exercised on a POCO X6 Pro. The project uses Android Camera2 and records the distinction between public camera IDs, additional firmware-specific ID probes, and logical-to-physical camera relationships.

This project does **not** assume that Camera2 exposes every capability of Xiaomi's stock camera. The longer-term investigation separates the public Android framework, the MediaTek Camera HAL/vendor extensions, and the kernel/device drivers.

## Current status

- [x] Initial Camera2 inventory on the POCO X6 Pro
- [x] Public IDs 0 and 1 recorded; additional IDs 2–5 discovered by probing on the tested firmware
- [x] Logical entries 4 and 5 identified as exposing physical IDs 0 and 2
- [x] Main rear camera manual-focus control confirmed in practice
- [x] Live preview and camera selection in the main screen and Focus Lab
- [x] Focus Lab diagnostics: manual focus, native AF requests, CaptureResult telemetry, YUV sharpness metrics and optional focus sweep
- [ ] Verify simultaneous physical streams 0 + 2 in one logical session using the live Multi-Camera Lab
- [ ] Complete and preserve per-ID JPEG/RAW/DNG and stream-combination results
- [ ] Investigate Xiaomi/MediaTek vendor controls when a concrete feature requires them

See [docs/MULTI_CAMERA_LAB.md](docs/MULTI_CAMERA_LAB.md) for the new dual-physical-stream experiment, [docs/DEVICE_FINDINGS.md](docs/DEVICE_FINDINGS.md) for the camera-ID and focus findings, [docs/FOCUS_LAB.md](docs/FOCUS_LAB.md) for the focus-control details, [docs/AUTOFOCUS_TEST_PLAN.md](docs/AUTOFOCUS_TEST_PLAN.md) for the zoom/AF test procedure, and [PROJECT_NOTES.txt](PROJECT_NOTES.txt) for the research log.

## Build

Open the project in Android Studio with Android SDK 36 installed and let Android Studio sync the Gradle project. A Gradle wrapper has not been added yet.

The app requests Android CAMERA permission and currently serves as a camera inventory, live-preview, focus diagnostics and physical multi-camera stream prototype. Manual focus on the tested main-camera path is already demonstrated; the diagnostic sweep is optional and is not a prerequisite for that result.

## License

License selection is pending review of the reference implementations and dependencies. No PhotonCamera source code has been copied into this repository.
