package com.riyadm.vidkiln.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.vidkiln.App
import com.riyadm.vidkiln.BuildConfig
import com.riyadm.vidkiln.R
import com.riyadm.vidkiln.export.Exports
import com.riyadm.vidkiln.update.Release
import com.riyadm.vidkiln.update.UpdateState
import com.riyadm.vidkiln.update.release

const val REPO = "https://github.com/riyadmondol2006/VidKiln"
private fun visit(c: Context, url: String) { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { android.widget.Toast.makeText(c, "No app on this phone can open $url", android.widget.Toast.LENGTH_LONG).show() } }

/** On the home screen, only while there is something to install. */
@Composable fun UpdateCard(app: App, r: Release) { val s by app.updater.state.collectAsStateWithLifecycle(); var sheet by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(pal.surface).clickable { sheet = true }.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val d = s as? UpdateState.Downloading; if (d != null) CircularProgressIndicator({ d.progress }, Modifier.size(24.dp), strokeWidth = 3.dp, trackColor = pal.line) else Icon(Icons.Rounded.SystemUpdate, null, tint = pal.accent)
        Column(Modifier.weight(1f)) { Text("VidKiln ${r.name} is here", style = MaterialTheme.typography.titleMedium, color = pal.text); Text(when (s) { is UpdateState.Downloading -> "Downloading"; is UpdateState.Ready -> "Ready to install"; is UpdateState.Failed -> "The update did not finish"; else -> "You have ${BuildConfig.VERSION_NAME}. The update is ${bytes(r.size)}." }, style = MaterialTheme.typography.bodySmall, color = pal.muted) }
        TextButton({ sheet = true }) { Text(if (s is UpdateState.Ready) "Install" else "Update") } }
    if (sheet) UpdateSheet(app, r) { sheet = false } }

@Composable fun UpdateSheet(app: App, r: Release, onDismiss: () -> Unit) { val u = app.updater; val ctx = LocalContext.current; val s by u.state.collectAsStateWithLifecycle(); val jobs by Exports.jobs.collectAsStateWithLifecycle(); val busy = jobs.any { it.active }; var asked by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { u.resumed(); onPauseOrDispose { } }
    LaunchedEffect(s, busy) { if (asked && !busy && s is UpdateState.Ready) { asked = false; u.install() } }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(true), containerColor = pal.surface) { Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        Text("VidKiln ${r.name}", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.headlineMedium, color = pal.text); Note("You have ${BuildConfig.VERSION_NAME}. Your projects and settings stay as they are.")
        if (r.notes.isNotEmpty()) { Head("What's new"); r.notes.lines().forEach { l -> Row(Modifier.padding(horizontal = 16.dp, vertical = 3.dp)) { Text("•", Modifier.width(16.dp), style = MaterialTheme.typography.bodyMedium, color = pal.muted); Text(l, style = MaterialTheme.typography.bodyMedium, color = pal.text) } } }; Spacer(Modifier.height(10.dp))
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { when (val n = s) {
            is UpdateState.Downloading -> { LinearProgressIndicator({ n.progress }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), trackColor = pal.line); Note("${bytes((r.size * n.progress).toLong())} of ${bytes(r.size)}"); Second("Cancel") { u.cancel() } }
            is UpdateState.Ready -> { if (busy) Note("An export is running. Installing closes VidKiln, so the update waits until it is finished."); Primary("Install", !busy) { u.install() } }
            is UpdateState.Installing -> { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), trackColor = pal.line); Note("Android asks you to confirm. VidKiln closes while it is replaced; open it again afterwards.") }
            is UpdateState.NeedsPermission -> { Note("Android needs your permission once: turn on \"Allow from this source\" for VidKiln, then come back here."); Primary("Open Android's settings") { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))) }.onFailure { visit(ctx, "$REPO/releases/latest") } } }
            is UpdateState.Failed -> { Text(n.message, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = pal.danger); Primary("Try again") { asked = true; u.download() }; Second("Download from GitHub") { visit(ctx, "$REPO/releases/latest") } }
            else -> { Primary("Download and install, ${bytes(r.size)}", n is UpdateState.Available) { asked = true; u.download() }; Second("Later") { u.later(); onDismiss() } }
        } } } } }

@Composable fun AboutScreen(app: App, onBack: () -> Unit, onTexts: () -> Unit) { val ctx = LocalContext.current; val u = app.updater; val s by u.state.collectAsStateWithLifecycle(); var auto by remember { mutableStateOf(app.prefs.updates) }; var sheet by rememberSaveable { mutableStateOf(false) }
    Screen("About VidKiln", onBack) {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) { Image(painterResource(R.drawable.ic_mark), null, Modifier.size(76.dp)); Text("VidKiln", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.headlineLarge, color = pal.text); Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = pal.muted); Text("A full video editor that works on your phone. No account, no ads, no watermark.", Modifier.padding(top = 8.dp).widthIn(max = 380.dp), style = MaterialTheme.typography.bodyLarge, color = pal.text, textAlign = TextAlign.Center) }
        Head("Updates"); val r = s.release
        Text(when { r != null -> "VidKiln ${r.name} is ready for you."; s is UpdateState.Checking -> "Looking for a newer version"; s is UpdateState.Current -> "You have the newest version."; s is UpdateState.Failed -> (s as UpdateState.Failed).message; else -> "New versions come from GitHub and install over this one." }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = if (s is UpdateState.Failed && r == null) pal.danger else pal.muted)
        if (r != null) Primary("Update to ${r.name}") { sheet = true } else Second("Check for updates", s !is UpdateState.Checking) { u.check() }
        Toggle("Check automatically", auto, "Once a day, when you open VidKiln") { auto = it; app.prefs.updates = it }
        Head("Privacy"); Note("Your videos, sounds and projects stay on this phone. VidKiln goes online for one thing only: to ask GitHub for a newer version, and to download it when you say so. It has no account, ads or tracking.")
        Head("Project"); Line(Icons.Rounded.Code, "VidKiln on GitHub") { visit(ctx, REPO) }; Line(Icons.Rounded.NewReleases, "What's new in each version") { visit(ctx, "$REPO/releases") }; Line(Icons.Rounded.BugReport, "Report a problem or ask for a feature") { visit(ctx, "$REPO/issues") }; Note("Made by riyadmondol2006.")
        Head("Built with"); licenses.forEach { (n, l) -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { Text(n, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = pal.text); Text(l, style = MaterialTheme.typography.bodySmall, color = pal.muted) } }; Line(Icons.Rounded.Description, "Full license texts", onTexts)
        Head("Bundled sounds, stickers, filters and templates"); Note("Made for VidKiln. You may use them in anything you publish, commercial work included.")
        Note("KineMaster is a trademark of its owner. VidKiln is a separate app and has no connection to it."); Spacer(Modifier.height(20.dp)) }
    if (sheet && s.release != null) UpdateSheet(app, s.release!!) { sheet = false } }
private val licenses = listOf("Jetpack Compose, AndroidX" to "Apache 2.0", "Kotlin, coroutines, serialization" to "Apache 2.0", "LiteRT" to "Apache 2.0", "MediaPipe segmentation models" to "Apache 2.0", "Magenta style transfer models" to "Apache 2.0", "whisper.cpp and Whisper models" to "MIT", "Spleeter vocal split model" to "MIT", "Beatrice AI voice models" to "MIT", "RNNoise" to "BSD 3-Clause", "Signalsmith Stretch and Linear" to "MIT", "Material icons" to "Apache 2.0", "Bundled fonts" to "SIL OFL 1.1, Apache 2.0")
