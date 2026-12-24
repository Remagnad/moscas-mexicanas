# Focus Lab

Focus Lab is a diagnostic screen for investigating focus control on the POCO X6 Pro. It is deliberately separate from the main preview and capture test flow.

## Open the screen

Launch the app, wait for the camera inventory and live preview selector, then tap **Focus Lab — foco e nitidez**. The screen receives the camera IDs that the main preview was able to configure.

Each camera is opened independently. A camera that cannot be opened or streamed reports its error without blocking the rest of the app.

## What it tests

### Capability inspection

For the selected camera, the screen records:

- `LENS_INFO_MINIMUM_FOCUS_DISTANCE`
- `LENS_INFO_FOCUS_DISTANCE_CALIBRATION`
- `CONTROL_AF_AVAILABLE_MODES`
- `REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR`
- whether `LENS_FOCUS_DISTANCE` appears in the available request keys

A minimum focus distance of zero means the lens reports fixed focus. A positive value means a focus range is advertised; it does **not** prove that a third-party request can move the actuator.

The focus calibration flag matters. APPROXIMATE and CALIBRATED values are in diopters. UNCALIBRATED values are only HAL units and must not be interpreted as physical distances. The UI labels those values as raw units.

### Native autofocus

- **AF único** sends an AUTO (or MACRO fallback) AF trigger.
- **AF contínuo** selects CONTINUOUS_PICTURE or CONTINUOUS_VIDEO when announced.
- The screen displays AF state transitions and the reported lens state.

These controls test what the HAL already offers; they do not replace the native algorithm.

### Manual focus

The slider maps the advertised range from 0 (farthest focus) to the reported minimum-focus limit. Manual controls are offered when the camera reports a positive minimum-focus range. Request acceptance and the returned CaptureResult value are separate runtime checks.

When the user changes the slider, the app sends CONTROL_AF_MODE_OFF and LENS_FOCUS_DISTANCE. The report compares the requested position with the position returned in CaptureResult, and displays LENS_STATE when available.

A successful request submission alone is not proof that the physical lens moved. Look for a changing reported focus value, a MOVING-to-STATIONARY transition, and a visible change in sharpness.

### Focus peaking

The preview can show a green edge overlay. Enable **Focus peaking** below the preview and adjust sensitivity: higher sensitivity highlights more contrast edges; lower sensitivity keeps only stronger edges. The overlay is calculated from the Y plane of the YUV stream and is a visual aid, not a calibrated focus detector. The YUV stream is selected to match the preview aspect ratio when the HAL offers a suitable size. The toggle and sensitivity control are disabled when the camera cannot provide a YUV analysis stream; the selected YUV dimensions are included in the copied report.

Focus peaking does not move the lens and does not change the sharpness metrics. It only helps identify which visible edges become more defined as the manual focus slider moves.

### Sharpness metrics

When the HAL accepts a session with both TextureView preview and YUV_420_888 output, Focus Lab samples the center region of the Y plane and calculates:

- Tenengrad (Sobel gradient energy)
- Modified Laplacian

Both values are normalized by mean luminance. These are focus measures, not image-quality scores. Scene texture, motion, exposure changes, noise reduction and sharpening can affect them.

If the HAL refuses the combined preview + YUV session, Focus Lab falls back to preview-only. Native AF and manual lens commands remain available, but the contrast sweep is disabled because no image metric can be measured.

### Nine-position focus sweep

The sweep is available only when manual focus and YUV analysis are both available. It:

1. Visits nine evenly spaced values across the range advertised by the HAL.
2. Accepts only results from requests with AF turned OFF and the current manual target.
3. Requires the returned focus value to be within a small tolerance of the target for three consecutive capture results. MOVING or out-of-tolerance results reset the settling counter.
4. Uses CaptureResult SENSOR_TIMESTAMP to ignore YUV frames captured before the lens was confirmed settled. If the target is not reached within 2.5 seconds, that position is recorded as a timeout and excluded rather than sampling a potentially stale focus position.
5. Collects at least three sharpness samples at each accepted position.
6. Plots Tenengrad and Modified Laplacian as relative curves.
7. Estimates the best tested point using the average of both metrics normalized to their respective maxima.

This is a coarse diagnostic sweep, not yet the production autofocus algorithm. It does not estimate subject distance and does not save images. The point selected by the sweep is left applied while the Focus Lab screen remains open.

## Suggested test protocol

For each candidate camera ID:

1. Point at a detailed, stationary subject in good light.
2. Record the capability section and whether YUV analysis became available.
3. Try AF único and AF contínuo where supported.
4. If manual focus is enabled, move the slider between the far and near ends and observe the preview, reported focus value and LENS_STATE.
5. Run the nine-position sweep and inspect whether the two curves show a clear peak.
6. Copy the report before switching to another camera.

Use a stable phone position and avoid pointing at a blank wall. A flat or textureless scene cannot provide a reliable contrast peak.

## Interpretation limits

- Camera2 metadata is the HAL's advertised contract, not proof of actuator behavior.
- A missing result key may mean the HAL does not report the value; it does not necessarily prove the actuator is physically fixed.
- A stationary lens state can mean either a fixed lens or a lens that has finished moving.
- A focus sweep can find a local contrast maximum, but it can be misled by low texture, motion, flicker or changing exposure.
- Do not implement continuous CDAF based on one sweep alone. First compare repeated sweeps, distances, light levels and lens IDs on the actual POCO X6 Pro.


## Findings from the first POCO X6 Pro run

The first shared inventory reported only camera IDs `0` and `1` through the public `cameraIdList`. Numeric IDs `2` through `5` were obtained through metadata probes and must remain classified as probed IDs, not ordinary public camera IDs.

The saved inventory identifies:

- ID `0`: back-facing 4624×3472 sensor, focal length 4.71 mm, AF modes advertised.
- ID `1`: front-facing 2304×1728 sensor, AF OFF only.
- ID `2`: back-facing 3264×2448 sensor, focal length 1.65 mm, AF OFF only; consistent with the ultra-wide module.
- ID `3`: back-facing 1600×1200 sensor, focal length 2.0 mm, AF OFF only; consistent with the macro module.
- IDs `4` and `5`: logical multi-camera devices whose physical ID set is `{0, 2}`. They are not two additional physical sensors.

The ID 0 / ID 4 / ID 5 focus reports advertise a positive maximum focus range of 10.0 and AF modes. Their calibration is UNCALIBRATED, so this is a HAL control scale, not diopters or a distance in meters. Zero is the farthest focus setting; 10 is the nearest advertised setting.

The first nine-position sweeps on IDs 0 and 4/5 produced a monotonic decrease in both sharpness metrics as the requested focus value increased. The highest measured contrast was at zero for the scene used in that run. This is compatible with a far-distance subject, but by itself it does not prove that the lens followed every command. The new build logs the requested focus, returned focus, lens state, actual frame counts per sweep point, and the active physical ID when the HAL exposes it. It also records AF state transitions.

The initial `CaptureFailure reason=1` messages are `REASON_FLUSHED`, which indicates a request was cancelled by `abortCaptures()`; the app uses that during session cleanup. They are now labeled as cancellation rather than a generic camera failure.

## Latest practical observation

In the latest user-run test, manual position `10.0` produced a sharp book image only when the book was approximately 10 cm from the camera; at greater distances, the scene became blurry. This is consistent with `10.0` being the nearest-focus end of this HAL's uncalibrated control range. It is a useful real-world observation, but it does not convert the HAL value into centimeters or prove that the minimum focus distance is exactly 10 cm. The earlier sweep peaked at `7.5`, so a repeat after the stricter synchronization change will help determine whether that peak was genuine or influenced by stale frames.

## Recommended repeatability test

Use camera ID `0` first. Keep the phone supported and lighting constant during each sweep.

1. Aim at a detailed subject at a close but safe focus distance (for example, printed text on a book around 30–40 cm away) and run one sweep.
2. Aim at a detailed subject several metres away and run another sweep.
3. Compare the best position and the per-position returned focus values / lens states.
4. Enable focus peaking and compare the highlighted edges while manually moving through the range. Raise sensitivity only when too few edges are visible; lower it if the overlay becomes dense.
5. Run the corrected sweep and check that each accepted position has at least three matching-focus frames and at least three metric samples. Timeout positions should not appear as valid points in the graph.
6. Run AF único separately at each distance and capture the AF state transitions before entering manual mode.
7. Only then repeat through logical ID `4` or `5`, noting the active physical ID if the HAL reports it.

Interpretation:
- If returned focus follows the target and LENS_STATE reports MOVING then STATIONARY, that is strong evidence of actuator response.
- If the active physical ID changes on a logical camera, note which sensor backed the image for each point.
- If both metrics peak at different ends for near and far subjects, that is strong evidence that the manual focus control is effective.
- If requested focus changes but returned focus remains fixed, or no per-frame result is delivered, treat the control path as unverified; do not build CDAF on it yet.
- If both sweeps still peak at zero, repeat with a different textured target before concluding that the lens cannot move.
