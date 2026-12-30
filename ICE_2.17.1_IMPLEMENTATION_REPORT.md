# ICE 2.17.1 — Video and For You discovery patch

## Implemented in source

- Version metadata advanced to 2.17.1 / versionCode 24 so Android treats the build as newer than the earlier 2.17.0 build.
- The active provider set remains YouTube/yt-dlp, SoundCloud/yt-dlp and Audius. Jamendo, Internet Archive and ccMixter are not active discovery providers.
- Discover now opens on a For You feed. It reads recent ICE Wrapped listening events, derives up to three frequently listened-to artists, searches those artists, and combines those results with a worldwide `global trending music` discovery query. If the user has no listening history, the feed falls back to worldwide results.
- Video playback keeps the existing Media3 ExoPlayer and MediaStore library. It adds a full-screen player surface, double-tap ±10-second seeking, horizontal seeking, left-side brightness and right-side volume gestures, Fit/Fill, speed selection, audio/subtitle track-selection dialogs, external SRT/VTT subtitle import, Picture-in-Picture entry, a sequential playback queue, next-video control, recent-video history, and saved resume positions.
- No Room database schema changes were made. Existing music database tables, downloads, artwork, lyrics, playlists and preferences are not intentionally reset or migrated by these changes.

## Important limitations

- The For You feed is a hybrid local-history + worldwide search feed, not a proprietary real-time global-trending ranking service. Provider search results depend on provider availability and yt-dlp/Audius behavior.
- The video library remains based on local MediaStore videos. External network URL playback, subtitle styling/delay, audio delay, background video audio service, and a dedicated video playback service are not included in this patch.
- Gesture and PiP behavior must be checked on the target Android device. PiP depends on Android version and device support.
- This environment does not have the Android SDK or Gradle executable, so an Android build and unit-test run could not be performed here. Run the GitHub Actions build before installing.

## Upgrade and data safety

- Application ID remains `com.pro.ice`; Room schema and version are unchanged.
- Install as an update only if the APK is signed with the same signing key as the installed ICE app. Do not uninstall the existing app to work around a signature mismatch; that can remove app-private data.
- Keep the repository backup branch until the new APK has been installed and checked.
