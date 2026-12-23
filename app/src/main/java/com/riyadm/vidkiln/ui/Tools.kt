package com.riyadm.vidkiln.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.vector.ImageVector
import com.riyadm.vidkiln.model.Edit
import com.riyadm.vidkiln.model.Item
import com.riyadm.vidkiln.model.Kind

/** One entry in the toolbar. [act] runs at once; otherwise the panel with the same id opens. */
class Tool(val id: String, val label: String, val icon: ImageVector, val group: String, val top: Boolean = false, val show: (Item, Boolean) -> Boolean = { _, _ -> true }, val act: ((EditorModel) -> Unit)? = null)

private val media = { i: Item, _: Boolean -> i.kind == Kind.VIDEO || i.kind == Kind.IMAGE }
private val video = { i: Item, _: Boolean -> i.kind == Kind.VIDEO }
private val visual = { i: Item, _: Boolean -> i.kind.visual }
private val seen = { i: Item, _: Boolean -> i.kind.visual || i.kind == Kind.EFFECT || i.kind == Kind.NULL }
private val sound = { i: Item, _: Boolean -> i.kind.timed && (i.src?.audio == true || i.group != null) }
private val timed = { i: Item, _: Boolean -> i.kind.timed }
private val gradable = { i: Item, _: Boolean -> i.kind.visual || i.kind == Kind.EFFECT }
private val layer = { i: Item, main: Boolean -> !main && i.kind != Kind.AUDIO }

val itemTools: List<Tool> = listOf(
    Tool("text", "Edit text", Icons.Rounded.Edit, "Text", true, { i, _ -> i.kind == Kind.TEXT }),
    Tool("textstyle", "Text style", Icons.Rounded.FormatPaint, "Text", true, { i, _ -> i.kind == Kind.TEXT }),
    Tool("draw", "Draw", Icons.Rounded.Draw, "Text", true, { i, _ -> i.kind == Kind.DRAW }),
    Tool("fill", "Background", Icons.Rounded.Gradient, "Look", true, { i, _ -> i.kind == Kind.COLOR }),
    Tool("group", "Open group", Icons.Rounded.FolderOpen, "Arrange", true, { i, _ -> i.kind == Kind.GROUP }) { m -> m.item?.let { m.openGroup(it.id) } },
    Tool("ungroup", "Ungroup", Icons.Rounded.FolderOff, "Arrange", true, { i, _ -> i.kind == Kind.GROUP }) { it.ungroup() },
    Tool("cut", "Split", Icons.Rounded.ContentCut, "Edit", true) { it.split() },
    Tool("trimleft", "Trim start", Icons.Rounded.FirstPage, "Edit", true) { it.trim(true) },
    Tool("trimright", "Trim end", Icons.AutoMirrored.Rounded.LastPage, "Edit", true) { it.trim(false) },
    Tool("split", "Split options", Icons.AutoMirrored.Rounded.CallSplit, "Edit"),
    Tool("speed", "Speed", Icons.Rounded.Speed, "Edit", true, { i, _ -> i.kind.timed && i.src?.animated != true }),
    Tool("volume", "Volume", Icons.AutoMirrored.Rounded.VolumeUp, "Sound", true, sound),
    Tool("anim", "Animate", Icons.Rounded.Animation, "Motion", true, { i, _ -> i.kind.visual || i.kind == Kind.NULL }),
    Tool("keys", "Keyframes", Icons.Rounded.Diamond, "Motion", true),
    Tool("fx", "Effects", Icons.Rounded.AutoAwesome, "Look", true, gradable),
    Tool("filter", "Filters", Icons.Rounded.FilterBAndW, "Look", true, gradable),
    Tool("adjust", "Adjust", Icons.Rounded.Tune, "Look", true, gradable),
    Tool("crop", "Crop & zoom", Icons.Rounded.Crop, "Frame", true, media),
    Tool("transform", "Transform", Icons.Rounded.OpenWith, "Frame", true, seen),
    Tool("rotate", "Rotate & flip", Icons.Rounded.Rotate90DegreesCw, "Frame", false, seen),
    Tool("fit", "Fit & backdrop", Icons.Rounded.FitScreen, "Frame", false, { i, main -> main || i.kind == Kind.VIDEO || i.kind == Kind.IMAGE }),
    Tool("graphic", "Titles & frames", Icons.Rounded.Title, "Look", true, { i, main -> main && i.kind.visual }),
    Tool("cutout", "Cutout", Icons.Rounded.PersonRemove, "Masking", true, media),
    Tool("mask", "Mask", Icons.Rounded.Interests, "Masking", true, gradable),
    Tool("chroma", "Chroma key", Icons.Rounded.Colorize, "Masking", false, media),
    Tool("blend", "Blend & opacity", Icons.Rounded.Layers, "Look", true, { i, _ -> i.kind != Kind.AUDIO && i.kind != Kind.NULL }),
    Tool("style", "Shadow & glow", Icons.Rounded.BlurOn, "Look", false, visual),
    Tool("tint", "Color", Icons.Rounded.Palette, "Look", true, { i, _ -> i.kind == Kind.STICKER && tintable(i.sticker) }),
    Tool("corner", "Corner pin", Icons.Rounded.CropFree, "Frame", false, visual),
    Tool("splitscreen", "Split screen", Icons.Rounded.VerticalSplit, "Frame", false, { i, main -> !main && (i.kind == Kind.VIDEO || i.kind == Kind.IMAGE || i.kind == Kind.COLOR) }),
    Tool("track", "Tracking", Icons.Rounded.GpsFixed, "Motion", false, layer),
    Tool("reframe", "Auto reframe", Icons.Rounded.CenterFocusStrong, "Motion", false, media) { it.reframe() },
    Tool("stabilize", "Stabilize", Icons.Rounded.VideoStable, "Motion", false, video),
    Tool("parent", "Parent", Icons.Rounded.AccountTree, "Motion", false, layer),
    Tool("audiofx", "Audio effects", Icons.Rounded.GraphicEq, "Sound", true, sound),
    Tool("captions", "Captions", Icons.Rounded.ClosedCaption, "Sound", true, sound),
    Tool("extract", "Extract audio", Icons.Rounded.MusicVideo, "Sound", false, { i, m -> i.kind != Kind.AUDIO && sound(i, m) }) { it.extractAudio() },
    Tool("vocals", "Vocal split", Icons.Rounded.RecordVoiceOver, "Sound", false, { i, _ -> i.src?.audio == true }) { it.splitVocals() },
    Tool("aivoice", "AI voice", Icons.Rounded.SettingsVoice, "Sound", false, { i, _ -> i.src?.audio == true }),
    Tool("silence", "Cut silence", Icons.Rounded.VoiceOverOff, "Sound", false, sound),
    Tool("beats", "Beats", Icons.Rounded.Sensors, "Sound", false, { i, _ -> i.src?.audio == true }),
    Tool("tts", "Speak text", Icons.Rounded.RecordVoiceOver, "Sound", false, { i, _ -> i.kind == Kind.TEXT }),
    Tool("reverse", "Reverse", Icons.Rounded.FastRewind, "Edit", false, video) { it.reverse() },
    Tool("freeze", "Freeze frame", Icons.Rounded.AcUnit, "Edit", false, { i, main -> main && i.kind == Kind.VIDEO }) { it.capture("freeze") },
    Tool("slip", "Slip", Icons.Rounded.SwapHoriz, "Edit", false, timed),
    Tool("duration", "Duration", Icons.Rounded.Timer, "Edit"),
    Tool("replace", "Replace", Icons.Rounded.Autorenew, "Edit", true, { i, _ -> i.kind == Kind.VIDEO || i.kind == Kind.IMAGE || i.kind == Kind.COLOR || i.kind == Kind.AUDIO || i.kind == Kind.STICKER || i.kind == Kind.EFFECT }),
    Tool("aistyle", "AI style", Icons.Rounded.Brush, "Look", false, media),
    Tool("upscale", "Upscale", Icons.Rounded.HighQuality, "Look", false, media),
    Tool("transparent", "Transparency", Icons.Rounded.Opacity, "Masking", false, video),
    Tool("transcode", "Convert", Icons.Rounded.VideoSettings, "Edit", false, video),
    Tool("dup", "Duplicate", Icons.Rounded.ContentCopy, "Arrange", true) { it.duplicate() },
    Tool("tolayer", "Move to layer", Icons.Rounded.LayersClear, "Arrange", false, { _, main -> main }) { m -> m.item?.let { i -> m.edit("Move to layer") { val (p, id) = Edit.toLayer(it, i.id, true); m.selection = setOf(id); p } } },
    Tool("duplayer", "Copy to layer", Icons.Rounded.AddToPhotos, "Arrange", false, { _, main -> main }) { m -> m.item?.let { i -> m.edit("Copy to layer") { val (p, id) = Edit.toLayer(it, i.id, false); m.selection = setOf(id); p } } },
    Tool("tomain", "To main track", Icons.Rounded.VerticalAlignTop, "Arrange", false, { i, main -> !main && i.kind.visual && i.kind != Kind.TEXT && i.kind != Kind.STICKER && i.kind != Kind.DRAW }) { m -> m.item?.let { i -> m.edit("Move to main track") { Edit.toMain(it, i.id) } } },
    Tool("order", "Order", Icons.Rounded.FlipToFront, "Arrange", false, layer),
    Tool("pin", "Pin in time", Icons.Rounded.PushPin, "Arrange", false, { _, main -> !main }) { m -> m.update("Pin") { it.copy(pinned = !it.pinned) } },
    Tool("lock", "Lock", Icons.Rounded.Lock, "Arrange") { m -> val ids = m.selection; m.edit("Lock") { p -> p.update(ids) { it.copy(locked = !it.locked) } } },
    Tool("hide", "Show / hide", Icons.Rounded.VisibilityOff, "Arrange", false, { i, _ -> i.kind != Kind.AUDIO }) { m -> m.update("Show or hide") { it.copy(hidden = !it.hidden) } },
    Tool("copystyle", "Copy style", Icons.Rounded.FormatPaint, "Arrange", false, { i, _ -> i.kind != Kind.AUDIO }) { it.copyStyle() },
    Tool("pastestyle", "Paste style", Icons.Rounded.ContentPaste, "Arrange", false, { i, _ -> i.kind != Kind.AUDIO }) { it.pasteStyle() },
    Tool("rename", "Rename", Icons.Rounded.DriveFileRenameOutline, "Arrange"),
    Tool("info", "Info", Icons.Rounded.Info, "Arrange"),
    Tool("saveclip", "Save clip", Icons.Rounded.SaveAlt, "Arrange", false, { i, _ -> i.kind != Kind.EFFECT && i.kind != Kind.NULL }),
)

/** Bottom bar when nothing is selected. */
val addTools: List<Tool> = listOf(
    Tool("media", "Media", Icons.Rounded.AddPhotoAlternate, "Add", true), Tool("audio", "Audio", Icons.Rounded.MusicNote, "Add", true), Tool("addtext", "Text", Icons.Rounded.TextFields, "Add", true) { it.addText() }, Tool("overlay", "Overlay", Icons.Rounded.PictureInPicture, "Add", true), Tool("stickers", "Stickers", Icons.Rounded.EmojiEmotions, "Add", true), Tool("effects", "Effects", Icons.Rounded.AutoAwesome, "Add", true),
    Tool("adjustlayer", "Adjustment", Icons.Rounded.Tune, "Add", true) { m -> m.addLayer(Item(kind = Kind.EFFECT, name = "Adjustment", dur = 0), "Add adjustment layer"); m.tool = "adjust" },
    Tool("captionsall", "Captions", Icons.Rounded.ClosedCaption, "Add", true), Tool("transcript", "Transcript", Icons.Rounded.Subtitles, "Add", true), Tool("adddraw", "Draw", Icons.Rounded.Draw, "Add", true), Tool("record", "Record", Icons.Rounded.Mic, "Add", true), Tool("ttsnew", "Voice", Icons.Rounded.RecordVoiceOver, "Add", true), Tool("canvas", "Canvas", Icons.Rounded.AspectRatio, "Project", true), Tool("markers", "Markers", Icons.Rounded.Bookmark, "Project", true),
    Tool("null", "Null object", Icons.Rounded.ControlCamera, "Add", true) { m -> m.addLayer(Item(kind = Kind.NULL, name = "Null object", dur = 0), "Add null object") }, Tool("history", "History", Icons.Rounded.History, "Project", true), Tool("capture", "Capture", Icons.Rounded.PhotoCamera, "Project", true),
)
