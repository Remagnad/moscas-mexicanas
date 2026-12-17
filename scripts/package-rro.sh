#!/usr/bin/env bash
set -euo pipefail

INPUT_APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
OUTPUT_APK="${2:-app/build/outputs/apk/rro/app-rro.apk}"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-${ANDROID_SDK_ROOT}/build-tools/36.0.0}"
ZIPALIGN="${BUILD_TOOLS}/zipalign"
APKSIGNER="${BUILD_TOOLS}/apksigner"
KEYSTORE="${ANDROID_DEBUG_KEYSTORE:-${HOME}/.android/debug.keystore}"

if [[ ! -f "$INPUT_APK" ]]; then
    echo "Input APK not found: $INPUT_APK" >&2
    exit 1
fi

for tool in "$ZIPALIGN" "$APKSIGNER"; do
    if [[ ! -x "$tool" ]]; then
        echo "Android build tool not found or not executable: $tool" >&2
        exit 1
    fi
done

if ! command -v keytool >/dev/null 2>&1; then
    echo "keytool was not found. Install a JDK and retry." >&2
    exit 1
fi

mkdir -p "$(dirname "$KEYSTORE")" "$(dirname "$OUTPUT_APK")"

if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass android \
        -alias androiddebugkey \
        -keypass android \
        -dname "CN=Android Debug,O=Android,C=US" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
UNPACKED="$TMP_DIR/unpacked"
UNSIGNED_APK="$TMP_DIR/rro-unsigned.apk"
ALIGNED_APK="$TMP_DIR/rro-aligned.apk"

mkdir -p "$UNPACKED"
unzip -q "$INPUT_APK" -d "$UNPACKED"

# AAPT/Gradle generates R classes for normal application builds. RRO packages must not ship DEX.
find "$UNPACKED" -maxdepth 1 -type f -name 'classes*.dex' -delete
if find "$UNPACKED" -maxdepth 1 -type f -name 'classes*.dex' -print -quit | grep -q .; then
    echo "Failed to remove DEX files from the overlay APK." >&2
    exit 1
fi

(
    cd "$UNPACKED"
    zip -q -X -r "$UNSIGNED_APK" .
)

"$ZIPALIGN" -f -p 4 "$UNSIGNED_APK" "$ALIGNED_APK"
"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias androiddebugkey \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$OUTPUT_APK" \
    "$ALIGNED_APK"

"$APKSIGNER" verify --verbose "$OUTPUT_APK"
if unzip -l "$OUTPUT_APK" | grep -Eq 'classes([0-9]+)?\.dex'; then
    echo "Invalid RRO artifact: a DEX file is still present." >&2
    exit 1
fi

echo "Created code-free RRO APK: $OUTPUT_APK"
