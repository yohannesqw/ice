# ICE

Version 2.15.0 adds YouTube to Discover search through yt-dlp
(youtubedl-android 0.18.1, GPL-3.0): search, audio preview and .m4a download
into the library. yt-dlp updates itself at most daily. To build the APK on
GitHub, push this folder to a repository and run Actions -> Build APK.
This supersedes the older note below that YouTube downloading is disabled.

A premium offline-first Android music player. Version 2.14.1 fixes
gallery leakage: downloaded artwork and artist photos no longer appear
in the phone Gallery. All permanent images moved from
Pictures/ICE/Metadata (MediaStore.Images) to Download/ICE/Metadata
(MediaStore.Downloads, with .nomedia markers); existing ICE images are
copied, verified, and the gallery copies deleted on first launch (user
photos are never touched; Wrapped cards you explicitly save still go to
Pictures). It also adds bulk lyrics: Settings -> Lyrics can download
missing lyrics for the whole library at once (automatic by default,
background WorkManager job with progress notification, pause/cancel/
resume, duplicate sharing, 30-day not-found cooldown, ambiguous matches
queued for review, synced preferred, saved permanently per track).
Version 2.14.0 adds ICE
Artist Intelligence, an offline artist encyclopedia: a permanent profile
for every artist in the library (portrait and gallery photos, biography,
origin and facts, genres, discography matched against local albums,
related artists, sources with attribution), downloaded from MusicBrainz,
Wikidata and Wikipedia where available and stored in the shared-storage
preservation system so profiles survive uninstall/reinstall. Uncertain
matches wait in a review queue instead of being applied silently, manual
edits (including a chosen photo) are never overwritten by refreshes, and
profiles can be merged, split, exported and imported. Artist pages open
from Search, Home, Library → Artists, the artist group page, song menus
and Now Playing; settings live in Settings → Artist Intelligence
(auto-download, photos/biography/discography toggles, Wi-Fi only, photo
quality, update mode, storage, review queue). External discography is
information only — ICE never downloads or plays music you do not have.
Version 2.13.0 adds:
permanent favorites/playlists/Wrapped history in the shared-storage
preservation system (survives uninstall/reinstall like artwork/lyrics),
M3U/M3U8/PLS playlist import/export plus full backup export/import,
library filters (folder include/exclude, duration, format and more),
duplicate-track finding with safe review, gapless playback with
loudness normalization (ReplayGain tags + measured loudness), smart
playlists, library-health checks, offline Amharic/Ethiopic lyrics
transliteration with optional translation, and a built-in tag editor
(MP3 ID3v2.3/2.4 and FLAC Vorbis comments written by ICE's own
writers, preserving unknown frames/blocks and audio bytes exactly).
It also targets API 36 (Android 16; edge-to-edge and predictive back
were already handled, dataSync download service now stops cleanly on
the Android 15+ foreground-service timeout, native libraries are
16 KB page aligned) and adds release signing: a release APK/AAB signed
with a dedicated release key kept outside this repo (minify remains
off, untested). Limits: the debug-signed APK upgrades in place from
2.12.0; switching to the release-signed build requires one uninstall
(export a backup first, reinstall, restore). No device test of the
API 36 target or release build has been done yet. Version 2.12.0 adds the
Permanent Artwork, Lyrics & Metadata Preservation System: artwork and
lyrics live in shared storage (Pictures/ICE/Metadata/artwork and
Download/ICE/Metadata with a versioned manifest.json, or a user-chosen
SAF folder such as Music/ICE) so they survive updates, uninstall/
reinstall, cache clearing and database recreation. Existing private
artwork/lyrics are migrated on first run; recovery rematches by
MediaStore id, stable metadata key, then fuzzy title/artist/duration.
Artwork Intelligence fills missing covers and upgrades verified
low-quality covers via iTunes, Deezer and MusicBrainz/Cover Art Archive
with confidence gating and a review queue; manual artwork and
user-edited lyrics are never overwritten. Backup export/import,
integrity verification and WorkManager background scans are in
Settings -> Artwork & Lyrics Preservation. Version 2.11.0 adds ICE
Sound Search: identify nearby music or hum/sing/whistle a melody via the
real ACRCloud Identification API (separate Ambient and Query-by-Humming
projects; credentials entered in-app, stored Keystore-encrypted, never
hardcoded) or a user-configured backend proxy. Without credentials the
feature honestly reports configuration required and never fabricates
results. ShazamKit is interface-only: its Android AAR is Apple-download-
only and license-restricted, and it needs an Apple Developer Program
media identifier plus a .p8-signed developer token, so it cannot be
bundled here. Microphone audio is captured only after explicit start,
sent over HTTPS to the configured provider, and never saved. Version
2.10.0 is a focused
quality update: Cinematic/Immersive Now Playing fit the screen without
scrolling (adaptive artwork/spacing, landscape two-column), a rebuilt
artwork image pipeline (single-read, content-sniffed, ImageDecoder +
BitmapFactory, own SVG-subset rasterizer and baseline TIFF decoder,
specific errors, Browse Files SAF path) for global + per-song artwork,
ICE Wrapped cards that fit complete and export by rendering the same
card composable offscreen at 1080x1350, dynamic gradient playlist
headers, a single compact library sort selector, a new Lyrics Only
widget (lyrics lines only, fully customizable) plus widget update
dedupe/stale-state/artwork-cache optimizations, and the supplied black
tile icon (center logo extracted unedited). Version 2.9.0 adds the
visual identity / color system update: Spotify-green synchronized lyric
highlighting (customizable colors, intensity, weight, transition speed,
karaoke word highlighting for enhanced-LRC word timestamps), persisted
Solid/Gradient color modes for ordinary controls, 11 new themes (Spotify,
Midnight Blue, Emerald, Violet, Amber, Crimson, Rose, Ocean, Monochrome,
Pure Black, plus the existing Pure White) on centralized tokens, an
Appearance -> Color Studio with circular hue wheel, saturation/brightness,
HEX/RGB input, live preview with Apply/Cancel, recent/saved colors and
named custom themes, a Spotify-inspired theme + widget preset, and ICE
Wrapped: real on-device listening-event recording (Room v3 migration,
30s-or-half-track meaningful-play rule, 30-minute session rule, no
double-counting across pause/resume), annual/monthly/quarterly/custom/
all-time story recaps with honest earliest-history handling, shareable/
savable recap cards, and local-only privacy controls (analytics toggle,
exclude songs, export JSON/CSV, delete statistics). No listening history
is uploaded or invented. Version 2.8.3 removes all
drop shadows behind glass surfaces app-wide and fixes the global artwork
chooser rejecting valid images (HEIC/HEIF camera photos, GIF, BMP, AVIF):
acceptance is now decode-based instead of a JPEG/PNG/WebP whitelist.
Version 2.8.2 is a visual cleanup: removes the shadow disc showing
through translucent round glass buttons and the faint decorative circles
on the main and Now Playing backgrounds. Version 2.8.1 fixes artwork
not showing (a nested matchParentSize layout collapse in the artwork
composable) and makes the last-resort fallback empty transparent artwork
instead of a generated cover. Version 2.8 adds Global
Custom Default Artwork (Settings → Personalization — Artwork): one
user-selected image, copied into app storage, shown only where a song or
album has no artwork of its own — manual and embedded/retrieved covers
always win — across library, Now Playing, mini-player, queue, history,
notifications/lock screen, widgets and Android Auto, with Fill/Fit/Center
Crop display modes, corner-radius control, preview-before-apply, and
dynamic album colors keyed separately for the global image. Version 2.7 adds the
Slider Studio: six genuinely interactive track geometries (straight,
arc, circular, spiral, wave, vertical) × six appearance presets,
per-scope (playback/equalizer/general) persisted configuration, and
dynamic album colors extracted off-thread with per-album caching.
Version 2.6 redesigns the
lyrics widget as Deep Blue Liquid Crystal: a procedural sapphire optical
glass material (layered translucent body, refraction bands, iridescent
reflective rim, liquid wave reflections) rendered into cached bitmaps for
RemoteViews, with Blue Crystal / Artwork Ambient / Dark Crystal / Clear
Crystal presets, a rainbow hue-wheel tint, highlight/reflection/edge-glow
controls, saved presets, size-adaptive compact/medium/large layouts and
real synced lyrics. Version 2.5 added a complete
home-screen widget system: Compact, Player (the original widget, upgraded),
Large, Crystal Lyrics (real cached synced lyrics), Album Artwork, Playlist
(pin a playlist or Favorites, with cover collage), Minimal and Progress
Waveform widgets — all resizable, customizable per widget (background,
transparency, corners, text size, artwork/controls, lyrics options, accent),
theme-aware including strictly grayscale BLACK & WHITE, and updated
efficiently by the playback service. Version 2.4 adds a YouTube link integration and universal media importer:
paste or share YouTube links (watch, youtu.be, Shorts, Live, Music, playlists)
for official oEmbed metadata (optional user YouTube Data API key adds duration
and playlist items) and official playback; Audio (MP3) / Video (MP4) download
from YouTube itself is disabled by design. Authorized direct media URLs,
public Google Drive / Dropbox files (with a rights attestation) and local
audio/video files import through the existing download manager; audio joins
the library, video goes to Movies/ICE in a separate Video downloads section.
Version 2.3 restores the
original (pre-2.2) ICE glass material exactly, and adds: a Discover section
for searching and downloading explicitly licensed music (Creative Commons /
music discovery through YouTube/yt-dlp, SoundCloud and Audius
per track, previews, and a foreground download manager with pause/resume,
queue, Wi-Fi-only and library integration); a strictly monochromatic
BLACK & WHITE theme (Pure Black, White and Balanced variations; artwork
keeps its colors); and the official ICE identity (glossy silver beamed note
on deep black) across launcher, splash, notifications, widget and About.
Version 2.2 added automatic album artwork discovery (embedded/local art
first, then the iTunes Search API and MusicBrainz + Cover Art Archive with
confidence-gated matching, per-album disk caching, manual cover selection
and generated fallbacks) and a dynamic Now Playing experience with
artwork-driven backgrounds and four layouts. Version 2.1 added automated
lyrics discovery via the LRCLIB API. Version 2.0 brought the theme engine,
Manrope typography, custom vector icons and floating glass navigation.

Built with Kotlin, Jetpack Compose, Material 3, Android Media3
(ExoPlayer + MediaLibrarySession), and Room.

## Features

- Automatic MediaStore scan of all local music
- Browse by songs, albums, artists, folders, and genres, with search and sorting
- Favorites and playlists (create, add, remove, delete), stored in Room
- Customizable playback queue: play next, add to queue, reorder, remove, clear upcoming
- Background playback with media notification and lock-screen controls
- Shuffle, repeat (off / all / one), seek, next, previous
- Lyrics: automatic discovery on playback via LRCLIB (exact match, then
  scored search with candidate picker), synced highlighting with per-song
  offset, Room caching for offline use, `.lrc` sidecars, manual editing,
  optional notification lyrics and a user-granted overlay
- Equalizer with device presets, per-band sliders, bass boost and virtualizer
- Sleep timer (presets, custom, end-of-track), crossfade (0–12 s), playback speed
- Album artwork everywhere, with automatic online discovery and caching
  for missing covers; editable title/artist/album metadata
  (saved in ICE and written back to MediaStore where Android allows)
- Bluetooth / media-button controls via the media session
- Home-screen widget with play/pause, next, previous, and queue restore
- Android Auto browsing (songs, albums, artists, favorites) and voice search
- Discover: search licensed music by title/artist/album/genre, preview,
- Download manager: background downloads with progress, speed, pause/resume,
  cancel, retry, queue limits, Wi-Fi-only and storage info

## Build

Requirements: JDK 17, Android SDK platform 34 + build-tools 34, Gradle 8.7.

```sh
gradle assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

In the Muse sandbox, Java processes cannot use the network or loopback TCP,
so dependencies are mirrored into `../local-maven` first and Gradle runs
in-process and offline:

```sh
python3 fetch-dependencies.py   # populate ../local-maven
./build-apk.sh assembleDebug
```

The debug APK is signed with the standard Android debug key and can be
sideloaded. For a Play Store release, add a release signing config and run
`assembleRelease` / `bundleRelease`.

## Permissions

- `READ_MEDIA_AUDIO` (or `READ_EXTERNAL_STORAGE` on Android 12 and below) —
  scan the local library
- `POST_NOTIFICATIONS` — media playback notification
- Foreground service (media playback) — background playback

No network permission is requested; ICE is fully offline.


## ICE Sound Search setup (v2.11)

1. Create an ACRCloud account at https://www.acrcloud.com/ and open the
   console. For nearby music create an "Audio & Video Recognition"
   project and attach the ACRCloud Music bucket. For humming create a
   separate "Query by Humming" project — the two modes use different
   projects and must not share credentials.
2. In ICE: Sound Search -> settings. Enter each project's host
   (e.g. identify-eu-west-1.acrcloud.com), access key and access secret.
   They are stored encrypted with an Android Keystore AES-GCM key, shown
   masked, and never logged. Use "Test connection" to verify (it sends
   one signed 1-second silent sample and consumes one ACRCloud request).
3. Backend proxy alternative: enable proxy mode and enter your proxy
   base URL + bearer token. ICE POSTs multipart form data with `sample`
   (WAV file) and `mode` (`nearby` or `hum`) and an
   `Authorization: Bearer <token>` header. The proxy must return JSON:
   `{"candidates":[{"title","artist","album","releaseDate","artworkUrl",
   "confidence","provider","externalIds":{},"links":{},"durationMs"}]}`
   or `{"error":{"kind":"auth|quota|rate_limit|invalid_audio|
   provider_down|no_match","message":"..."}}`. Keep ACRCloud secrets in
   server environment variables, validate requests, and rate-limit.
4. ShazamKit: not bundled. It requires downloading Apple's Android AAR
   under Apple's license, an Apple Developer Program membership, a
   ShazamKit media identifier, and a developer token signed with a .p8
   key (valid at most 180 days). ACRCloud is the working provider.


## ICE 2.16.0 upgrade notes

- Added a local video library screen backed by MediaStore and Media3 ExoPlayer.
- Added saved playback-position resume for local videos.
- Replaced active Internet Archive and ccMixter discovery with YouTube/yt-dlp,
  SoundCloud/yt-dlp and Audius API.
- SoundCloud search results are source links and are not automatically treated
  as downloadable. Audius downloads are exposed only when the API marks a
  license and API permission.
- This source package is an implementation update, not a verified release APK.
  Build and test it with the supplied GitHub Actions workflow before installing.

## ICE 2.17.0 source update

The 2.17.1 patch builds on the 2.17.0 source. Active discovery sources are YouTube/yt-dlp, SoundCloud/yt-dlp and Audius. The For You landing feed combines worldwide discovery searches with artist preferences inferred from the local ICE Wrapped listening-event history; when no listening history exists, it falls back to worldwide discovery. The local video player now includes a full-screen playback surface, double-tap and swipe gestures, speed and aspect-ratio controls, audio/subtitle track selection, external SRT/VTT import, Picture-in-Picture entry, resume positions, a playback queue and recent-video history. These additions are source-level changes and still require a successful Android build and on-device verification. See `ICE_2.17.1_IMPLEMENTATION_REPORT.md` for exact validation boundaries.
