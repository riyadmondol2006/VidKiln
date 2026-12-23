# Features: VidKiln against KineMaster

Checked against the source code on 2026-12-23. The comparison is with KineMaster 8 for Android. KineMaster is a trademark of its owner, and VidKiln has no connection to it.

**Yes** = built. **Different** = same need, met another way or with other limits. **No** = not built.

## What is bundled

| | Count | | Count |
|---|---|---|---|
| Effects | 102 | Fonts | 38 |
| Transitions | 90 | Text presets | 20, plus 9 for captions |
| Color looks | 114 | Music tracks | 16 |
| Animated backgrounds | 18 | Sound effects | 47 |
| Gradients | 13 | Voice effects | 40 |
| Stickers | 74 (63 animated), plus 184 emoji | EQ presets | 13 |
| Titles and frames | 35 | Reverbs | 12 |
| Animations | 47 in, 37 out, 25 overall | AI styles | 12 |
| Mask shapes | 28, plus freehand | Templates | 14 |
| Blend modes | 29, plus Normal | Caption languages | 99 |
| Easing curves | 21, plus your own | Drawing tools | 14, plus eraser |

## Project and media

| KineMaster | VidKiln | Notes |
|---|---|---|
| Create, name, aspect ratios 16:9, 9:16, 1:1, 4:5, 4:3, 3:4, 2.35:1 | Yes | Adds 21:9 and custom size. The ratio can be changed later |
| Project list, sort by date edited, created, name | Yes | Adds search once there are more than six projects |
| Rename, duplicate (also into another ratio), delete, cover image | Yes | |
| Merge projects | Yes | Generated files are copied in, so the other project can be deleted |
| Import project file (.kine) | Yes | Clips, timing, speed curves, transitions, pan and zoom, layers, keyframes, crops, masks, blending, text, captions, drawings and sound come across. Store effects, stickers and fonts are swapped for similar ones or left out, and a list says which |
| Export project file | Different | Own `.kiln` file with media and fonts inside. VidKiln does not write `.kine` |
| Templates | Different | 14 offline templates. Pick all your clips at once and they fill the slots in order. Auto edit goes further: pick clips and a pace, and it cuts them to the beat of a bundled track |
| Must-replace media | Yes | Slots carry a badge on the timeline, and Export warns while any still show placeholder art |
| Photo and layer length, transition length, photo mode (fit, fill, random zoom, zoom to faces) | Yes | |
| Video and sound fade at project start and end, automatic and manual master volume | Yes | |
| Portrait and landscape editor | Yes | Turn the phone at any time, or use the rotate button, which also works while auto-rotate is off. On its side, an upright video gets the full height of the screen and a wide one a timeline as wide as the screen. An open panel takes the room of the timeline, which stays as a narrow strip. The open panel, the playhead and what you type stay as they are. Tablets can keep the side-by-side layout |
| Large-screen layouts with drag handles | Yes | Drag the panel edge, the playback row or the bar above the timeline to change sizes. They are remembered, separately for each way of holding the phone |
| Snap on the timeline, snap in the picture, auto-pin | Yes | Each can be turned off. In the picture, items snap to the edges, center and thirds, to other layers, to equal gaps and to 45° turns |
| Media browser, albums, filters | Yes | Asks for access to photos, videos or music only when it is opened. Android's own pickers work without any permission |
| Camera photo and video | Different | Opens the phone's camera app |
| Solid colors, backgrounds | Yes | |
| GIF, PNG with alpha, WebP, HEVC, AV1 input | Yes | HEVC and AV1 depend on the phone. Animated WebP plays |
| Video with alpha | Yes | WebM and MKV with VP8 or VP9 alpha, HEVC with alpha, and clips with a matte beside or below the picture. Android has no ProRes 4444 decoder, and the app says so |
| HDR video and Ultra HDR photos | Yes | HLG, HDR10 and the base layer of Dolby Vision. Shown in HDR on HDR screens from Android 14 on, converted to standard color elsewhere. Android tells HDR video apart from version 10 on |
| 240 fps import | Yes | |
| Transcode on import and per clip | Yes | Also makes light preview copies of large files in the background |
| Use originals or copy media | Yes | Lost files can be relinked |
| Tutorials | Different | Seven lessons you do instead of watch: a practice project opens and each step ticks itself off. Plus a how-to page and notes in the panels |

## Timeline

| KineMaster | VidKiln | Notes |
|---|---|---|
| Main track, layers, audio, pinch zoom, bigger timeline | Yes | |
| Trim by handle, trim left or right of playhead, split | Yes | Both edges trim, on every item |
| Split and freeze | Yes | Text, stickers and effects stay live on top of the frozen frame |
| Slip, nudge, exact length, reorder, duplicate, copy to layer | Yes | |
| Pin, lock, hide, rename, info | Yes | |
| Multi-select, select same type, move to playhead | Yes | Move, size and turn together, delete, duplicate, pin, lock, hide, split, paste style |
| Group | Yes | Groups open as their own timeline. Ungroup keeps position, size, turn, opacity, trim and speed; effects on the group itself are dropped, and the app says so |
| Bookmarks, next and previous, remove all | Yes | Named markers |
| Jump to start, end, cuts | Yes | Tap the time to type an exact position or step by frame |
| Undo, redo | Yes | 400 steps and a history list. The last 30 steps are kept after closing |
| Capture frame: save, before, after, layer, cover | Yes | |
| Keyboard shortcuts | Yes | Listed in Settings. Only in the editor |

## Clip, layer and color tools

| KineMaster | VidKiln | Notes |
|---|---|---|
| Speed to 16x, keep pitch, speed curve | Yes | From 0.0625x. Adds frame blending and optical flow |
| Reverse | Yes | Up to 1080p and 60 fps |
| Pan and zoom, crop | Yes | On the picture with handles and pinch, or with sliders. Both can be keyframed |
| Mask with shape and feather | Yes | Adds invert, freehand, keyframes |
| Rotate, mirror, transform | Yes | Adds tilt, depth, pivot, align buttons |
| Split screen | Yes | 13 presets. Drag the shared edge between two layers, drag or pinch inside a cell |
| Corner pin | Yes | |
| In, overall and out animations | Yes | All named ones plus more |
| Keyframes, easing graphs, saved curves | Yes | Most sliders, on main clips and layers alike. Drag a diamond to move it in time. Also on text size, colors and spacing, auto volume, sound repair and ducking amount. Fades can be turned into volume points |
| Blending, 24 modes | Yes | |
| Opacity, order, shadow, glow, outline | Yes | |
| Chroma key with thresholds, detail curve, mask view, eyedropper | Yes | Works on main clips, can be keyframed, adds spill, choke and luma key |
| Layer mask: masked by, contributes to mask | Yes | By shape or brightness |
| Transitions | Yes | Includes five with a title |
| Clip graphics, titles, themes | Yes | For the whole clip or any part of it, with your own color where the design allows it |
| Replace media, sticker or effect | Yes | Timing, position, keyframes and animation stay |
| Effect layers, clip effects, blur and mosaic families | Yes | Sliders and keyframes, and several effects on one item |
| Filters | Yes | Adds .cube and .3dl import |
| Adjustment: 11 sliders | Yes | 20 sliders, eight color bands, curves, color balance |
| Vignette, blurred or colored clip background | Yes | |
| Video stabilization | Yes | Strength stays adjustable |
| Super resolution | Yes | AI upscale doubles the size of clips up to 1080p and pictures up to 2048 pixels with a neural network. It takes minutes for a clip. Quick sharpen works in real time |

## Text, stickers, drawing

| KineMaster | VidKiln | Notes |
|---|---|---|
| Type on the picture | Yes | Double tap a text. Cursor and selection follow turned and curved text. The box in the panel is still there |
| Fonts, import .ttf and .otf, favorites | Different | Bundled fonts, five system styles and your own files. No download store |
| Color, alpha, alignment, spacing, underline, outline, shadow, glow, background, full-width background | Yes | Adds gradient, color per word, curve, vertical text, widths |
| Text presets, apply to all | Yes | Your own styles can be saved |
| Letter animations, word swap | Yes | |
| Stickers, animated stickers | Different | Drawn for VidKiln, plus emoji and your own images. Stickers with one color can be recolored |
| Drawing tools, eraser, draw by stroke | Yes | Adds marker, neon, dashed |

## Sound

| KineMaster | VidKiln | Notes |
|---|---|---|
| Volume 0 to 200%, left and right, pitch, mute | Yes | |
| Volume envelope | Yes | A line on the waveform with points to drag. Double tap adds one |
| Auto volume, ducking | Yes | Ducking has amount, attack and release |
| EQ, reverb, voice changer | Yes | Plus a ten-band EQ and amount sliders |
| Sound repair: noise, hum 50/60 Hz, de-esser | Yes | |
| Loop, loop to end, extract audio, fades | Yes | |
| 3D sound | Yes | Manual, passes, orbit, occlusion, spread, room. Drag the sound around you on a plan seen from above |
| Vocal separator | Yes | A neural network (Spleeter), on mono and stereo. Phones that cannot run it get the older center-channel method |
| Noise remover | Yes | RNNoise |
| Voice recording with level meter, record again | Yes | |
| Music and sound library | Different | Inside the app, sorted by mood and kind. No online store |

## AI tools, all on the phone

| KineMaster | VidKiln | Notes |
|---|---|---|
| Auto captions, SRT import | Yes | whisper.cpp with its smallest model, so expect mistakes outside the major languages. A larger model can be added in Settings. Adds word highlighting, SRT and VTT export |
| Edit all captions at once | Yes | Style, animation, position and size. Find and replace, split, join, shift all, and a list with editable text and times |
| Text to speech, match length | Different | Uses the voices installed on the phone |
| Magic remover | Yes | Finds people only |
| Magic mask with brushes and tracking | Yes | Tracks forward from the playhead. Pinch to zoom in while painting |
| Tracking | Yes | Position, size and rotation, forward only |
| AI style | Different | 12 styles or any picture. Video up to 1080p and 30 fps |
| Music match | Different | Sorts the bundled tracks by cutting speed, color and brightness |
| Silence remover | Yes | Works by loudness |
| AI voice | Yes | Speaks a recording again in one of eight voices with the same words, timing and melody. Made and measured with English speech. The voices are blends and belong to no real person. There is no cloning |

## Export

| KineMaster | VidKiln | Notes |
|---|---|---|
| 360p to 4K, bitrate, size estimate | Yes | The phone's encoder sets the top size |
| Frame rate | Yes | Video 15 to 60, GIF 6 to 30, WebP and PNG 6 to 60 |
| H.264, H.265, GIF | Yes | Adds AV1 where the phone has an encoder, M4A, WAV |
| Transparent export | Different | WebM video with alpha and sound, animated WebP, PNG frames, GIF. Android offers no encoder for HEVC with alpha |
| HDR export | Added | HLG or HDR10, in 10 bits with BT.2020 color and measured light levels, on phones with a 10-bit encoder. Off by default, because many apps show HDR badly |
| Save or share one clip or layer | Yes | |
| List of saved files | Yes | Watch, share, delete |
| Save folder | Yes | The gallery, or any folder you pick |
| Watermark | None | |
| Runs in the background | Yes | Queue, notification, falls back to safer settings. If Android closes the app mid-export, it says so on the next visit |

## Left out because they need servers

Asset store, template feed, comments, likes, follows, accounts, cloud backup, stock search, push notifications, ads and subscriptions.

## Added because people asked

Full tools on the main track, adjustment layers, beat detection and fitting clips to beats, instant export without re-encoding, smooth slow motion, curves and HSL, LUT import, null objects and parenting, motion blur, auto reframe (follows people), history that survives closing, relinking, project files, hide layer, preview quality setting, per-clip fades, custom canvas size, safe-area guides.

Also: export of a part of the timeline, search in effects, transitions, filters and stickers, saved text styles and effect sets, cutting by transcript with filler-word and pause search, color scopes, loudness matching to -14 LUFS, earlier versions of a project.

## Not built

- Writing `.kine` files.
- HEVC with alpha as an export format, and opening ProRes 4444. Android has neither the encoder nor the decoder.
- HDR10+ and Dolby Vision metadata when re-encoding. Instant copy keeps them.
- An online store for effects, fonts, music and templates. VidKiln goes online only to update itself.
