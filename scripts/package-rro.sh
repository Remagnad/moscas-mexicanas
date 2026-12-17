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

for tool in zip unzip python3 keytool; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Required tool was not found: $tool" >&2
        exit 1
    fi
done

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
find "$UNPACKED" -type f -name 'classes*.dex' -delete
if find "$UNPACKED" -type f -name 'classes*.dex' -print -quit | grep -q .; then
    echo "Failed to remove DEX files from the overlay APK." >&2
    exit 1
fi

if [[ ! -f "$UNPACKED/resources.arsc" ]]; then
    echo "Input APK does not contain a root resources.arsc." >&2
    exit 1
fi

# Android 11+ requires resources.arsc to be uncompressed. Store it separately;
# compressing the rest of the resource-only APK keeps the artifact small.
(
    cd "$UNPACKED"
    mapfile -d '' OTHER_FILES < <(find . -type f ! -path './resources.arsc' -printf '%P\0' | sort -z)
    if (( ${#OTHER_FILES[@]} > 0 )); then
        zip -q -X -9 "$UNSIGNED_APK" "${OTHER_FILES[@]}"
    fi
    zip -q -X -0 "$UNSIGNED_APK" resources.arsc
)

# Align every uncompressed entry, including resources.arsc, before signing.
"$ZIPALIGN" -f 4 "$UNSIGNED_APK" "$ALIGNED_APK"
"$ZIPALIGN" -c -v 4 "$ALIGNED_APK"

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias androiddebugkey \
    --ks-pass pass:android \
    --key-pass pass:android \
    --out "$OUTPUT_APK" \
    "$ALIGNED_APK"

"$APKSIGNER" verify --verbose "$OUTPUT_APK"
"$ZIPALIGN" -c -v 4 "$OUTPUT_APK"

# Check the actual ZIP entry method and data offset, not just the archive's
# general alignment. This catches the Android 11+ install failure seen on-device.
python3 - "$OUTPUT_APK" <<'PY'
import struct
import sys
import zipfile

apk_path = sys.argv[1]
with zipfile.ZipFile(apk_path) as apk:
    try:
        entry = apk.getinfo("resources.arsc")
    except KeyError:
        raise SystemExit("Invalid RRO artifact: resources.arsc is missing.")

    if entry.compress_type != zipfile.ZIP_STORED:
        raise SystemExit("Invalid RRO artifact: resources.arsc is compressed.")

    with open(apk_path, "rb") as stream:
        stream.seek(entry.header_offset)
        header = stream.read(30)
        if len(header) != 30 or header[:4] != bytes((0x50, 0x4B, 0x03, 0x04)):
            raise SystemExit("Invalid RRO artifact: malformed resources.arsc ZIP header.")
        name_length, extra_length = struct.unpack_from("<HH", header, 26)
        data_offset = entry.header_offset + 30 + name_length + extra_length

    if data_offset % 4:
        raise SystemExit(
            f"Invalid RRO artifact: resources.arsc data offset {data_offset} is not 4-byte aligned."
        )

    if any(name.rsplit("/", 1)[-1].startswith("classes") and name.endswith(".dex")
           for name in apk.namelist()):
        raise SystemExit("Invalid RRO artifact: a DEX file is still present.")

    print(f"resources.arsc: stored, data offset {data_offset} (4-byte aligned)")
PY

echo "Created installable code-free RRO APK: $OUTPUT_APK"
