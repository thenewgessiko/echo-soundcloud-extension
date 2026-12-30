# Echo SoundCloud Extension

SoundCloud provider for Echo, maintained by [TheNewGessiko](https://github.com/thenewgessiko).
The provider ID and original playback and metadata behavior are preserved.

## Stable — v1.0.1

- Fixed a crash (NullPointerException) when SoundCloud resolves an HLS-only track.
- HLS stream selection prefers progressive audio, then MP4 HLS, then any HLS stream.
- Stream sources show a readable name (SoundCloud) instead of a generic label.
- Opt-in **Developer → Diagnostic Mode (DEV)**, disabled by default.
- Tracks HTTP calls, status codes, latency (including response consumption), actual HTTP exchanges, additional exchanges (retries/redirects), network errors and cancellations.
- Reports metadata parsing and stream-resolution observations with bounded recent events.
- Copy a fresh report or export a TXT in `Downloads/SoundCloud-Diagnostics` (Android 10+).
- Reset diagnostics or disable the switch to start a new session. The report stores no URL, query, token, cookie, user ID, raw response or raw exception message.
- The player and existing requests retain their original behavior. No automatic retries or extra API requests are added.

## Build and release

- `dev`: test preview builds, downloadable EAPK artifacts in Actions.
- `main`: stable EAPK artifacts are built on push or manual workflow dispatch; releases are published manually.
- No workflow creates or deletes GitHub releases.

Requires JDK 21 and Android SDK 36. Run `./gradlew :ext:test :app:assembleDebug` to test and build locally.

## Credits

Original extension by [R3xz](https://github.com/rexontop). Echo by [brahmkshatriya](https://github.com/brahmkshatriya/echo).
