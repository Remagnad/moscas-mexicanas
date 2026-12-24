# Focus Lab

Focus Lab is a diagnostic bench for Camera2 focus controls on the POCO X6 Pro. It is separate from the main preview and capture screen so camera requests, result telemetry and YUV analysis can be inspected without changing the main camera UI.

**Status:** manual focus control on the tested main rear camera path has been confirmed in practice. Focus Lab is no longer being used to prove that basic control is possible. Its remaining controls are optional diagnostics for later work.

For the broader camera inventory, logical/physical mapping and device-level findings, see [DEVICE_FINDINGS.md](DEVICE_FINDINGS.md).

## Open and select a camera

Launch the app, wait for the inventory, and open **Focus Lab — foco e nitidez**.

The screen has its own camera selector directly below the live preview. Selecting an ID closes the previous session and opens the chosen camera for the Focus Lab preview. The main screen also has an independent live-preview selector.

The list passed to Focus Lab contains the camera IDs that the main screen considered preview candidates. These candidates are built from the public `cameraIdList` plus numeric probes `0..5`, filtered for a `SurfaceTexture` output. This is device-specific discovery logic, not a portable Android guarantee.

## Controls

### Manual focus

The slider maps the HAL-advertised range:

- `0`: farthest-focus end.
- `10.0`: nearest-focus end on the tested main-camera path.

The code sends `CONTROL_AF_MODE_OFF` and `LENS_FOCUS_DISTANCE`, then keeps the request in the repeating preview stream. The report records the requested value and, when available, the returned `LENS_FOCUS_DISTANCE` and `LENS_STATE`.

The POCO X6 Pro reports `LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED` for the tested main/logical camera path. Therefore the 0–10 values are HAL units, not diopters or centimeters. Do not convert them into a physical distance.

**Practical result:** the user set the manual focus value to `10.0`; a book was sharp at approximately 10 cm from the camera, while the same setting made it blurry at greater distances. This is direct visual evidence that the manual command changes the focus plane on the tested path. The value `10.0` is not a guaranteed 10 cm distance.

This result is sufficient to establish that manual focus control works on the tested main-camera path. Do not repeat the same basic test unless the camera ID, firmware, request path or implementation changes.

### Native autofocus

- **AF único** sends an AUTO request, with MACRO as a fallback when available.
- **AF contínuo** selects CONTINUOUS_PICTURE or CONTINUOUS_VIDEO when advertised.
- The report tracks AF state transitions and lens state.

These buttons exercise the native Camera2/HAL autofocus implementation. They do not replace it with a custom autofocus algorithm. AF state transitions now include the selected zoom ratio, reported focus distance, lens state and active physical ID when the HAL exposes them.

**Important:** changing zoom does not guarantee a new single-shot AF run. Tap **AF único** at each zoom level and confirm a corresponding `Triggered single AF` entry before comparing single-AF results. For continuous AF, enable it once and observe the result after each zoom adjustment.

The compact report distinguishes manual and automatic focus. It labels `LENS_FOCUS_DISTANCE` as a requested position only when AF is OFF; while an AF mode is active, it records lens-state and AF-state changes. This avoids misreading the default request value (often `0`) as a manual focus command.

### Preview zoom

The zoom slider is located under the Focus Lab preview and camera selector. It starts at the base view and extends to the maximum announced by the selected camera. The preset row provides **BASE**, **2×**, **4×** (when supported) and **MAX**; the slider is available for fine adjustments.

- On API 30+ when the selected camera advertises `CONTROL_ZOOM_RATIO_RANGE`, the app sends `CONTROL_ZOOM_RATIO`.
- Otherwise, it calculates a centered `SCALER_CROP_REGION` using the sensor active array and the advertised maximum digital zoom.
- The report records requested zoom, returned zoom when available, and active physical camera ID.
- Changing zoom while a manual focus sweep is running cancels that sweep so samples from different zoom levels are not mixed.

Zoom is included to investigate the blur seen at higher magnification in the stock camera. It does not by itself improve autofocus. A logical camera may switch physical sensors as zoom changes; if the active physical ID changes at the same point that sharpness changes, that is important evidence. If AF reports a focused state and the image remains soft, the cause may instead be digital upscaling, sensor processing, motion blur or exposure.

### Focus peaking

Focus peaking draws green points over high-contrast edges in the preview. Its source is the Y plane of the YUV stream. The sensitivity slider changes the edge threshold: higher values highlight more edges; lower values keep stronger edges only.

The overlay is a visual aid, not a calibrated focus detector. It does not move the lens or change the sharpness metrics. It is useful when comparing which edges become defined as the manual focus value changes.

Focus peaking is disabled when the HAL cannot provide a YUV analysis stream in the same session as the preview.

### Sharpness metrics

When the HAL accepts a TextureView preview plus a `YUV_420_888` output, Focus Lab samples the central region of the Y plane and calculates:

- Tenengrad (Sobel gradient energy).
- Modified Laplacian.

Both values are normalized by mean luminance. They are relative focus measures, not image-quality scores. Texture, movement, exposure, sharpening and noise reduction can affect them.

When native AF reaches a completed focused or unfocused state while the lens is stationary, Focus Lab collects five YUV frames after the corresponding `SENSOR_TIMESTAMP` and appends their mean Tenengrad and Modified Laplacian to the report. Each summary is tagged with zoom, AF mode/state and active physical ID. It is intended to compare repeated results at the same zoom and scene; it is not a universal sharpness score.

If the HAL rejects the combined preview + YUV session, Focus Lab falls back to preview-only. Manual focus and native AF remain available, but metric analysis and sweep are unavailable.

### Optional nine-position sweep

The sweep is an investigation tool for collecting a rough focus-response curve. It is **not required** to prove manual focus control and is not the production autofocus implementation.

When run, it:

1. Visits nine evenly spaced values across the advertised range.
2. Accepts capture results only for the current target with AF turned OFF.
3. Requires the returned focus value to match the target for three consecutive capture results.
4. Uses `SENSOR_TIMESTAMP` to reject YUV frames older than the confirmed settled-focus result.
5. Excludes targets that do not settle within 2.5 seconds.
6. Collects at least three metric samples for a valid position.
7. Plots the two metrics and estimates the best tested point.

An earlier sweep peaked at the far end for the particular scene used. That result is scene-dependent and should not be treated as a contradiction of the practical close-book test. A focus curve is meaningful only when the target's distance and texture are known and the captured frames correspond to a settled lens position.

## Current findings

- The main rear camera path advertises a focus range up to `10.0`.
- Its calibration is `UNCALIBRATED`; the values are not physical units.
- The direction of the scale is 0 = far and 10 = near.
- Manual focus has a visible optical effect on the tested path, confirmed with a close book target.
- Logical IDs `4` and `5` report physical members `0` and `2`; they are logical entry points, not extra physical sensors.
- IDs `1`, `2` and `3` reported AF mode `OFF` only in the initial inventory. IDs `0`, `4` and `5` advertised AF modes.
- The earlier `CaptureFailure reason=1` events are `REASON_FLUSHED`: the framework reports requests cancelled during session cleanup, not necessarily a sensor or focus failure.

For the complete camera-ID table and the list of established vs. unverified capabilities, see [DEVICE_FINDINGS.md](DEVICE_FINDINGS.md).

## When to use Focus Lab again

Use it when there is a new question to answer, such as:

- Does native AF converge at 1× but fail at 2×, 4× or maximum zoom?
- Does the logical camera switch between physical IDs `0` and `2` at a zoom threshold?
- Does the AF state reach `FOCUSED_LOCKED` or `PASSIVE_FOCUSED` while the preview still looks soft?
- Does a proposed autofocus strategy improve on native AF at the same zoom and subject distance?
- Did a firmware or code change alter returned focus, zoom or lens behavior?

For the repeatable zoom/AF procedure, see [AUTOFOCUS_TEST_PLAN.md](AUTOFOCUS_TEST_PLAN.md).

Do not rerun the same test just to reconfirm that the main camera's manual slider works. The basic capability is already demonstrated.
