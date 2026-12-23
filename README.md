<p align="center">
  <img src="docs/assets/logo.svg" width="128" height="128" alt="VidKiln app icon: a kiln arch with a play button as its fire">
</p>

<h1 align="center">VidKiln</h1>

<p align="center">
  <b>Free offline video editor for Android with a multi-track timeline, HDR export and on-device AI tools.</b><br>
  No watermark. No ads. No account. Opens KineMaster projects.
</p>

<p align="center">
  <a href="https://github.com/riyadmondol2006/VidKiln/releases/latest"><img src="https://img.shields.io/github/v/release/riyadmondol2006/VidKiln?label=download&amp;color=CF3C12" alt="Download the latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-4E8F6A" alt="Android 8.0 or newer">
  <a href="https://github.com/riyadmondol2006/VidKiln/actions/workflows/release.yml"><img src="https://github.com/riyadmondol2006/VidKiln/actions/workflows/release.yml/badge.svg" alt="Build status"></a>
  <img src="https://img.shields.io/github/downloads/riyadmondol2006/VidKiln/total?color=946410" alt="Number of downloads">
</p>

VidKiln is a full video editor for Android phones and tablets. Cut clips, stack video layers, animate text, mix sound, remove backgrounds and export up to 4K. Everything runs on your phone, so your videos never leave it.

## Screenshots

| Home and templates | Multi-track timeline | 102 video effects |
|:---:|:---:|:---:|
| <img src="docs/screenshots/01-home.jpg" width="250" alt="VidKiln home screen with new project, auto edit, video templates and recent projects"> | <img src="docs/screenshots/02-timeline.jpg" width="250" alt="Multi-track video timeline with clips, transitions, text, effect and music tracks"> | <img src="docs/screenshots/03-effects.jpg" width="250" alt="Video effects panel with live previews of blur and mosaic effects"> |

| Text and titles | Color filters | Export |
|:---:|:---:|:---:|
| <img src="docs/screenshots/04-text.jpg" width="250" alt="Animated text editor with fonts and text styles"> | <img src="docs/screenshots/05-filters.jpg" width="250" alt="Color filters and LUT looks for video"> | <img src="docs/screenshots/06-export.jpg" width="250" alt="Video export settings with resolution, frame rate, quality and codec"> |

### In landscape

The editor adapts to your video. An upright video gets the full height of the screen, a wide one gets a timeline as wide as the screen.

<p align="center">
  <img src="docs/screenshots/08-landscape-upright.jpg" width="780" alt="VidKiln in landscape with an upright video: full-height preview on the left, editing tools and multi-track timeline on the right"><br><br>
  <img src="docs/screenshots/07-landscape.jpg" width="780" alt="VidKiln in landscape with a wide video: preview and editing tools on top, full-width multi-track timeline below">
</p>

## Download

1. Open the [latest release](https://github.com/riyadmondol2006/VidKiln/releases/latest) on your phone.
2. Download the file that ends in `arm64-v8a.apk`. It fits almost every phone since 2017. If it does not install, take the `universal` one.
3. Open the file. Android asks once for permission to install apps from your browser.

After that, VidKiln updates itself: it looks for a new version once a day, and downloads and installs it when you tap **Update**. You can turn this off under Settings > About and updates.

Needs Android 8.0 (API 26) or newer. VidKiln is not on Google Play.

### Check the download

Every release lists the SHA-256 of each APK in `SHA256SUMS.txt`. All releases are signed with the same certificate:

```
e443c869aacc205d6c41c917f94a6a83be4c0053c24b0d246cc774ff75135197
```

```sh
sha256sum -c SHA256SUMS.txt --ignore-missing
apksigner verify --print-certs VidKiln-*.apk
```

## What it does

**Editing**
- Multi-track timeline with no fixed limit on layers: video, photos, text, stickers, drawings, effects and sound
- Trim, split, reverse, freeze, speed from 0.0625x to 16x with speed curves and smooth slow motion
- Keyframes with easing curves on most sliders, masks, 29 blend modes, split screen, tracking
- Portrait and landscape: turn the phone at any time, or tap the rotate button in the editor
- Auto edit: pick clips and get a cut on the beat of the music. 14 templates for reels, travel videos and product clips

**Look**
- 102 effects, 90 transitions, 114 color looks, `.cube` LUT import
- Curves, HSL, color balance, vignette, scopes, chroma key (green screen)
- 38 fonts plus your own, animated titles, 74 stickers

**Sound**
- Ten-band EQ, reverb, voice effects, noise removal, ducking, 3D sound, beat detection
- 16 music tracks and 47 sound effects that you may use in anything you publish

**AI tools that run on the phone**
- Background remover, magic mask, automatic captions in 99 languages, silence remover
- Vocal remover, AI voice changer, AI upscaler, AI art styles, automatic reframing

**Export**
- 360p to 4K, 15 to 60 fps, H.264, H.265 and AV1
- HDR10 and HLG in 10 bits, transparent video, GIF, WebP, PNG frames, M4A and WAV
- Instant export without re-encoding when you only cut and joined clips

What each tool can and cannot do, compared with KineMaster, is in the [feature list](docs/FEATURES.md).

## Questions

**Does VidKiln add a watermark?** No. There is no watermark, no ad and no locked feature.

**Does it work without internet?** Yes. Editing, AI tools and export all work offline. VidKiln goes online for one thing only: to ask GitHub for a newer version, and to download it when you say so.

**Can it open KineMaster projects?** Yes, choose **Open file** and pick a `.kine` file. Clips, layers, keyframes, text, transitions and sound come across. Things from KineMaster's store are swapped for similar ones or left out, and a list tells you which. The import was built and tested with project files made for testing, so please [report](https://github.com/riyadmondol2006/VidKiln/issues) a project that does not open well.

**Which phones does it need?** Android 8.0 or newer with OpenGL ES 3. AI upscaling and style transfer are slow on older phones. HDR export needs a phone with a 10-bit encoder.

**Is there a version for iPhone or PC?** No, only Android and Chromebooks.

## Build it yourself

You need JDK 21, the Android SDK with platform 37.2 and CMake 3.22.1, and NDK 28.2.13676358. Point the build at the SDK with `ANDROID_HOME`, or with `sdk.dir=/path/to/sdk` in `local.properties`. Then:

```sh
./gradlew :app:assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. The first build is slow because it compiles the speech library, twice for arm64.

| Option | Effect |
|---|---|
| `-Pabis=arm64-v8a` | Builds only the listed ABIs, separated by commas. The default is `arm64-v8a,armeabi-v7a,x86_64` |
| `-PsplitApks=true` | Makes one APK per ABI plus a universal one |
| `-PpatchVersion=7` | Sets the last number of the version |

Signing, version numbers and automatic releases are described in [docs/RELEASING.md](docs/RELEASING.md).

### Tests

| What | Command |
|---|---|
| Editing model, formats, look tables | `./gradlew :app:testDebugUnitTest` |
| Every shader compiles | Run the unit tests first, they write the shaders to `app/build/shaders`. Then `tools/check_shaders.sh` (Linux x86_64) |
| Sound, motion, beat and GIF code | `tools/native_test.sh` (needs gcc and g++, writes to `build/host/`) |
| Rendering, export, models, screens | `./gradlew :app:connectedDebugAndroidTest` with a phone or emulator connected |

### Source map

Kotlin and Jetpack Compose for the app, OpenGL ES 3 for the picture, MediaCodec for video, C++ for sound and speech. The preview and the export use the same renderer, so what you see is what you get.

```
app/src/main/java/com/riyadm/vidkiln/
  model/       Project data, edit operations, history, easing, subtitles, LUT files
  engine/      Preview player, geometry, text, stickers, titles, animations
    gl/        Renderer, shaders, effects, transitions, looks, mask shapes
    audio/     Decoder, mixer, sound effect settings
    media/     Video decoding, images, file details
    ai/        Segmentation, style, speech, vocal, voice and upscaling models
  export/      Encoder, export service, jobs that create new files (reverse, tracking, masks)
  data/        Project storage, KineMaster import, templates, thumbnails and waveforms
  update/      The updater, the only code that goes online
  ui/          Screens, tool panels, timeline, preview gestures
app/src/main/cpp/      Sound effects, motion, beats, GIF writer, bindings, third-party code
app/src/main/assets/   Fonts, models, music, sounds, style pictures, template covers
tools/                 Asset generator, native tests, shader check
```

### Where the assets come from

- **Music, sound effects, style pictures:** made by `tools/assets.cpp` from oscillators, noise and math. There are no samples in them.
- **Stickers, titles, backgrounds, effects, transitions, looks:** drawn or computed in code while the app runs.
- **Photos in the screenshots:** CC0 pictures from Wikimedia Commons.
- **Fonts:** open fonts, listed with their licenses in [licenses.txt](app/src/main/assets/licenses.txt).
- **Models:** published models for person cutout, object selection, style transfer, speech, vocal split and AI voice. The upscaling models were trained for VidKiln on public-domain and CC0 pictures, see [docs/upscale-training.md](docs/upscale-training.md).

## Licenses

Notices for the fonts, libraries and models are in [licenses.txt](app/src/main/assets/licenses.txt). No license has been chosen for VidKiln's own code yet, so all rights to it are reserved.

KineMaster is a trademark of its owner. VidKiln is a separate project and has no connection to it.
