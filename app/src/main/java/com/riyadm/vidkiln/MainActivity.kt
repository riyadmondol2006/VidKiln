package com.riyadm.vidkiln

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.riyadm.vidkiln.data.Templates
import com.riyadm.vidkiln.engine.media.Probe
import com.riyadm.vidkiln.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val m: EditorModel by viewModels(); private var incoming by mutableStateOf<Intent?>(null)

    override fun onCreate(b: Bundle?) {
        installSplashScreen(); super.onCreate(b); val app = application as App; if (b == null) incoming = intent
        setContent {
            var theme by remember { mutableStateOf(app.prefs.theme) }; var screen by rememberSaveable { mutableStateOf("home") }; var project by rememberSaveable { mutableStateOf<String?>(null) }; var version by remember { mutableIntStateOf(0) }
            VidKilnTheme(theme) {
                val dark = pal.dark || screen == "none"
                LaunchedEffect(dark) { val c = android.graphics.Color.TRANSPARENT; enableEdgeToEdge(if (dark) SystemBarStyle.dark(c) else SystemBarStyle.light(c, c), if (dark) SystemBarStyle.dark(c) else SystemBarStyle.light(c, c)) }
                /** Without the check a project that could not be written, because the phone is full, would show an empty screen or the last project, which is closed and saves nothing. */
                fun open(id: String): Boolean {
                    val there = app.store.has(id) || app.store.load(id) != null; if (there) m.open(id); if (there && m.ready && m.rootId == id) { project = id; screen = "edit"; return true }
                    android.widget.Toast.makeText(this@MainActivity, "That project could not be opened. Check free storage.", android.widget.Toast.LENGTH_LONG).show(); return false
                }
                fun learn(l: Lesson) { val p = Lessons.prepare(app, l); if (open(p.id)) m.lesson = LessonRun(l, m.project) }
                LaunchedEffect(Unit) { if (screen in setOf("edit", "export") && !m.ready) { project?.let { m.open(it) }; if (!m.ready) screen = "home" } }
                LaunchedEffect(incoming) { val i = incoming ?: return@LaunchedEffect
                    // Cleared at the end, not first: clearing it starts this effect anew, which would cancel an import that is still reading.
                    try { when { i.getBooleanExtra("exports", false) -> screen = "jobs"
                        i.getStringExtra("open") != null && BuildConfig.DEBUG -> open(i.getStringExtra("open")!!)
                        i.action == Intent.ACTION_VIEW && i.data != null -> { val p = withContext(Dispatchers.IO) { runCatching { app.store.import(contentResolver.openInputStream(i.data!!)!!) } }; p.onSuccess { q -> open(q.id) }.onFailure { android.widget.Toast.makeText(this@MainActivity, (it as? IllegalStateException)?.message ?: "That file could not be opened.", android.widget.Toast.LENGTH_LONG).show() } }
                        i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE -> { val u: List<Uri> = if (i.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)) else IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty(); if (u.isNotEmpty()) { val s = withContext(Dispatchers.IO) { Probe.src(app, u[0].toString()) }; val (w, h) = if (s != null && s.w > 0) (if (s.dw > s.dh * 1.1f) 1920 to 1080 else if (s.dh > s.dw * 1.1f) 1080 to 1920 else 1080 to 1080) else 1080 to 1920; val p = newProject(app, "Shared clip", w, h); if (open(p.id)) m.addMedia(u, false) } } } } finally { if (incoming === i) incoming = null } }
                HoldTurn(m, screen == "edit" || screen == "export" || screen == "jobs" && project != null)
                Crossfade(screen, label = "screen") { s -> when (s) {
                    "edit" -> if (m.ready) EditorScreen(m, { version++; project = null /* it is closed now, so the exports page must not lead back into it */; screen = "home" }, ::learn) { m.player.pause(); m.flush(); screen = "export" }
                    "export" -> if (m.ready) ExportScreen(app, m.project, { screen = "edit" }) { screen = "jobs" }
                    "jobs" -> ExportsScreen(app, { version++; screen = if (m.ready && project != null && m.rootId == project /* also inside a group */) "edit" else "home" }) { id -> if (app.store.has(id)) open(id) else android.widget.Toast.makeText(this@MainActivity, "That project was deleted.", android.widget.Toast.LENGTH_LONG).show() }
                    "settings" -> SettingsScreen(app, { theme = it }, ::learn) { screen = "home" }
                    else -> HomeScreen(app, version, { open(it) }, ::learn, { screen = "settings" }, { project = null; screen = "jobs" }) { val t = Templates.all.first { it.id == "cinema" }; val now = System.currentTimeMillis(); val p = t.build(t).copy(name = "Sample project", created = now, modified = now); app.store.save(p); open(p.id) } } }
            }
        }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); incoming = i }
    override fun onStop() { super.onStop(); if (m.ready) { m.player.pause(); lifecycleScope.launch(Dispatchers.IO) { m.flush() } } }
}
