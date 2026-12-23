# Camera stack research

## PhotonCamera

Reference: https://github.com/bjzhou/PhotonCamera

Inspected revision: `22f9e614658a385706b8204c691a5d44ed39d7cc`.

The most relevant initial files are:

- [CameraDiscovery.kt](https://github.com/bjzhou/PhotonCamera/blob/22f9e614658a385706b8204c691a5d44ed39d7cc/app/src/main/java/com/hinnka/mycamera/camera/CameraDiscovery.kt) — public Camera2 enumeration, optional numeric ID probing, logical/physical camera bindings, and lens classification.
- [LensApertureControl.kt](https://github.com/bjzhou/PhotonCamera/blob/22f9e614658a385706b8204c691a5d44ed39d7cc/app/src/main/java/com/hinnka/mycamera/camera/LensApertureControl.kt) — standard aperture controls plus guarded Xiaomi vendor-tag handling.
- [PhantomService.kt](https://github.com/bjzhou/PhotonCamera/blob/22f9e614658a385706b8204c691a5d44ed39d7cc/app/src/main/java/com/hinnka/mycamera/phantom/PhantomService.kt) — system-camera bridge workflow to inspect.
- [UserPreferences.kt](https://github.com/bjzhou/PhotonCamera/blob/22f9e614658a385706b8204c691a5d44ed39d7cc/app/src/main/java/com/hinnka/mycamera/data/UserPreferences.kt) — feature flags and configurable camera behavior.

### Architectural lessons

1. Keep raw camera inventory separate from inferred lens labels.
2. Treat numeric camera-ID probing as a device-specific heuristic, never as a public API contract.
3. Discover logical-to-physical relationships and supported physical request keys.
4. Treat vendor tags as typed, firmware-specific interfaces. Check for their presence and handle rejected values.
5. Separate direct Camera2 capture from a possible stock-camera handoff. PhotonCamera's README describes Phantom Mode as using the system camera for capture and applying Photon processing afterward.
6. Do not infer POCO compatibility from Xiaomi-branded vendor keys or from behavior on another model.

## Android Camera2 / HAL

Official Android documentation:

- [Multi-camera support (AOSP)](https://source.android.com/docs/core/camera/multi-camera)
- [Multi-camera API (Android Developers)](https://developer.android.com/media/camera/camera2/multi-camera)

A logical camera is represented to the app as one camera device/session. Its HAL can route requests to physical sensors, expose physical streams, and return physical metadata. The exact physical-camera controls and fused output are implementation-dependent.

The app can inspect `CameraCharacteristics.getPhysicalCameraIds()` and `getAvailablePhysicalCameraRequestKeys()`. The HAL may hide physical IDs from the public camera ID list while still supporting physical streams through a logical camera.

## POCO X6 Pro facts to verify on-device

Official specifications: https://www.mi.com/br/product/poco-x6-pro/specs/

- Rear main: 64 MP, f/1.7
- Rear ultra-wide: 8 MP, f/2.2, 120° field of view
- Rear macro: 2 MP, f/2.4
- Front: 16 MP, f/2.4
- SoC: MediaTek Dimensity 8300-Ultra

These are marketing specifications, not Camera2 capability reports. The first on-device inventory is required to map actual camera IDs, formats, stream sizes, RAW support, and vendor metadata.
