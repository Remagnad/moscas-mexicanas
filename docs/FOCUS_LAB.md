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

The slider maps the advertised range from 0 (farthest focus) to the reported minimum-focus limit. Manual control is enabled only when the camera reports a positive minimum-focus range and exposes the LENS_FOCUS_DISTANCE request key.

When the user changes the slider, the app sends CONTROL_AF_MODE_OFF and LENS_FOCUS_DISTANCE. The report compares the requested position with the position returned in CaptureResult, and displays LENS_STATE when available.

A successful request submission alone is not proof that the physical lens moved. Look for a changing reported focus value, a MOVING-to-STATIONARY transition, and a visible change in sharpness.

### Sharpness metrics

When the HAL accepts a session with both TextureView preview and YUV_420_888 output, Focus Lab samples the center region of the Y plane and calculates:

- Tenengrad (Sobel gradient energy)
- Modified Laplacian

Both values are normalized by mean luminance. These are focus measures, not image-quality scores. Scene texture, motion, exposure changes, noise reduction and sharpening can affect them.

If the HAL refuses the combined preview + YUV session, Focus Lab falls back to preview-only. Native AF and manual lens commands remain available, but the contrast sweep is disabled because no image metric can be measured.

### Nine-position focus sweep

The sweep is available only when manual focus and YUV analysis are both available. It:

1. Visits nine evenly spaced values across the range advertised by the HAL.
2. Waits for LENS_STATE to report STATIONARY when that metadata is available, with a bounded timeout.
3. Collects several sharpness samples at each position.
4. Plots Tenengrad and Modified Laplacian as relative curves.
5. Estimates the best tested point using the average of both metrics normalized to their respective maxima.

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
