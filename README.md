# Face Orbit for Android

Sorts the photos on your phone by the people in them. Faces are read on the phone itself.

## Features
- Group your gallery by person, or find one person from a selfie or any photo
- Fast or Accurate face model
- Private groups: each member gets the photos they are in (photos are encrypted before upload)
- Download only chosen people from a shared Google Drive folder
- Search the words inside screenshots (Hindi and English)
- Best photos, blurry and similar clean-up

## Built with
Kotlin, Jetpack Compose, ONNX Runtime, ML Kit, CameraX

## Build
The face models are not in this repository. Download `buffalo_s.zip` from the [InsightFace releases](https://github.com/deepinsight/insightface/releases/tag/v0.7) and copy `det_500m.onnx` and `w600k_mbf.onnx` into `app/src/main/assets/`. InsightFace models are for **non-commercial use only**.

Needs the Android SDK and JDK 17 or newer (Android 10+ phone). Open the project in Android Studio, or see `build-release.ps1` for a signed release build (adjust the paths at the top).

This is a personal project.
