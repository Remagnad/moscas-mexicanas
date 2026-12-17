# Moscas Mexicanas

Experimental Android Runtime Resource Overlay (RRO) for a One UI-inspired adaptive icon squircle.

The APK targets only `android:string/config_icon_mask` in package `android`. It does not modify the launcher APK, app icons, `config_useRoundIcon`, or system partitions.

## Feasibility caveat

This is a test, not a claim that a data-installed APK can override framework resources. AOSP allows RROs to replace resources exposed by an `<overlayable>` declaration under its stated policies. If the target has no overlayable declaration for a resource, AOSP requires the overlay to be preinstalled on the system image or signed with the target package's signature. An ordinary APK under `/data/app` cannot meet either condition. AOSP's own `IconShapeSquircleOverlay` is built for the product partition.

HyperOS may have OEM-specific policies. We need to test the actual POCO firmware rather than assume the AOSP result.

## Mask

The normalized 100x100 mask below is reconstructed from the One UI-style path already used by the companion launcher patch. It is an approximation, not a Samsung-provided asset, and intentionally avoids One UI 8.5 embossing/3D effects.

    M 99,50
    C 99,6.935 77.063,1 50,1
    C 22.937,1 1,6.935 1,50
    C 1,93.065 22.937,99 50,99
    C 77.063,99 99,93.065 99,50
    Z

## Build

Requirements: JDK 17, Android SDK Platform 36, Build Tools 36.0.0, and Gradle 8.11.1.

    gradle --no-daemon assembleDebug

APK: `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads the debug APK as an artifact.

## Device test

First run the read-only inspection:

    bash scripts/device-test.sh inspect

Then, only when ready, install (without enabling), enable, and verify:

    bash scripts/device-test.sh install
    bash scripts/device-test.sh enable
    bash scripts/device-test.sh verify

To roll back:

    bash scripts/device-test.sh disable
    bash scripts/device-test.sh uninstall

The script does not use `adb root`, remount partitions, or write to the system image. Installation success alone does not prove that the overlay is active; `verify` must show the mask path as the effective framework value.

If the overlay is rejected or has no idmap, collect:

    adb shell cmd overlay list --user current android
    adb shell dumpsys overlay
    adb logcat -d -s OverlayManagerService idmap2 PackageManager

An overlayable/policy rejection means this ordinary data-partition RRO cannot override the framework resource on that firmware. A privileged system integration, OEM overlay slot, or system-image modification would then be required. If the framework lookup changes but an individual launcher still shows circles, that surface may be supplying a drawable that does not consume `config_icon_mask`.

## Scope

This project is separate from the One UI Home patch. The APK contains resources only and no executable code.