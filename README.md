# Poco Camera Lab

Experimental open-source Android camera project targeting the POCO X6 Pro.

The first milestone is hardware discovery: enumerate every camera exposed by Android, inspect logical/physical camera relationships, record Camera2 capabilities, and test which sensors and stream configurations can actually be opened.

This project does **not** assume that Camera2 exposes every capability of Xiaomi's stock camera. The longer-term investigation separates the public Android framework, the MediaTek Camera HAL/vendor extensions, and the kernel/device drivers.

## Current status

- [x] Initial project scaffold
- [x] Camera2 inventory prototype
- [ ] Run inventory on a POCO X6 Pro
- [ ] Verify rear main, ultrawide, macro, and front sensor mappings
- [ ] Test independent and concurrent camera access
- [ ] Inventory stream sizes, RAW/YUV/JPEG and request keys
- [ ] Investigate Xiaomi/MediaTek vendor tags and privileged camera paths

See [PROJECT_NOTES.txt](PROJECT_NOTES.txt) for the research log and next steps.

## Build

Open the project in Android Studio with Android SDK 36 installed and let Android Studio sync the Gradle project. A Gradle wrapper has not been added yet.

The app requests the Android CAMERA permission and displays a diagnostic inventory. It is an investigative prototype, not yet a full camera application. The first version has not yet been compiled or tested on the target phone.

## License

License selection is pending review of the reference implementations and dependencies. No PhotonCamera source code has been copied into this repository.
