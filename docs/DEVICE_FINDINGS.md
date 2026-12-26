# POCO X6 Pro — device findings

Date: 2026-12-24  
Device: Xiaomi POCO X6 Pro (model 2311DRK48G)  
Android: 16 / API 36  
SoC: MediaTek Dimensity 8300-Ultra

This document records observations gathered on the target phone. It separates what Android exposes publicly, what the app discovers by probing, and what has been directly verified by runtime behavior. Camera IDs are vendor/HAL identifiers, not guaranteed to be stable across firmware versions.

## Executive summary

- The public Camera2 list contains IDs `0` and `1`.
- Probing additional numeric IDs discovers IDs `2` through `5` on this firmware. They are not members of the public `cameraIdList` result, so they are treated as vendor-specific discoveries rather than portable Android API guarantees.
- IDs `4` and `5` are logical multi-camera devices exposing physical IDs `0` and `2`. They are alternate logical entry points, not two extra physical sensors.
- ID `0` advertises a manual focus range ending at `10.0`. Its focus calibration is `UNCALIBRATED`, so the value is not diopters and cannot be converted directly to centimeters.
- Manual focus control on the main rear camera has been verified in practice: at the near-end command (`10.0`), a book became sharp at approximately 10 cm; at longer distances, that same setting left the book blurry. This is direct evidence that the control changes the usable focus plane. It is not a calibrated measurement of the lens's minimum focusing distance.
- The main preview and Focus Lab both provide a camera selector. The selector offers candidate IDs for which the HAL advertises a `TextureView` output.
- The basic question “can this app control focus manually?” is answered: **yes, on the tested main-camera path**. Repeating that same proof test is not a current milestone.

## Camera IDs and likely sensor mapping

| ID | How discovered | Facing / type | Reported characteristics | Current interpretation |
|---|---|---|---|---|
| `0` | Public `cameraIdList` | Back | 4624×3472; focal length 4.71 mm; AF modes advertised; minimum focus range 10.0 | Main rear camera path |
| `1` | Public `cameraIdList` | Front | 2304×1728; AF mode `OFF` only | Front camera path; native AF was not advertised in the report |
| `2` | Numeric ID probe | Back | 3264×2448; focal length 1.65 mm; AF mode `OFF` only | Consistent with the ultra-wide module |
| `3` | Numeric ID probe | Back | 1600×1200; focal length 2.0 mm; AF mode `OFF` only | Consistent with the macro module |
| `4` | Numeric ID probe | Logical multi-camera | Physical ID set `{0, 2}`; focus range/AF metadata resembles ID 0 | Logical camera entry point, not an additional physical sensor |
| `5` | Numeric ID probe | Logical multi-camera | Physical ID set `{0, 2}`; focus range/AF metadata resembles ID 0 | Another logical camera entry point for the same physical pair |

The public list and the additional probes must not be conflated. A successful `getCameraCharacteristics(id)` probe proves that metadata can be read; it does not, by itself, prove that `openCamera()`, preview, JPEG, RAW, or every output combination will work for that ID.

The app currently builds its preview-selector candidates from the public list plus numeric probes `0..5`, then filters for IDs that announce a `SurfaceTexture` output. Actual open/session success is still a runtime property of each ID and stream combination.

The sensor mapping above is based on the reported facing, image dimensions, focal length and the logical-to-physical relationship. It is a strong working interpretation, not a teardown-level identification of each sensor.

## Logical and physical camera relationship

IDs `4` and `5` both report physical camera IDs `0` and `2`. This means the HAL exposes logical camera devices that can represent a coordinated main/ultra-wide pair.

Important distinctions:

- IDs `4` and `5` should not be counted as two new physical modules.
- A logical camera may switch or coordinate physical sensors internally.
- A physical ID appearing in `physicalCameraIds` does not automatically mean it can be opened as an independent top-level Camera2 device.
- The active physical ID result is useful when the HAL actually returns it. If it is absent, the app cannot infer which physical sensor produced a frame merely from the logical ID.

The app contains a diagnostic path for requesting outputs routed to physical IDs `0` and `2` in one logical capture session. Treat simultaneous dual-stream operation as unconfirmed until a current device report records successful frames from both outputs in the same session.

## Focus control — confirmed result

### HAL metadata

For ID `0` (and the logical entries `4` / `5` in the reports), the focus metadata includes:

- `LENS_INFO_MINIMUM_FOCUS_DISTANCE = 10.0`
- `LENS_INFO_FOCUS_DISTANCE_CALIBRATION = UNCALIBRATED`
- AF modes are advertised.
- The app can send `CONTROL_AF_MODE_OFF` together with `LENS_FOCUS_DISTANCE`.

Because the calibration is `UNCALIBRATED`, the 0–10 scale must be treated as a vendor/HAL control scale. The direction reported by the HAL is:

- `0`: farthest-focus end.
- `10.0`: nearest-focus end advertised by the HAL.

Do not label these values as meters, centimeters, or diopters.

### Practical validation

The user tested the manual slider against a book:

- At command `10.0`, the book was sharp when it was approximately 10 cm from the camera.
- With the same near-end focus command, the book became blurry when moved farther away.

This establishes that manual focus is not merely an accepted API call: the command has a visible, distance-dependent optical effect on the tested path. It also shows why the scale must not be interpreted as a physical distance: the HAL does not provide a calibrated conversion.

The practical result is enough to stop repeating basic “does manual focus work?” tests. Further focus measurements should be tied to a specific engineering question, such as building a distance-aware autofocus strategy or comparing the logical camera's active physical sensor.

### What Focus Lab sends and reads

The manual control sends:

- `CONTROL_AF_MODE_OFF`
- `LENS_FOCUS_DISTANCE` with the slider value

The capture callback records, when present:

- requested focus value from the request
- returned `LENS_FOCUS_DISTANCE` from `TotalCaptureResult`
- `LENS_STATE` (`MOVING` / `STATIONARY`)
- active physical camera ID for logical devices when the result key is available
- AF state transitions for native AF modes

A missing result key means the HAL did not report that value; it is not automatically proof that the actuator did not move. The visible book test is the current direct evidence of optical response.

## Native autofocus and fixed-focus candidates

The initial reports show AF modes on IDs `0`, `4`, and `5`. IDs `1`, `2`, and `3` reported `AF_OFF` only.

This means the app can expose native AF controls only for IDs that advertise a usable AF mode. It does not mean that the AF algorithm is good, that every logical camera entry uses the same physical module in every scene, or that a manual focus scale is available on all modules.

The current Focus Lab buttons send Camera2's native AF requests. They do not implement a replacement autofocus algorithm.

## Preview and analysis facilities

The app has two independent places to choose a camera:

1. The main screen's live-preview selector.
2. The selector directly below the preview inside Focus Lab.

Both selectors are intended to switch the camera being displayed, not merely change a label.

Focus Lab can additionally request a YUV stream alongside the preview. When the HAL accepts that session, the app calculates:

- Tenengrad (Sobel gradient energy)
- Modified Laplacian
- Focus-peaking edge points for the green overlay

These are contrast-based diagnostic tools. They are not a replacement autofocus system and do not measure subject distance.

The nine-position sweep was added to characterize the focus response and collect repeatable sharpness samples. It now waits for the returned focus value to match the requested target for multiple consecutive frames and uses sensor timestamps to reject older YUV frames. It is optional diagnostic tooling, not a required proof step for manual focus.

An earlier sweep showed its highest contrast at the far end for the particular scene used. That result should not override the later direct book test: a contrast sweep depends on the subject distance, texture, motion, exposure and frame synchronization.

### Zoom and autofocus investigation

The current Focus Lab development build adds a zoom slider below the preview. It uses `CONTROL_ZOOM_RATIO` when the selected camera advertises a zoom-ratio range, and otherwise falls back to a centered `SCALER_CROP_REGION` derived from the sensor active array and `SCALER_AVAILABLE_MAX_DIGITAL_ZOOM`.

The capture report now associates zoom requests/results with AF state transitions, reported lens focus, lens state and the active physical ID when available. This is intended to distinguish several possible causes of softness at higher magnification:

- autofocus not converging to the correct focus position;
- a logical camera switching to a different physical sensor;
- a focused image becoming soft through digital crop/upscaling or processing;
- motion blur or exposure-related softness.

The zoom control and telemetry have been added to the app, but the available saved device reports do not yet establish the actual zoom range, routing thresholds, or which of these causes explains the stock-camera blur. Those are the next on-device measurements. Follow [AUTOFOCUS_TEST_PLAN.md](AUTOFOCUS_TEST_PLAN.md) for the controlled comparison at 1×, 2×, 4× and maximum supported zoom.

## First zoom/autofocus report — 2026-12-24

The user supplied a Focus Lab report covering camera IDs `0`, `4` and `5`.

### Confirmed from the report

- Camera ID `0` advertises `CONTROL_ZOOM_RATIO` from `1.00×` to `10.00×`.
- Requests for `1×`, `2×`, `4×` and `10×` were returned at the same ratios.
- ID `0` reports native AF modes `AUTO`, `MACRO`, `CONTINUOUS_VIDEO` and `CONTINUOUS_PICTURE`.
- ID `0` showed an explicit single-AF sequence at `1×`: `ACTIVE_SCAN` followed by `FOCUSED_LOCKED`, with the lens stationary in the final result.
- Continuous AF on ID `0` produced both `PASSIVE_UNFOCUSED` and `PASSIVE_FOCUSED` states, and the lens state changed between `MOVING` and `STATIONARY`.
- Logical IDs `4` and `5` expose physical IDs `0` and `2`. In the supplied results where the active physical ID was reported, it was `0`; no result in this report demonstrated a switch to physical ID `2`.

### What this report does not establish

- The report contains explicit `Triggered single AF using AUTO` entries at `1×`, but not a separate single-AF trigger at each of `2×`, `4×` and `10×`. Those zoom levels therefore do not constitute a completed per-level single-AF comparison.
- No visual sharpness observation or measurement values were included alongside the copied report. An AF state of `FOCUSED_LOCKED` means the HAL declared focus; it does not prove the displayed image was sharp.
- The active physical ID was sometimes not reported, so the absence of an observed switch to ID `2` is not proof that switching is impossible.
- The output showed many per-frame focus-distance values while AF was active. In those frames, the request's `LENS_FOCUS_DISTANCE=0.000` was a default request value, not a manual command. The diagnostic logger has since been corrected to label it as a manual request only when AF mode is OFF.

The next meaningful pass is a controlled per-zoom single-AF test on ID `0`, with one explicit AF trigger at each zoom and a visual sharp/soft observation. Then repeat the same levels using continuous AF. The updated procedure is in [AUTOFOCUS_TEST_PLAN.md](AUTOFOCUS_TEST_PLAN.md).
## What is established vs. still open

### Established

- Public Camera2 IDs `0` and `1` were enumerated.
- Numeric probes exposed metadata for IDs `2` through `5` on the tested firmware.
- IDs `4` and `5` declare physical members `0` and `2`.
- The main-camera focus scale and its uncalibrated nature were read from Camera2 metadata.
- Manual focus commands visibly change the focus plane on the tested main-camera path.
- The main app and Focus Lab contain camera selectors and live preview paths.
- Focus Lab's manual request path, result telemetry, YUV analysis and optional sweep are implemented.

### Not yet established by the available saved reports

- A calibrated conversion from HAL focus values to subject distance.
- Exact minimum-focus distance in centimeters.
- Whether every probed ID independently opens and supports every advertised output on the current firmware.
- Reliable simultaneous streaming from physical IDs `0` and `2` through a logical session.
- Complete RAW/DNG behavior and maximum-resolution still capture for every candidate ID.
- Whether Xiaomi's stock camera uses additional privileged controls, vendor tags or private services that materially improve image processing.
- A custom autofocus algorithm that outperforms the vendor's native AF.

## Project decision

Manual focus control on the tested main-camera path is considered **demonstrated**. Do not spend another round repeating the same basic test.

Keep the slider, native AF buttons, telemetry, focus peaking and sweep as diagnostic tools. Use them only when answering a new question—for example, mapping the response curve, testing a new sensor path, or evaluating an autofocus algorithm. The next implementation work should build on the confirmed control path rather than block on another proof-of-concept sweep.


## Simultaneous independent Camera2 streams — 2026-12-26

The user confirmed a successful simultaneous-stream test using two independent
Camera2 devices:

- ID 0 is listed publicly and opens successfully.
- ID 2 is absent from `cameraIdList`, but numeric probing retrieves its
  characteristics and `openCamera("2")` succeeds.
- Both `openCamera(0)` and `openCamera(2)` returned `onOpened SUCCESS`.
- Each device configured its own 640×480 YUV_420_888 ImageReader and its own
  CameraCaptureSession.
- Both repeating requests remained active concurrently and delivered frames.
- Final user-reported frame counts at manual stop: ID 0 = 345; ID 2 = 242.

This proves independent simultaneous main + ultra-wide streaming through
Camera2 on the tested firmware. It also demonstrates why numeric probing
must remain part of device discovery: `cameraIdList` is not the full inventory.

CameraX's ProcessCameraProvider only listed IDs 0 and 1 on this firmware.
Its public concurrent combination list showed 0 + 1, not the hidden ID 2.
The working 0 + 2 route therefore uses Camera2 directly.

A separate attempt to open ID 0 alongside logical ID 4 at 0.6× crashed the
application. IDs 4 and 5 both expose physical members 0 and 2; they are not
independent main and ultra-wide modules. This pairing is not the active
implementation path and its crash cause remains unconfirmed.

The first successful 0 + 2 run emitted an ImageReader "Image is already closed"
error near manual stop and a capture failure reason 1 when the user stopped
the test. The app's cleanup path has been revised so ImageReader callbacks
and teardown execute on the same camera Handler, normal stop no longer calls
`abortCaptures()`, and expected post-stop capture cancellations are ignored.
That cleanup revision requires re-validation on the phone.

Timestamp synchronization has not yet been established. The next test records
chronologically paired image timestamp deltas (median, p95, min, max), then
tests larger YUV outputs and longer continuous runs. Paired timestamps alone
will not prove geometric calibration or exposure synchronization.
