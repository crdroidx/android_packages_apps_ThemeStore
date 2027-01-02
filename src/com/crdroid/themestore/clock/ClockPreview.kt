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
import android.os.IBinder
import android.os.Message
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.SurfaceControlViewHost.SurfacePackage
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

private const val TAG = "ClockPreview"

/** The real lock screen, drawn by SystemUI with the given clock over the user's wallpaper. */
@Composable
internal fun ClockPreview(settings: ClockSettings?, large: Boolean, modifier: Modifier = Modifier) {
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
                withContext(Dispatchers.IO) {
                    session.open(token, displayId, size, portrait, clock, wallpaper.colors)
                }?.let {
                    view.setChildSurfacePackage(it)
                    session.showClock(showLarge)
                }
            }
        } finally {
            session.close()
        }
    }
    LaunchedEffect(session, large) { session.showClock(large) }

    AndroidView(
        factory = { view },
        modifier = modifier.aspectRatio(aspect, matchHeightConstraintsFirst = true),
    )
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

// Keeps one preview open in SystemUI. Opening another for the same surface replaces it.
private class PreviewSession(private val context: Context) {
    @Volatile private var callback: Message? = null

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
        result?.getParcelable("surface_package", SurfacePackage::class.java)
    } catch (e: Exception) {
        Log.w(TAG, "Preview unavailable", e)
        null
    }

    fun showClock(large: Boolean) = send(Message.obtain().apply {
        what = MESSAGE_CLOCK_SIZE
        data = Bundle().apply {
            putString("clock_size", if (large) "clock_size_dynamic" else "clock_size_small")
        }
    })

    // Any unknown message ends the preview.
    fun close() {
        send(Message.obtain())
        callback = null
    }

    private fun send(message: Message) {
        runCatching { callback?.replyTo?.send(message) }
            .onFailure { Log.w(TAG, "Preview is gone", it) }
    }

    private companion object {
        const val AUTHORITY = "com.android.systemui.customization"
        const val MESSAGE_CLOCK_SIZE = 1119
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
