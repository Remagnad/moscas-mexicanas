# Moscas Mexicanas

Experimental Android Runtime Resource Overlay (RRO) for a One UI-inspired adaptive icon squircle.

The APK targets only `android:string/config_icon_mask` in package `android`. It does not modify the launcher APK, app icons, `config_useRoundIcon`, or system partitions.

## Feasibility caveat

This is a test, not a claim that a data-installed APK can override framework resources. AOSP allows RROs to replace resources exposed by an `<overlayable>` declaration under its stated policies. If the target has no `<overlayable>` declaration for a resource, AOSP requires the overlay to be preinstalled on the system image or signed with the target package's signature. An ordinary APK under `/data/app` cannot meet either condition.

AOSP's own `IconShapeSquircleOverlay` is a static overlay built for the product partition. Its existence proves that the framework icon mask is intentionally customizable by OEM/system builds; it does not prove that an ordinary sideloaded APK can replace it.

HyperOS may have OEM-specific policies. We need to test the actual POCO firmware rather than assume the AOSP result.

## Mask

The 100x100 path below matches the reconstructed One UI squircle geometry used by `IconShape.maskPath()` in the companion One UI Home patch. It is not a Samsung-provided proprietary asset, and it deliberately avoids One UI 8.5 embossing or 3D treatments.

```text
M 99,50
C 99,6.935 77.063,1 50,1
C 22.935,1 1,6.935 1,50
C 1,93.063 22.935,99 50,99
C 77.063,99 99,93.063 99,50
Z
```

## POCO X6 Pro baseline

Initial read-only diagnostics supplied for device `2311DRK48G`, Android 16 / API 36:

- Effective `android:string/config_icon_mask`: `M50,0L100,0 100,100 0,100 0,0z` (square).
- Effective `android:bool/config_useRoundIcon`: `false`.
- Several enabled framework RROs target `android` from `/product/overlay` or `/vendor/overlay`.
- Existing `android.aosp.overlay` and `com.miui.systemui.overlay.devices.android` mappings include `config_mainDisplayShape`, but the supplied mapping output did not show a replacement for `config_icon_mask`.
- Framework overlay entries shown by the device are immutable/static. That is consistent with preinstalled OEM/system overlays and is not evidence that a user-installed overlay will be accepted.

The test APK must be installed and its own IDMAP/state inspected before drawing a conclusion about HyperOS.

## Build

Requirements: JDK 17, Android SDK Platform 36, Build Tools 36.0.0, and Gradle 8.11.1.

```sh
gradle --no-daemon assembleDebug
bash scripts/package-rro.sh
```

Final, code-free RRO APK: `app/build/outputs/apk/rro/app-rro.apk`. The packaging step removes Gradle-generated DEX files, aligns the ZIP, signs it with the local Android debug key, and verifies the signature. GitHub Actions caches its debug key so successive artifacts from this branch remain update-compatible.

## Device test

First run the read-only inspection:

```sh
bash scripts/device-test.sh inspect
```

Then install the APK without enabling the overlay:

```sh
bash scripts/device-test.sh install
```

Inspect its registration and IDMAP state before enabling it:

```sh
adb shell cmd overlay list --user current android
adb shell cmd overlay dump com.remagnad.moscasmexicanas.iconsquircle
adb shell dumpsys overlay
adb logcat -d -s OverlayManagerService idmap2 PackageManager
```

Only if it is registered and has a valid IDMAP, enable it:

```sh
bash scripts/device-test.sh enable
bash scripts/device-test.sh verify
```

To roll back:

```sh
bash scripts/device-test.sh disable
bash scripts/device-test.sh uninstall
```

The final APK has no DEX files and declares `android:hasCode="false"`. The script does not use `adb root`, remount partitions, or write to the system image. Installation success alone does not prove that the overlay is active; `verify` must show the squircle path as the effective framework value.

An overlayable/policy rejection means this ordinary data-partition RRO cannot override the framework resource on that firmware. A privileged system integration, OEM overlay slot, or system-image modification would then be required. If the framework lookup changes but an individual launcher still shows circles, that surface may be supplying a drawable that does not consume `config_icon_mask`.

## Scope

This project is separate from the One UI Home patch. It is only a resource overlay and has no intended executable behavior.
