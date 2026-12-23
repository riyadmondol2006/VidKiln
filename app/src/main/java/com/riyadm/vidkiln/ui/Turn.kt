package com.riyadm.vidkiln.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import android.view.OrientationEventListener
import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/** How the rotate button holds the screen. FREE leaves it to Android. */
enum class Turn { FREE, WIDE, TALL }

/** A window as low as a phone lying on its side. The height comes from the whole window, so the keyboard does not change it. */
val lowWindow: Boolean @Composable get() = LocalConfiguration.current.let { it.screenHeightDp < 500 && it.screenWidthDp > it.screenHeightDp }

/**
 * Keeps the screen the way the button asked for, also while the phone's own rotation is switched off.
 * If it is switched on, the hold ends once the phone itself has been turned, and from then on the screen follows the phone again.
 */
@Composable fun HoldTurn(m: EditorModel, on: Boolean) { val act = LocalActivity.current ?: return; val turn = if (on) m.turn else Turn.FREE
    LaunchedEffect(turn) { act.requestedOrientation = when (turn) { Turn.FREE -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED; Turn.WIDE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE; Turn.TALL -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT } }
    LifecycleResumeEffect(turn) {
        val l = if (turn == Turn.FREE) null else object : OrientationEventListener(act) { private var from = -1
            /** Only the change since the button counts. Which way is up on this device, or how the screen stands in the middle of a turn, does not matter then. */
            override fun onOrientationChanged(deg: Int) { if (deg < 0 || Settings.System.getInt(act.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 1) return; if (from < 0) from = deg; if (quarter(from, deg)) m.turn = Turn.FREE }
        }.also { if (it.canDetectOrientation()) it.enable() }
        onPauseOrDispose { l?.disable() } } }
/** Whether two directions in degrees are about a quarter turn apart, either way. */
internal fun quarter(a: Int, b: Int) = kotlin.math.abs(a - b).let { d -> minOf(d, 360 - d) } in 60..120

/** Turns the editor. Not shown where Android ignores such requests: beside another app, and on large screens from Android 16 on. */
@Composable fun TurnButton(m: EditorModel, modifier: Modifier = Modifier, tint: Color? = null) { val act = LocalActivity.current ?: return; val c = LocalConfiguration.current; if (act.isInMultiWindowMode || Build.VERSION.SDK_INT >= 36 && c.smallestScreenWidthDp >= 600) return
    val wide = c.orientation == Configuration.ORIENTATION_LANDSCAPE; IconBtn(Icons.Rounded.ScreenRotation, if (wide) "Turn to portrait" else "Turn to landscape", modifier, tint = tint) { m.turn = if (wide) Turn.TALL else Turn.WIDE } }

/** Gives the space of the status bar to the picture. A swipe from the edge shows it for a moment. The navigation bar stays: without it Android puts a notice over the video. */
@Composable fun HideStatusBar(on: Boolean, keyboard: Boolean) { val w = LocalActivity.current?.window ?: return
    LaunchedEffect(on, keyboard) { if (on && !keyboard) WindowCompat.getInsetsController(w, w.decorView).hide(WindowInsetsCompat.Type.statusBars()) }  // on old Android versions the keyboard brings it back
    DisposableEffect(on) { val c = WindowCompat.getInsetsController(w, w.decorView); if (on) { c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; c.hide(WindowInsetsCompat.Type.statusBars()) }; onDispose { c.show(WindowInsetsCompat.Type.statusBars()) } } }
