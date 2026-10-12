# Vision and media

Use for screenshot, image, camera, audio, speech, video, OCR, or media-file tasks.

1. Confirm file type, origin, resolution, duration, orientation, timestamp, encoding, and available model/tool capability.
2. Use the smallest crop, frame range, sample, or audio interval that answers the question; preserve the original media and its metadata.
3. Separate the observed visual/audio fact from inference. Note confidence, occlusion, compression, and missing context.
4. For speech, honour the detected/requested language and the transcript confidence. For video, sample the relevant interval before broad extraction.
5. For OCR on a screenshot, prefer the system/UI tree text when available - a rendered tree is more reliable than pixel OCR.
6. Report the source interval/frame, the observation, confidence, and the verification route when media drives an action.

## Tooling notes that avoid dead ends
- On-device OCR is usually absent; a local OCR engine installed once into the shared cache (or a host-side pass) beats repeated failure. Read text from the accessibility tree or the app's own rendered strings whenever they exist.
- Frame extraction: `ffmpeg -ss <t> -frames:v 1`, audio slices with `-ss/-t`, and always write into `$WD` with a descriptive name.
- Image metadata is evidence: `exiftool`/`identify` for dimensions, EXIF timestamps, and GPS when the task needs provenance.
- Model-side vision: an image reaches the model as an attached part only when the active model supports images. If a task needs vision and the model is text-only, the honest route is a host-side/OCR pass, not re-asking.
- Screen recording needs the platform's own capture path; on Android, `screenrecord` (bounded with `--time-limit`) plus a pull is the workable route.
- Media that is protected/DRM-wrapped needs its key, not better rendering (see media-and-piracy).

## Report
- Source, interval/frame, observation, confidence, artefact paths, action taken.
