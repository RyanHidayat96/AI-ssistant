# Vision and media

Use for screenshot, image, camera, audio, speech, video, OCR, or media-file tasks.

1. Confirm file type, origin, resolution, duration, orientation, timestamp, encoding, and available model/tool capability.
2. Use the smallest crop, frame range, sample, or audio interval that answers the question; preserve the original media and its metadata.
3. Separate the observed visual/audio fact from inference. Note confidence, occlusion, compression, and missing context.
4. For speech, honor the detected/requested language and the transcript confidence. For video, sample the relevant interval before broad extraction.
5. For OCR on a screenshot, prefer the system/UI tree text when available — a rendered tree is more reliable than pixel OCR.
6. Report the source interval/frame, the observation, confidence, and the verification route when media drives an action.

## Report
- Source, interval/frame, observation, confidence, action taken.
