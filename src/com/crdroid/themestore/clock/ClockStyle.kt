/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.crdroid.themestore.clock

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.viewModelScope
import com.crdroid.themestore.R
import com.crdroid.themestore.overlay.OverlayCatalog
import com.crdroid.themestore.overlay.OverlayPart
import com.crdroid.themestore.overlay.OverlayPreview
import com.crdroid.themestore.overlay.OverlayRepository
import com.crdroid.themestore.overlay.OverlayStyle
import com.crdroid.themestore.overlay.OverlayStyleActivity
import com.crdroid.themestore.overlay.OverlayStyleViewModel
import com.crdroid.themestore.overlay.PreviewSource
import java.io.File
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// SystemUI's id of its built-in clock.
private const val DEFAULT_CLOCK_ID = "DEFAULT"

private val STYLE = OverlayStyle(
    id = "clock",
    catalog = "lockscreenclocks",
    parts = listOf(OverlayPart("clock", DEFAULT_CLOCK_ID)),
    preview = ClockThumbnail,
    themeEngine = false,
    currentLabel = R.string.themestore_clock_title,
    footer = R.string.themestore_clock_packs_footer,
)

class ClockStyleActivity : OverlayStyleActivity() {
    override val viewModelClass = ClockStyleViewModel::class.java

    @Composable
    override fun Screen() {
        ClockStyleContent(viewModel as ClockStyleViewModel)
    }
}

// Packs are apps rather than overlays, ClockRepository reads their thumbnails.
private object ClockThumbnail : OverlayPreview {
    override val scale get() = 2f

    override fun render(source: PreviewSource, size: Int): List<Bitmap>? = null
}

internal class ClockAxis(
    val key: String,
    val name: String,
    val min: Float,
    val max: Float,
    val default: Float,
    val toggle: Boolean,
)

// Values of every axis that is set, whether or not the clock declares it.
internal data class ClockSettings(
    val clockId: String,
    val seedColor: Int?,
    val values: Map<String, Float>,
    val dynamicSize: Boolean,
    val info: Set<ClockInfo>,
    val version: Long?,
) {
    val isMoved get() = ClockRepository.POSITION_AXES.any { (values[it] ?: 0f) != 0f }
}

// The axes that keep where a clock was moved to, as percentages of the room it has.
internal fun positionAxes(large: Boolean) =
    if (large) ClockRepository.AXIS_LARGE_X to ClockRepository.AXIS_LARGE_Y
    else ClockRepository.AXIS_SMALL_X to ClockRepository.AXIS_SMALL_Y

// How the lines of a clock are aligned, in the order of SystemUI's values.
internal enum class ClockAlign { AUTO, START, CENTER, END }

internal fun alignAxis(large: Boolean) =
    if (large) ClockRepository.AXIS_LARGE_ALIGN else ClockRepository.AXIS_SMALL_ALIGN

// What a style pack can show below the time, as SystemUI names it. The first available one is used.
internal enum class ClockInfo(val key: String) {
    MEDIA("media"),
    CALENDAR("calendar"),
    ALARM("alarm"),
    WEATHER("weather"),
}

internal fun Set<ClockInfo>.toSetting() = sorted().joinToString(",") { it.key }

internal class ClockRepository(context: Context, style: OverlayStyle) :
    OverlayRepository(context, style) {

    override fun installed(): List<String> {
        val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or
            PackageManager.MATCH_DIRECT_BOOT_UNAWARE
        val packs = pm.queryIntentServices(Intent(ACTION_CLOCK_STYLE), flags)
            .map { it.serviceInfo.packageName }
            .distinct()
            .sortedBy { label(it).lowercase() }
        return listOf(defaultKey) + packs
    }

    // SystemUI shows its default clock while the chosen pack is missing.
    override fun applied(): String {
        val id = clockId(readSettings())
        return if (isPack(id) && versionCode(id) == null) defaultKey else id
    }

    // Packs go by their package name, other clocks have ids like DIGITAL_CLOCK_METRO.
    private fun isPack(id: String) = '.' in id

    private fun clockId(json: JSONObject) = json.optString(KEY_CLOCK_ID).ifEmpty { defaultKey }

    override fun apply(key: String): Boolean = edit { json ->
        val old = clockId(json)
        if (old == key) return@edit
        // Every clock keeps its own customization.
        val metadata = json.optJSONObject(KEY_METADATA)
            ?: JSONObject().also { json.put(KEY_METADATA, it) }
        val saved = metadata.optJSONObject(KEY_SAVED_AXES)
            ?: JSONObject().also { metadata.put(KEY_SAVED_AXES, it) }
        json.optJSONArray(KEY_AXES)?.let { saved.put(old, it) }
        json.put(KEY_AXES, saved.optJSONArray(key) ?: JSONArray())
        json.put(KEY_CLOCK_ID, key)
    }

    fun settings(): ClockSettings {
        val json = readSettings()
        val id = applied()
        return ClockSettings(
            clockId = id,
            seedColor = if (json.isNull(KEY_SEED_COLOR)) null else json.optInt(KEY_SEED_COLOR),
            values = readAxes(json),
            dynamicSize = Settings.Secure.getIntForUser(context.contentResolver,
                Settings.Secure.LOCKSCREEN_USE_DOUBLE_LINE_CLOCK, 1, UserHandle.USER_CURRENT) != 0,
            info = readInfo(),
            version = if (isPack(id)) versionCode(id) else null,
        )
    }

    fun setAxes(values: Map<String, Float>): Boolean = edit { json ->
        val axes = JSONArray()
        (readAxes(json) + values).forEach { (k, v) ->
            axes.put(JSONObject().put("key", k).put("value", v.toDouble()))
        }
        json.put(KEY_AXES, axes)
    }

    fun setSeedColor(color: Int?): Boolean = edit { json ->
        if (color == null) json.remove(KEY_SEED_COLOR) else json.put(KEY_SEED_COLOR, color)
        // Wallpaper & style remembers which of its own colors was picked.
        json.optJSONObject(KEY_METADATA)?.remove(KEY_SELECTED_COLOR)
    }

    fun setDynamicSize(enabled: Boolean) {
        Settings.Secure.putIntForUser(context.contentResolver,
            Settings.Secure.LOCKSCREEN_USE_DOUBLE_LINE_CLOCK, if (enabled) 1 else 0,
            UserHandle.USER_CURRENT)
    }

    fun setInfo(info: Set<ClockInfo>) {
        Settings.Secure.putStringForUser(context.contentResolver,
            Settings.Secure.LOCK_SCREEN_CLOCK_INFO, info.toSetting(), UserHandle.USER_CURRENT)
    }

    private fun readInfo(): Set<ClockInfo> {
        val keys = Settings.Secure.getStringForUser(context.contentResolver,
            Settings.Secure.LOCK_SCREEN_CLOCK_INFO, UserHandle.USER_CURRENT)
            ?.split(',') ?: return setOf(ClockInfo.WEATHER)
        return ClockInfo.entries.filterTo(mutableSetOf()) { it.key in keys }
    }

    // What the pack lets users change, as SystemUI reads it.
    fun axes(key: String): List<ClockAxis> {
        if (!isPack(key)) return emptyList()
        return runCatching {
            val bytes = pm.getResourcesForApplication(key).assets.open("clock.json")
                .use { it.readNBytes(MAX_SPEC_BYTES) }
            val spec = JSONObject(String(bytes, Charsets.UTF_8))
            val array = spec.optJSONArray(KEY_AXES) ?: JSONArray()
            val declared = (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val min = o.getDouble("min").toFloat()
                val max = o.getDouble("max").toFloat()
                require(min < max) { "Bad range" }
                ClockAxis(o.getString("key"), o.getString("name"), min, max,
                    o.optDouble("value", min.toDouble()).toFloat().coerceIn(min, max),
                    o.optBoolean("toggle"))
            }
            // SystemUI adds these to every clock they apply to.
            val common = listOf(ClockAxis(AXIS_SCALE, "", 70f, 130f, 100f, false)) + dateAxes(spec)
            common.filter { axis -> declared.none { it.key == axis.key } } + declared
        }.onFailure { Log.w(TAG, "Can't read $key", it) }.getOrDefault(emptyList())
    }

    override fun icons(key: String): List<ImageBitmap>? = runCatching {
        if (isPack(key)) {
            val app = pm.getApplicationInfo(key, 0)
            thumbnail(pm.getResourcesForApplication(app), app.icon)
        } else {
            val res = pm.getResourcesForApplication(SYSTEMUI)
            thumbnail(res, res.getIdentifier("clock_default_thumbnail", "drawable", SYSTEMUI))
        }
    }.getOrNull()

    override fun archiveIcons(apk: File): List<ImageBitmap>? = runCatching {
        val app = pm.getPackageArchiveInfo(apk.path, 0)?.applicationInfo
            ?: return@runCatching null
        app.sourceDir = apk.path
        app.publicSourceDir = apk.path
        thumbnail(pm.getResourcesForApplication(app), app.icon)
    }.getOrNull()

    private fun thumbnail(res: Resources, id: Int): List<ImageBitmap>? {
        if (id == 0) return null
        val drawable = res.getDrawable(id, null) ?: return null
        if (drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return null
        val size = previewSize()
        val scale = min(size / drawable.intrinsicWidth.toFloat(),
            size / drawable.intrinsicHeight.toFloat())
        val width = (drawable.intrinsicWidth * scale).toInt()
        val height = (drawable.intrinsicHeight * scale).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, width, height)
        Canvas(bitmap).apply {
            translate((size - width) / 2f, (size - height) / 2f)
            drawable.draw(this)
        }
        return listOf(bitmap.asImageBitmap())
    }

    // SystemUI learns about the pack from a broadcast sent after the install.
    override suspend fun awaitInstalled(apk: OverlayCatalog.Apk): Boolean {
        delay(PACK_WAIT_MS)
        return versionCode(apk.packageName) != null
    }

    override suspend fun awaitRemoved(part: OverlayPart, pkg: String) {}

    private fun readAxes(json: JSONObject): Map<String, Float> {
        val array = json.optJSONArray(KEY_AXES) ?: return emptyMap()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            .filter { it.has("key") && it.has("value") }
            .associate { it.getString("key") to it.optDouble("value", 0.0).toFloat() }
    }

    private fun readSettings(): JSONObject {
        val raw = Settings.Secure.getStringForUser(context.contentResolver,
            Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_FACE, UserHandle.USER_CURRENT)
        if (raw.isNullOrBlank()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    @Synchronized
    private fun edit(change: (JSONObject) -> Unit): Boolean = try {
        val json = readSettings()
        change(json)
        Settings.Secure.putStringForUser(context.contentResolver,
            Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_FACE, json.toString(),
            UserHandle.USER_CURRENT)
    } catch (e: Exception) {
        Log.e(TAG, "Can't change the clock", e)
        false
    }

    companion object {
        const val AXIS_SCALE = "scale"
        const val AXIS_DATE_SIZE = "dateSize"
        const val AXIS_DATE_BELOW = "dateBelow"
        const val AXIS_LARGE_X = "largeX"
        const val AXIS_LARGE_Y = "largeY"
        const val AXIS_SMALL_X = "smallX"
        const val AXIS_SMALL_Y = "smallY"
        const val AXIS_LARGE_ALIGN = "largeAlign"
        const val AXIS_SMALL_ALIGN = "smallAlign"
        val POSITION_AXES = listOf(AXIS_LARGE_X, AXIS_LARGE_Y, AXIS_SMALL_X, AXIS_SMALL_Y)

        private const val TAG = "ClockRepository"
        private const val ACTION_CLOCK_STYLE = "com.android.systemui.action.CLOCK_STYLE"
        private const val SYSTEMUI = "com.android.systemui"
        private const val KEY_CLOCK_ID = "clockId"
        private const val KEY_SEED_COLOR = "seedColor"
        private const val KEY_AXES = "axes"
        private const val KEY_METADATA = "metadata"
        private const val KEY_SAVED_AXES = "savedAxes"
        private const val KEY_SELECTED_COLOR = "metadataSelectedColorId"
        private const val MAX_SPEC_BYTES = 256 * 1024
        private const val PACK_WAIT_MS = 1500L
    }
}

private val TIME_SOURCES = listOf("time", "words", "amPm")

// Same rules as StyleNode in SystemUI.
private fun dateAxes(spec: JSONObject): List<ClockAxis> {
    val faces = listOf(spec.getJSONObject("large"), spec.getJSONObject("small"))
    return listOfNotNull(
        ClockAxis(ClockRepository.AXIS_DATE_SIZE, "", 60f, 150f, 100f, false)
            .takeIf { faces.any { it.hasDateText() } },
        faces.firstNotNullOfOrNull { it.isDateBelow() }?.let {
            ClockAxis(ClockRepository.AXIS_DATE_BELOW, "", 0f, 1f, if (it) 1f else 0f, true)
        },
    )
}

private fun JSONObject.children(): List<JSONObject> {
    val array = optJSONArray("children") ?: return emptyList()
    return List(array.length()) { array.getJSONObject(it) }
}

private fun JSONObject.hasTime(): Boolean = when (getString("type")) {
    "text", "dots" -> TIME_SOURCES.any { has(it) }
    "analog" -> true
    else -> children().any { it.hasTime() }
}

private fun JSONObject.hasDate(): Boolean = when (getString("type")) {
    "text", "dots" -> has("date")
    else -> children().any { it.hasDate() }
}

private fun JSONObject.hasDateText(): Boolean =
    if (getString("type") == "text") has("date") else children().any { it.hasDateText() }

// Whether the date is below the time, or null if it can't move.
private fun JSONObject.isDateBelow(): Boolean? {
    val children = children()
    if (getString("type") == "column" && optDouble("gap", 0.0) >= 0 &&
        children.any { it.hasTime() }) {
        val date = children.indices.filter { children[it].hasDate() && !children[it].hasTime() }
            .singleOrNull()
        if (date != null && (date == 0 || date == children.lastIndex)) return date > 0
    }
    return children.firstNotNullOfOrNull { it.isDateBelow() }
}

class ClockStyleViewModel(application: Application) : OverlayStyleViewModel(application, STYLE) {

    private val clocks get() = repo as ClockRepository
    private val writeLock = Mutex()

    internal var settings by mutableStateOf<ClockSettings?>(null)
        private set
    internal var axes by mutableStateOf<List<ClockAxis>>(emptyList())
        private set

    override fun createRepository(context: Context): OverlayRepository =
        ClockRepository(context, style)

    override suspend fun onRebuilt() {
        val (newSettings, newAxes) = withContext(Dispatchers.IO) {
            clocks.settings().let { it to clocks.axes(it.clockId) }
        }
        settings = newSettings
        axes = newAxes
    }

    internal fun setAxis(axis: ClockAxis, value: Float) = setAxes(mapOf(axis.key to value))

    internal fun setAxes(values: Map<String, Float>) =
        update({ it.copy(values = it.values + values) }) { clocks.setAxes(values) }

    internal fun resetPosition() = setAxes(ClockRepository.POSITION_AXES.associateWith { 0f })

    internal fun setAlign(large: Boolean, align: ClockAlign) =
        setAxes(mapOf(alignAxis(large) to align.ordinal.toFloat()))

    internal fun setSeedColor(color: Int?) =
        update({ it.copy(seedColor = color) }) { clocks.setSeedColor(color) }

    internal fun setDynamicSize(enabled: Boolean) =
        update({ it.copy(dynamicSize = enabled) }) { clocks.setDynamicSize(enabled) }

    internal fun setInfo(item: ClockInfo, enabled: Boolean) {
        val old = settings?.info ?: return
        val info = if (enabled) old + item else old - item
        update({ it.copy(info = info) }) { clocks.setInfo(info) }
    }

    private fun update(change: (ClockSettings) -> ClockSettings, write: () -> Unit) {
        settings = settings?.let(change)
        viewModelScope.launch {
            writeLock.withLock { withContext(Dispatchers.IO) { write() } }
        }
    }
}
