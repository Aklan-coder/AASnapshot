# AASnapshot

A minimal Android camera app built with **CameraX** and **Jetpack Compose**.

## Features

**Photo capture** — saved to `Pictures/AASnapshot` via MediaStore
 **Video recording with audio** — saved to `Movies/AASnapshot`
 **Torch / flash toggle** — back camera only
 **Front / back camera switching**
- Runtime permission handling for camera and microphone

## Tech stack

- **Language:** Kotlin
- **UI:** Jetpack Compose (Material 3)
- **Camera:** CameraX (`androidx.camera.core`, `androidx.camera.video`, `androidx.camera.view`)
- **Storage:** MediaStore API (scoped storage, Android 10+ compatible)
- **Min SDK:** 24 (Android 7.0)

## Architecture

Single-Activity app with Compose UI. CameraX use cases (`Preview`, `ImageCapture`,
`VideoCapture`) are bound to the Activity lifecycle through a `DisposableEffect`,
which guarantees the camera is released cleanly when the screen leaves the
composition (configuration change, navigation, or Activity finish).

## Permissions

The app requests these at runtime on first launch:

- `android.permission.CAMERA`
- `android.permission.RECORD_AUDIO`
