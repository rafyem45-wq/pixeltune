# PixelTunes — Android music player

## Goal
Native Android music player (Spotify alternative). Plays local files, fetches metadata
from multiple providers and merges them, pixel-art UI, minimal data usage.

## Stack (do not change without asking)
Kotlin 2.0, Jetpack Compose + Material3 (heavily customised), Media3 (ExoPlayer + MediaSession),
Room (KSP), OkHttp, kotlinx.serialization, Coil 2. No Hilt, no Retrofit, no WebViews, no Rust. minSdk 26.

## Layout
- di/AppContainer.kt      manual DI (OkHttp client with cache + Wi-Fi guard, Room, repos)
- data/provider/          MetadataProvider interface, Deezer/iTunes/MusicBrainz, ProviderRegistry (merge+dedupe)
- data/db/                Room entity + DAO
- data/repo/              MediaStore scan, LRCLIB lyrics
- player/                 PlaybackService (Media3, cached http data source) + PlayerController
- ui/                     screens; ui/components/Pixel.kt = pixel-art widgets; ui/theme = 16-color palette

## NETWORK & BUILD RULES (IMPORTANT)
- The user has VERY limited internet. NEVER download anything.
- Do NOT run gradle, ./gradlew, sdkmanager, curl, wget, pip, npm or any install command.
- Do NOT build locally. Builds run on GitHub Actions only (.github/workflows/build.yml).
- Only read/write source files and use git. Reason carefully about code instead of compiling.
- Never add a dependency or change a version in gradle/libs.versions.toml without asking.
- When a build fails the user will paste the "Show errors only" output: fix exactly those errors,
  smallest possible change, touch nothing else.

## UI rules (pixel + glass hybrid)
- Pixel style: PixelShape (stepped corners), monospace font, covers decoded tiny and drawn with FilterQuality.None,
  blocky cava bars and segmented progress bar, square-cap icons.
- Glass style: translucent gradient surfaces with light edge (Modifier.glass), aurora gradient background (AppRoot),
  blurred cover backdrop in the player.
- Colors only from Pal (ui/theme/Theme.kt). Icons drawn in ui/components/Icons.kt (no icon library).

## Data-saving rules
- Metadata goes through the shared OkHttp client (50MB cache, 24h forced max-age).
- Covers: smallest size only. Search debounced 400ms. Respect "Wi-Fi only" setting via NetworkGuard.
