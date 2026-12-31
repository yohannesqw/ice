# ICE 2.16.0 — Implementation and validation report

## Included in this source update

- Version metadata advanced to 2.16.0 / versionCode 22.
- Added a Video destination to ICE navigation.
- Added a MediaStore-backed local video library with video permission handling.
- Added local video thumbnails, filename/folder search, Media3 ExoPlayer playback,
  playback controls, and periodic playback-position persistence/resume.
- Reused the existing Media3 dependency and existing yt-dlp/FFmpeg integration.
- Replaced active Internet Archive and ccMixter providers with:
  - YouTube via yt-dlp
  - SoundCloud via yt-dlp's `scsearch` extractor
  - Audius via its public API
  - Jamendo via its public API
- Added a Jamendo client ID build setting. Configure `JAMENDO_CLIENT_ID` as a
  GitHub Actions repository secret to enable Jamendo search. Without it, other
  providers still run and Jamendo reports a provider-specific configuration error.
- Added a root-level GitHub Actions workflow for the nested `icecheck/` project.
- Added/updated unit tests for active-provider selection and generic yt-dlp result parsing.
- No Room schema or existing music metadata tables were changed.

## Important implementation boundaries

This is a source-code upgrade, not a tested APK. The project has not been compiled
in this environment because a Gradle installation/wrapper distribution and
dependency network access are unavailable. The GitHub Actions workflow must be
run before treating this as a working release.

The video implementation currently provides local discovery, thumbnails, search,
Media3 playback and saved resume positions. It does not yet implement every
advanced item from the full specification (for example full-screen/orientation
management, swipe gesture controls, external subtitle picker, PiP, video
playlists/favorites, and background video downloads).

SoundCloud results are searchable source links, not automatically downloadable
tracks. Audius/Jamendo download availability is gated by provider flags/licensing.
YouTube/yt-dlp extraction must be used only where the user is authorized to
access/download the media and in accordance with provider terms.

## Build

The root `.github/workflows/android-build.yml` workflow:
1. Uses JDK 17 and Gradle 8.7.
2. Builds `icecheck/` with `assembleDebug`.
3. Runs `testDebugUnitTest`.
4. Uploads `app-debug.apk` as `ICE-2.16.0-debug-APK`.

Optional GitHub repository secrets:
- `JAMENDO_CLIENT_ID`: registered Jamendo API client ID.
- `ICE_KEYSTORE_B64`: base64-encoded persistent debug keystore. Use the same
  signing key as the installed app if you want Android to accept this as an
  in-place update. Do not publish the keystore or passwords.

If the current installed ICE APK was signed with a different temporary debug
key, Android will reject an update signed with a new key. Back up the app's
downloaded media and metadata before uninstalling anything.
