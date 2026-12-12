# Emotion Scanner

An Android app that points the camera at a person and shows, live and in percentages:

- **Face:** Happy, Sad, Angry, Surprised, Afraid, Disgusted, Neutral
- **Body language:** Relaxed, Confident, Excited, Thoughtful, Nervous, Defensive, Sad / low

Everything runs on the phone. No internet is needed and no images leave the device.

## Install

1. On your Android phone, open this repository's **Releases** page (or
   `https://github.com/kinnuxp-lang/emotion-lens/releases/latest`).
2. Tap **EmotionScanner.apk** to download it.
3. Open the downloaded file. If Android asks, allow installing apps from this source
   (your browser or Files app), then tap **Install**.
4. Open **Emotion Scanner** and allow camera access.

Every time code is pushed to `main`, GitHub builds a new APK automatically
(see the **Actions** tab) and publishes it as a new release.

Every build is signed with the same key (`app/debug.keystore`), so a new version installs
straight over the previous one.

## Using it

- Point the back camera at someone, or tap **Flip** for the selfie camera.
- For face reading, stay within about 2 m in good light, facing the camera.
- For body language, step back so the shoulders and arms are in the frame.
- Tap **Set neutral face** while the person keeps a relaxed face for 2 seconds.
  This tunes the face reading to them. Some people's resting face naturally looks a
  little stern or sad.

## How it works

| Step | What does it |
|---|---|
| Camera | Android CameraX |
| Face points + 52 expression scores (smile, brow raise, nose wrinkle…) | Google MediaPipe Face Landmarker |
| 33 body points (head, shoulders, arms, hands, hips, legs) | Google MediaPipe Pose Landmarker |
| Expression scores → emotion % | `FaceEmotionEstimator.kt`, based on the Facial Action Coding System (FACS) |
| Body points + movement → body-language % | `BodyLanguageEstimator.kt` (crossed arms, hands on hips, raised arms, hand on face, head down, raised shoulders, restlessness) |

The MediaPipe models are downloaded automatically during the build.

## Limits

The percentages describe what the face and body are *showing*, not what the person
truly feels. A polite smile reads as "happy", and crossed arms may just mean
someone is cold. Lighting, camera angle, glasses, beards and head coverings
affect results. Use it for learning, fun and demos, not for judging people.

## Build it yourself (optional)

Open the folder in Android Studio and press **Run**, or run `gradle :app:assembleDebug`.
