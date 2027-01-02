/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.crdroid.themestore.clock

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.SurfaceControlViewHost.SurfacePackage
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

private const val TAG = "ClockPreview"

/**
 * The real lock screen, drawn by SystemUI with the given clock over the user's wallpaper.
 * Style packs can be dragged, [onMoved] gets the axes with their new position.
 */
@Composable
internal fun ClockPreview(
    settings: ClockSettings?,
    large: Boolean,
    onMoved: (Map<String, Float>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val radius = with(LocalDensity.current) { 24.dp.toPx() }
    // Phones use their lock screen in portrait, whichever way this page is turned.
    val portrait = isPhone()
    val aspect = remember(context, portrait) {
        val bounds = context.screenBounds()
        val ratio = bounds.width() / bounds.height().toFloat()
        if (portrait && ratio > 1f) 1f / ratio else ratio
    }
    val view = remember(context) { PreviewSurface(context).apply { setCornerRadius(radius) } }
    val session = remember(context) { PreviewSession(context.applicationContext) }
    // The clock size doesn't need a new preview.
    val request by rememberUpdatedState(settings?.copy(dynamicSize = true))
    val showLarge by rememberUpdatedState(large)

    val size = view.surfaceSize
    LaunchedEffect(view, size) {
        if (size == null) return@LaunchedEffect
        val token = view.hostToken ?: return@LaunchedEffect
        val displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY
        try {
            val wallpaper = withContext(Dispatchers.IO) { loadWallpaper(context) }
            view.drawBackground(wallpaper.bitmap)
            snapshotFlow { request }.filterNotNull().distinctUntilChanged().collect { clock ->
                // It was dragged there
                if (clock == session.shown) return@collect
                withContext(Dispatchers.IO) {
                    session.open(token, displayId, size, portrait, clock, wallpaper.colors)
                }?.let {
                    view.setChildSurfacePackage(it)
                    session.showClock(showLarge)
                    session.watchClock()
                }
            }
        } finally {
            session.close()
        }
    }
    LaunchedEffect(session, large) { session.showClock(large) }

    val moved by rememberUpdatedState(onMoved)
    val movable = settings?.version != null
    val haptic = LocalHapticFeedback.current
    var stops by remember(large) { mutableStateOf<ClockStops?>(null) }
    var showHint by remember(context) { mutableStateOf(!wasDragged(context)) }
    val drag = if (!movable) Modifier else Modifier.pointerInput(session, large) {
        var current: ClockDrag? = null
        fun end() {
            current?.end()
            current = null
            stops = null
        }
        detectDragGestures(
            onDragStart = {
                if (showHint) {
                    showHint = false
                    setDragged(context)
                }
                current = request?.let { clock ->
                    ClockDrag(session, clock, large, onStops = {
                        val old = stops
                        stops = it
                        if (old != null &&
                            (it.x != null && it.x != old.x || it.y != null && it.y != old.y)) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    }) { moved(it) }
                }
            },
            onDragEnd = { end() },
            onDragCancel = { end() },
        ) { change, amount ->
            change.consume()
            val bounds = this@pointerInput.size
            current?.move(Offset(amount.x / bounds.width, amount.y / bounds.height))
        }
    }

    Box(modifier.aspectRatio(aspect, matchHeightConstraintsFirst = true).then(drag)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        if (movable) {
            ClockDragOverlay(session.bounds?.takeIf { it.large == large }, stops, showHint)
        }
    }
}

// Looks at the whole screen, as the window can be smaller.
@Composable
internal fun isPhone(): Boolean {
    val bounds = LocalContext.current.screenBounds()
    return with(LocalDensity.current) { minOf(bounds.width(), bounds.height()).toDp() < 600.dp }
}

private fun Context.screenBounds(): Rect =
    getSystemService(WindowManager::class.java)!!.maximumWindowMetrics.bounds

private class PreviewSurface(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    // Null while there is no surface, such as in the background.
    var surfaceSize by mutableStateOf<Size?>(null)
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceSize = Size(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceSize = null
    }

    fun drawBackground(wallpaper: Bitmap?) {
        val canvas = holder.lockHardwareCanvas() ?: return
        try {
            canvas.drawColor(Color.DKGRAY)
            if (wallpaper == null) return
            // Center crop
            val scale = maxOf(canvas.width / wallpaper.width.toFloat(),
                canvas.height / wallpaper.height.toFloat())
            val width = (canvas.width / scale).toInt()
            val height = (canvas.height / scale).toInt()
            val left = (wallpaper.width - width) / 2
            val top = (wallpaper.height - height) / 2
            canvas.drawBitmap(wallpaper, Rect(left, top, left + width, top + height),
                Rect(0, 0, canvas.width, canvas.height), Paint(Paint.FILTER_BITMAP_FLAG))
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }
}

// SystemUI knows how far the clock can go, and answers every move with its position.
private class ClockDrag(
    private val session: PreviewSession,
    settings: ClockSettings,
    private val large: Boolean,
    private val onStops: (ClockStops) -> Unit,
    private val onMoved: (Map<String, Float>) -> Unit,
) {
    private val axes = positionAxes(large)
    private val startX = (settings.values[axes.first] ?: 0f) / 100f
    private val startY = (settings.values[axes.second] ?: 0f) / 100f
    private val replies = Messenger(Handler(Looper.getMainLooper()) { onReply(it.data) })
    private var distance = Offset.Zero
    private var waiting = 0
    private var ended = false
    private var position: Map<String, Float>? = null

    fun move(amount: Offset) {
        distance += amount
        if (session.moveClock(startX, startY, distance, replies)) waiting++
    }

    fun end() {
        ended = true
        finish()
    }

    private fun onReply(data: Bundle): Boolean {
        waiting--
        val x = data.getFloat("clock_x")
        val y = data.getFloat("clock_y")
        position = mapOf(
            axes.first to (x * 100f).roundToInt().toFloat(),
            axes.second to (y * 100f).roundToInt().toFloat(),
        )
        if (!ended) onStops(clockStops(x, y, large))
        finish()
        return true
    }

    private fun finish() {
        if (!ended || waiting > 0) return
        val axes = position ?: return
        // The preview is there already, don't open it again
        session.shown = session.shown?.let { it.copy(values = it.values + axes) }
        onMoved(axes)
    }
}

// Keeps one preview open in SystemUI. Opening another for the same surface replaces it.
private class PreviewSession(private val context: Context) {
    @Volatile private var callback: Message? = null
    @Volatile var shown: ClockSettings? = null

    // Null until SystemUI tells where the clock is.
    var bounds by mutableStateOf<ClockBounds?>(null)
        private set

    private val watcher = Messenger(Handler(Looper.getMainLooper()) { message ->
        message.data.getFloatArray("clock_bounds")?.takeIf { it.size == 4 }?.let {
            bounds = ClockBounds(
                ComposeRect(it[0], it[1], it[2], it[3]),
                message.data.getString("clock_size") == CLOCK_SIZE_LARGE,
            )
        }
        true
    })

    fun open(
        token: IBinder,
        displayId: Int,
        size: Size,
        portrait: Boolean,
        clock: ClockSettings,
        colors: WallpaperColors?,
    ): SurfacePackage? = try {
        val request = Bundle().apply {
            putBinder("host_token", token)
            putInt("display_id", displayId)
            putInt("width", size.width)
            putInt("height", size.height)
            putBoolean("force_portrait", portrait)
            // This clock needs assets only Wallpaper & style has.
            if (clock.clockId != CLOCK_ATLAS) {
                putString("clock_id", clock.clockId)
                putBundle("clock_style", Bundle().apply {
                    clock.values.forEach { (key, value) -> putFloat(key, value) }
                })
                putString("clock_info", clock.info.toSetting())
                clock.seedColor?.let { putInt("seed_color", it) }
                putBoolean("clock_system_colors", true)
                colors?.let { putParcelable("wallpaper_colors", it) }
            }
        }
        val result = context.contentResolver.call(AUTHORITY, "get_preview", null, request)
        callback = result?.getParcelable("callback", Message::class.java)
        shown = clock
        result?.getParcelable("surface_package", SurfacePackage::class.java)
    } catch (e: Exception) {
        Log.w(TAG, "Preview unavailable", e)
        null
    }

    fun showClock(large: Boolean) = send(Message.obtain().apply {
        what = MESSAGE_CLOCK_SIZE
        data = Bundle().apply {
            putString("clock_size", if (large) CLOCK_SIZE_LARGE else "clock_size_small")
        }
    })

    fun watchClock() = send(Message.obtain().apply {
        what = MESSAGE_WATCH_CLOCK
        replyTo = watcher
    })

    // The distance is a fraction of the preview size.
    fun moveClock(x: Float, y: Float, distance: Offset, replies: Messenger): Boolean =
        send(Message.obtain().apply {
            what = MESSAGE_MOVE_CLOCK
            replyTo = replies
            data = Bundle().apply {
                putFloat("clock_x", x)
                putFloat("clock_y", y)
                putFloat("drag_x", distance.x)
                putFloat("drag_y", distance.y)
            }
        })

    // Any unknown message ends the preview.
    fun close() {
        send(Message.obtain())
        callback = null
        shown = null
        bounds = null
    }

    private fun send(message: Message): Boolean = runCatching {
        callback?.replyTo?.send(message) != null
    }.onFailure { Log.w(TAG, "Preview is gone", it) }.getOrDefault(false)

    private companion object {
        const val AUTHORITY = "com.android.systemui.customization"
        const val MESSAGE_CLOCK_SIZE = 1119
        const val MESSAGE_MOVE_CLOCK = 1120
        const val MESSAGE_WATCH_CLOCK = 1121
        const val CLOCK_SIZE_LARGE = "clock_size_dynamic"
        const val CLOCK_ATLAS = "DIGITAL_CLOCK_ATLAS"
    }
}

private class Wallpaper(val bitmap: Bitmap?, val colors: WallpaperColors?)

private fun loadWallpaper(context: Context): Wallpaper {
    val manager = context.getSystemService(WallpaperManager::class.java)!!
    val bitmap = runCatching {
        when {
            // Live wallpapers have no image.
            manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK) != null -> null
            else -> manager.getBitmap(false, WallpaperManager.FLAG_LOCK)
                ?: manager.takeIf { it.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM) == null }
                    ?.getBitmap(false, WallpaperManager.FLAG_SYSTEM)
        }
    }.onFailure { Log.w(TAG, "Can't read the wallpaper", it) }.getOrNull()
    manager.forgetLoadedWallpaper()
    val colors = runCatching {
        manager.getWallpaperColors(WallpaperManager.FLAG_LOCK)
            ?: manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
    }.getOrNull()
    return Wallpaper(bitmap, colors)
}
