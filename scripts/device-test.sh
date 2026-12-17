#!/usr/bin/env bash
set -euo pipefail

PACKAGE="com.remagnad.moscasmexicanas.iconsquircle"
APK="${APK:-app/build/outputs/apk/rro/app-rro.apk}"
USER_ID="current"

need_adb() {
  command -v adb >/dev/null 2>&1 || { echo "adb not found" >&2; exit 1; }
  adb get-state >/dev/null 2>&1 || { echo "No connected/authorized ADB device" >&2; exit 1; }
}

inspect() {
  echo '== Device =='
  adb shell getprop ro.product.model
  adb shell getprop ro.build.version.release
  adb shell getprop ro.build.version.sdk
  echo '== Framework package =='
  adb shell pm path android
  echo '== Effective icon mask =='
  adb shell cmd overlay lookup android android:string/config_icon_mask || true
  echo '== Round-icon flag =='
  adb shell cmd overlay lookup android android:bool/config_useRoundIcon || true
  echo '== Overlays targeting android =='
  adb shell cmd overlay list --user "$USER_ID" android || true
  echo '== Framework overlay target details =='
  adb shell cmd overlay dump android || true
  echo '== Relevant OverlayManager state =='
  adb shell dumpsys overlay | grep -i -C 3 -E 'config_icon_mask|adaptive_icon_shape|moscasmexicanas|framework-res' || true
}

need_adb
case "${1:-}" in
  inspect) inspect ;;
  install)
    [[ -f "$APK" ]] || {
      echo "RRO APK not found: $APK" >&2
      echo "Build with: gradle --no-daemon assembleDebug && bash scripts/package-rro.sh" >&2
      exit 1
    }
    adb install -r "$APK"
    echo '== Overlay registry =='
    adb shell cmd overlay list --user "$USER_ID" android
    echo '== Experimental overlay IDMAP =='
    adb shell cmd overlay dump "$PACKAGE" || true
    echo '== Recent overlay/package diagnostics =='
    adb logcat -d -s OverlayManagerService idmap2 PackageManager | tail -n 100
    ;;
  enable) adb shell cmd overlay enable --user "$USER_ID" "$PACKAGE" ;;
  disable) adb shell cmd overlay disable --user "$USER_ID" "$PACKAGE" ;;
  verify)
    adb shell cmd overlay list --user "$USER_ID" android
    adb shell cmd overlay lookup android android:string/config_icon_mask
    ;;
  uninstall)
    adb shell cmd overlay disable --user "$USER_ID" "$PACKAGE" >/dev/null 2>&1 || true
    adb uninstall "$PACKAGE"
    ;;
  *)
    echo 'Usage: device-test.sh {inspect|install|enable|disable|verify|uninstall}'
    exit 2
    ;;
esac
