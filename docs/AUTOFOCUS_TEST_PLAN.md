# POCO X6 Pro — autofocus test plan

Date: 2026-12-24  
Target: POCO X6 Pro / Android 16 / Camera2  
Test surface: Focus Lab

## Goal

Find out why the stock camera becomes soft at higher zoom and collect evidence for a better autofocus strategy. Do not assume that every soft zoomed image is an autofocus failure.

The new Focus Lab zoom slider controls the preview request. It records requested and returned zoom when available, AF state transitions, reported lens focus, lens movement state and active physical camera ID when the HAL exposes it.

This is an investigation protocol. It does not yet implement a replacement autofocus algorithm.

## Keep the variables controlled

Start with camera ID `0`, the main rear camera path, unless the test specifically targets a logical camera.

Use one detailed, stationary target with fine print or textured edges. Keep the phone supported, use good steady lighting, and avoid reflections. Do not move the phone or target while changing zoom. Keep the target near the center of the frame because the current AF trigger uses the camera's default metering region.

For the first pass, use a subject at a distance where the main camera can focus reliably. Do not start at the closest macro distance.

## Test sequence

For the **single-AF pass**, repeat this complete operation independently at every zoom level:

1. Set zoom to the requested value.
2. Wait roughly one second for the preview and any logical-camera routing to settle.
3. Tap **AF único** once. The report must contain a new `Triggered single AF using AUTO` line with that zoom.
4. Wait until the AF state reaches `FOCUSED_LOCKED` or `NOT_FOCUSED_LOCKED`, or until the lens stops moving.
5. Note whether the result looks sharp or soft.
6. Do not change zoom until this result has been observed.

Changing zoom does not automatically retrigger single-shot `AF_AUTO`. If the report only contains one `Triggered single AF` line, only that zoom level had an explicit single-AF test.

For the separate **continuous-AF pass**, tap **AF contínuo** once, then step through the same zoom levels. Let each zoom level settle before moving to the next one. Observe whether the lens moves or the AF state changes after each zoom adjustment.

Test these levels, limited by the maximum announced by the selected camera:

- 1× (baseline)
- 2×
- 4×
- Maximum available zoom

If the zoom range does not include one of these values, use the closest supported value and preserve the actual requested/returned ratio in the report.

After the single-AF pass, switch to **AF contínuo** and repeat the same sequence. Then copy the report using **Copiar relatório**.

Repeat the sequence at a second subject distance. Keep the same target type and lighting as closely as possible.

## What the report captures

The report is intentionally compact: `LENS_FOCUS_DISTANCE` is labelled as a requested manual focus value only while `CONTROL_AF_MODE_OFF` is active. During AF, the app logs AF state and lens movement transitions instead of printing every frame's focus value. A zero in the request field while AF is active is not a manual instruction to focus at zero.

For each distinct zoom/result combination:

- requested zoom ratio
- returned `CONTROL_ZOOM_RATIO`, or crop-derived ratio when using the compatibility path, if available
- active physical camera ID when the logical multi-camera result key is exposed
- AF state transitions and AF mode
- reported `LENS_FOCUS_DISTANCE`
- `LENS_STATE` (`MOVING` / `STATIONARY`)

The YUV preview analysis continues to calculate Tenengrad and Modified Laplacian. When an AF result reports a completed focused/unfocused state and the lens is stationary, the app collects five timestamp-matched YUV frames and adds their mean to the report, tagged with zoom, AF mode/state and active physical ID. This is a contrast sample of the frame stream at the reported AF outcome, not an independent proof of focus.

Compare those metrics **within the same zoom setting**. Do not directly compare their raw values between 1× and 4×: zoom changes the sampled image scale and resampling, which can change the metric even when the optical focus is unchanged.

## How to interpret the results

### AF does not converge

Evidence:
- AF state remains scanning, becomes `NOT_FOCUSED_LOCKED`, or never reaches a focused state.
- Lens state or reported focus does not settle.
- The preview remains soft after AF stops.

This points toward an autofocus/control/convergence problem. Compare single AF with continuous AF and then compare with manual focus at the same zoom.

### AF reports focused, but image remains soft

Evidence:
- AF reports `FOCUSED_LOCKED` or `PASSIVE_FOCUSED`.
- The lens is stationary.
- The preview still looks soft.

This suggests the blur may not be caused by focus alone. Candidate causes include digital upscaling, sharpening/noise-reduction behavior, motion blur, exposure time, or a lens/sensor change. The current telemetry does not yet capture all exposure and image-processing parameters, so it cannot conclusively distinguish them.

### Active physical ID changes at a zoom level

If the active physical ID changes near the point where the image becomes soft, the logical camera may be switching between physical modules. Record the exact zoom and AF state at that transition. A focus calibration or focus behavior difference between the modules may be involved.

If the active physical ID is not reported, do not guess which sensor produced the frame.

### Manual focus sharpens the same zoomed view

If native AF leaves the target soft but manual focus can make it sharp at the exact same zoom and distance, that is strong evidence that the optical path can form a sharper image and the native AF path is not choosing the right focus position reliably.

If manual focus also looks soft while AF reports focused, investigate zoom/resampling, sensor routing and image processing before changing the autofocus algorithm.

## Next implementation gate

Do not build continuous contrast-detection autofocus from one run. First collect at least:

- a 1× / 2× / 4× / maximum-zoom single-AF pass;
- the same pass using continuous AF;
- a repeat at a second subject distance;
- one manual-focus comparison at the zoom level where the stock camera looks soft.

Once the reports show whether the issue is AF convergence, physical-camera switching or softness despite a focused lens, implement the next targeted experiment. Possible next steps include controlled AF trigger timing, focus-state hysteresis, contrast-based fine adjustment around the native AF result, or per-physical-camera focus calibration. The correct choice depends on the collected results.
