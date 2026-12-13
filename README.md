# PixelTunes

Pixel-art Android music player. Local files play through Media3/ExoPlayer, and
remote tracks are resolved to full-length audio streams through Piped-compatible
instances (YouTube Music / Piped) with Spotify metadata enrichment.

Builds run on GitHub Actions (no local SDK needed), but any machine with the
Android SDK and Gradle 8.10.x can assemble locally.

## Playback model

- Local songs (`content://` from MediaStore) are untouched and keep working offline.
- Search results are normalized to one `RemoteTrack` model (title, artists, album,
  duration, artwork, provider, resolver id, ISRC/year).
- Tapping a remote track:
  1. optionally enriches metadata via the Spotify Web API,
  2. asks the resolver pipeline for full audio streams,
  3. falls back across Piped instances and then across sources,
  4. plays through the existing `MediaSessionService` (background playback,
     notification controls, seeking, buffering state).
- The old Deezer/iTunes 30-second preview URLs are now only a last-resort
  fallback. The UI marks such playback as `PREVIEW`; normal playback uses the
  full stream.
- If a stream URL expires or errors, `PlaybackService` re-resolves the current
  track, skips already-tried URLs, restores the last position and resumes.

## Configuration

Defaults are compiled in, but can be overridden without code changes.

Environment variables / Gradle properties (read at build time, see `.env.example`):

| Environment | Gradle property | Purpose |
|---|---|---|
| `SPOTIFY_CLIENT_ID` | `pixeltunes.spotifyClientId` | Spotify app client id |
| `SPOTIFY_CLIENT_SECRET` | `pixeltunes.spotifyClientSecret` | Spotify app client secret |
| `PIPED_INSTANCES` | `pixeltunes.pipedInstances` | Comma-separated Piped API base URLs |

Runtime overrides live in **Settings** (stored in SharedPreferences):

- Spotify client id / secret (leave blank to disable enrichment).
- Piped base URLs (tried in order with per-request timeout + failover).
- Additional custom resolver endpoints (Piped-compatible API).
- Visualizer on/off, bar count (16-64) and intensity (0.6-2.0).

Spotify is optional. Missing credentials, HTTP 429 rate limits and network errors
are swallowed by the enrichment step so playback never stops. For personal builds
only: a client secret embedded in an APK is not secret, so do not publish a build
that contains real Spotify credentials.

## Visualizer

`ui/components/Visualizer.kt` implements a `cava`-style bar visualizer:

- Real FFT via `android.media.audiofx.Visualizer` attached to the active
  ExoPlayer audio session when `RECORD_AUDIO` is granted.
- Smooth synthetic analyzer fallback when the session/AudioEffect is unavailable
  or permission is denied.
- Attack/decay smoothing, configurable bar count and intensity, PICO-8 palette
  color bands (no gradients, per project rules).

Grant microphone permission when enabling the visualizer to get real FFT data.

## Module map

- `data/provider/Resolvers.kt` – unified `StreamSource`, `AudioResolver`, Piped
  client with instance failover, `YouTubeMusicResolver`, `PipedResolver`,
  `ResolverRegistry`.
- `data/provider/Spotify.kt` – client-credentials token cache, search, enrichment.
- `data/provider/Catalog.kt` – merged search across metadata providers, resolvers
  and Spotify.
- `data/repo/MediaPreparer.kt` – enrich + resolve + persist stream metadata.
- `player/PlaybackService.kt` – background service, error-driven source fallback,
  audio session id for the visualizer.
- `ui/components/Visualizer.kt` – FFT/synthetic spectrum analyzer + Compose bars.

Adding another resolver: implement `AudioResolver`, then add it to the list in
`di/AppContainer.kt` (`ResolverRegistry`). No other code changes are required.

## Build & test

GitHub Actions (primary path):

```
git init -b main
git add -A
git commit -m "pixeltunes"
git remote add origin https://github.com/<you>/PixelTunes.git
git push -u origin main
```

Then open the repo -> Actions -> "Build APK". On success download the
`PixelTunes-v0.2.*` release / `app-debug` artifact. On failure open the run; the
"Show errors only" step prints the errors.

Local assembly (requires Android SDK, Gradle 8.10.x; there is no Gradle wrapper):

```
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.pixeltunes/.MainActivity
```

Manual checks:

1. Device tab -> allow audio permission -> SCAN -> play a local song.
2. FIND -> search -> tap a YouTube Music/Piped result; confirm duration matches
   the full track, progress moves past 0:30 and seeking works.
3. Lock the screen; confirm notification controls and background playback.
4. Settings -> enable visualizer -> tap VIZ (grant mic) on Now Playing; bars
   animate while audio plays.
5. Disable the active Piped instance / turn on airplane mode mid-track to verify
   the error fallback path (or the preview fallback when offline).

No new dependencies were added; all HTTP work uses the existing OkHttp +
kotlinx.serialization + Media3 stack.

## Not done yet

- Bundled pixel font (using Monospace), 8-bit click sounds, shuffle/queue screen,
  proper app name/icon polish.
