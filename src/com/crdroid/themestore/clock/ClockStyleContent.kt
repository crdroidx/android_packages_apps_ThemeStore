/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.crdroid.themestore.clock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.crdroid.themestore.R
import com.crdroid.themestore.overlay.AvailableStyles
import com.crdroid.themestore.overlay.InstalledStyles
import com.crdroid.themestore.overlay.OverlayStyleScope
import com.crdroid.themestore.overlay.RemoveCurrentStyle
import com.crdroid.themestore.overlay.StyleProgress
import com.crdroid.themestore.ui.ActionItem
import com.crdroid.themestore.ui.ActionRow
import com.crdroid.themestore.ui.ColorPickerDialog
import com.crdroid.themestore.ui.FooterPreference
import com.crdroid.themestore.ui.LocalPreferenceShape
import com.crdroid.themestore.ui.Preference
import com.crdroid.themestore.ui.PreferenceDimens
import com.crdroid.themestore.ui.PreferenceGroup
import com.crdroid.themestore.ui.PreferenceScreen
import com.crdroid.themestore.ui.SliderPreference
import com.crdroid.themestore.ui.Swatch
import com.crdroid.themestore.ui.SwitchPreference
import kotlin.math.roundToInt

private const val AXIS_WEIGHT = "wght"
private const val AXIS_WIDTH = "wdth"
private val PERCENT_AXES = setOf(ClockRepository.AXIS_SCALE, ClockRepository.AXIS_DATE_SIZE)

@Composable
internal fun ClockStyleContent(vm: ClockStyleViewModel) {
    OverlayStyleScope(vm) {
        val size = rememberPreviewSize(vm)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val height = maxHeight
            // The preview stays in sight while the options scroll.
            if (maxWidth > height) {
                Row(Modifier.fillMaxSize()) {
                    val pane = Modifier.weight(0.45f).fillMaxHeight()
                    if (isPhone()) WidePreviewPane(vm, size, pane)
                    else PreviewPane(vm, size, height - 120.dp, pane)
                    ClockOptions(vm, size.showLarge, Modifier.weight(0.55f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    PreviewPane(vm, size, (height * 0.42f).coerceIn(200.dp, 480.dp),
                        Modifier.fillMaxWidth())
                    ClockOptions(vm, size.showLarge, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PreviewPane(
    vm: ClockStyleViewModel,
    size: PreviewSize,
    height: Dp,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = PreferenceDimens.ScreenInset, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        ClockPreview(
            settings = vm.settings,
            large = size.showLarge,
            onMoved = vm::setAxes,
            modifier = Modifier.heightIn(max = height.coerceAtLeast(120.dp)),
        )
        ClockName(vm)
        ActionRow(actions = sizeActions(size), modifier = Modifier.widthIn(max = 360.dp))
    }
}

// Gives the preview the full height, with its controls next to it.
@Composable
private fun WidePreviewPane(vm: ClockStyleViewModel, size: PreviewSize, modifier: Modifier) {
    Row(
        modifier = modifier.padding(horizontal = PreferenceDimens.ScreenInset, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ClockPreview(
            settings = vm.settings,
            large = size.showLarge,
            onMoved = vm::setAxes,
            modifier = Modifier.fillMaxHeight(),
        )
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ClockName(vm)
            sizeActions(size).forEach { ActionRow(actions = listOf(it)) }
        }
    }
}

private class PreviewSize(
    val dynamic: Boolean,
    val showLarge: Boolean,
    val setLarge: (Boolean) -> Unit,
)

@Composable
private fun rememberPreviewSize(vm: ClockStyleViewModel): PreviewSize {
    val dynamic = vm.settings?.dynamicSize ?: true
    var large by rememberSaveable { mutableStateOf(true) }
    return PreviewSize(dynamic, large && dynamic) { large = it }
}

@Composable
private fun ClockName(vm: ClockStyleViewModel) {
    Text(
        text = when {
            vm.settings == null -> ""
            else -> vm.current?.label ?: stringResource(R.string.themestore_clock_other)
        },
        style = MaterialTheme.typography.titleMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun sizeActions(size: PreviewSize) = listOf(
    ActionItem(
        text = stringResource(R.string.themestore_clock_preview_large),
        icon = Icons.Rounded.Fullscreen,
        enabled = size.dynamic,
        selected = size.showLarge,
        onClick = { size.setLarge(true) },
    ),
    ActionItem(
        text = stringResource(R.string.themestore_clock_preview_small),
        icon = Icons.Rounded.FullscreenExit,
        selected = !size.showLarge,
        onClick = { size.setLarge(false) },
    ),
)

@Composable
private fun ClockOptions(vm: ClockStyleViewModel, large: Boolean, modifier: Modifier) {
    PreferenceScreen(modifier) {
        StyleProgress(vm)
        RemoveCurrentStyle(vm)
        InstalledStyles(vm)
        vm.settings?.let {
            Spacer(Modifier.height(16.dp))
            Customization(vm, it, large)
            // Only style packs can show more than the time.
            if (it.version != null) {
                Spacer(Modifier.height(16.dp))
                InfoOptions(vm, it.info)
            }
        }
        AvailableStyles(vm)
        FooterPreference(text = stringResource(vm.style.footer))
    }
}

@Composable
private fun Customization(vm: ClockStyleViewModel, settings: ClockSettings, large: Boolean) {
    var pickColor by rememberSaveable { mutableStateOf(false) }
    if (pickColor) {
        ColorPickerDialog(
            initialColor = settings.seedColor ?: MaterialTheme.colorScheme.primary.toArgb(),
            onPick = vm::setSeedColor,
            onReset = { vm.setSeedColor(null) },
            onDismiss = { pickColor = false },
        )
    }
    PreferenceGroup(title = stringResource(R.string.themestore_clock_customize_section)) {
        vm.axes.forEach { axis ->
            item {
                AxisPreference(axis, settings.values[axis.key]) { vm.setAxis(axis, it) }
            }
        }
        // Only style packs can be moved.
        if (settings.version != null) {
            item {
                Preference(
                    title = stringResource(R.string.themestore_clock_position_title),
                    summary = stringResource(
                        if (settings.isMoved) R.string.themestore_clock_position_reset
                        else R.string.themestore_clock_position_summary,
                    ),
                    onClick = if (settings.isMoved) vm::resetPosition else null,
                )
            }
            item {
                AlignPreference(large, settings.values[alignAxis(large)]) { vm.setAlign(large, it) }
            }
        }
        item {
            Preference(
                title = stringResource(R.string.themestore_clock_color_title),
                summary = stringResource(
                    if (settings.seedColor == null) R.string.themestore_clock_color_wallpaper
                    else R.string.generic_custom_color,
                ),
                onClick = { pickColor = true },
                trailing = settings.seedColor?.let { { Swatch(it, selected = false, size = 32) } },
            )
        }
        item {
            SwitchPreference(
                title = stringResource(R.string.themestore_clock_dynamic_size_title),
                summary = stringResource(R.string.themestore_clock_large_summary),
                checked = settings.dynamicSize,
                onCheckedChange = vm::setDynamicSize,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlignPreference(large: Boolean, value: Float?, onChange: (ClockAlign) -> Unit) {
    val current = ClockAlign.entries.getOrNull(value?.roundToInt() ?: 0) ?: ClockAlign.AUTO
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val options = listOf(
        ClockAlign.AUTO to R.string.themestore_clock_align_auto,
        (if (isRtl) ClockAlign.END else ClockAlign.START) to R.string.themestore_clock_align_left,
        ClockAlign.CENTER to R.string.themestore_clock_align_center,
        (if (isRtl) ClockAlign.START else ClockAlign.END) to R.string.themestore_clock_align_right,
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = LocalPreferenceShape.current,
        color = MaterialTheme.colorScheme.surfaceBright,
    ) {
        Column {
            Preference(
                title = stringResource(
                    if (large) R.string.themestore_clock_align_large_title
                    else R.string.themestore_clock_align_small_title,
                ),
                summary = stringResource(R.string.themestore_clock_align_summary),
            )
            SingleChoiceSegmentedButtonRow(
                Modifier.fillMaxWidth().padding(
                    start = PreferenceDimens.RowPaddingH,
                    end = PreferenceDimens.RowPaddingH,
                    bottom = PreferenceDimens.RowPaddingV,
                ),
            ) {
                options.forEachIndexed { index, (align, label) ->
                    SegmentedButton(
                        selected = align == current,
                        onClick = { onChange(align) },
                        shape = SegmentedButtonDefaults.itemShape(index, options.size),
                        // The check mark takes the room of the text
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(label),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoOptions(vm: ClockStyleViewModel, info: Set<ClockInfo>) {
    PreferenceGroup(title = stringResource(R.string.themestore_clock_info_section)) {
        ClockInfo.entries.forEach { item ->
            item {
                SwitchPreference(
                    title = stringResource(
                        when (item) {
                            ClockInfo.MEDIA -> R.string.themestore_clock_info_media_title
                            ClockInfo.CALENDAR -> R.string.themestore_clock_info_calendar_title
                            ClockInfo.ALARM -> R.string.themestore_clock_info_alarm_title
                            ClockInfo.WEATHER -> R.string.themestore_clock_info_weather_title
                        },
                    ),
                    summary = stringResource(
                        when (item) {
                            ClockInfo.MEDIA -> R.string.themestore_clock_info_media_summary
                            ClockInfo.CALENDAR -> R.string.themestore_clock_info_calendar_summary
                            ClockInfo.ALARM -> R.string.themestore_clock_info_alarm_summary
                            ClockInfo.WEATHER -> R.string.themestore_clock_info_weather_summary
                        },
                    ),
                    checked = item in info,
                    onCheckedChange = { vm.setInfo(item, it) },
                )
            }
        }
    }
    FooterPreference(text = stringResource(R.string.themestore_clock_info_footer))
}

@Composable
private fun AxisPreference(axis: ClockAxis, value: Float?, onChange: (Float) -> Unit) {
    val current = (value ?: axis.default).coerceIn(axis.min, axis.max)
    val title = when (axis.key) {
        ClockRepository.AXIS_SCALE -> stringResource(R.string.themestore_clock_size_title)
        ClockRepository.AXIS_DATE_SIZE -> stringResource(R.string.themestore_clock_date_size_title)
        ClockRepository.AXIS_DATE_BELOW -> stringResource(R.string.themestore_clock_date_below_title)
        AXIS_WEIGHT -> stringResource(R.string.themestore_clock_weight_title)
        AXIS_WIDTH -> stringResource(R.string.themestore_clock_width_title)
        else -> axis.name
    }
    if (axis.toggle) {
        SwitchPreference(
            title = title,
            checked = current == axis.max,
            onCheckedChange = { onChange(if (it) axis.max else axis.min) },
        )
    } else {
        SliderPreference(
            title = title,
            value = current.roundToInt(),
            range = axis.min.roundToInt()..axis.max.roundToInt(),
            onValueChange = { onChange(it.toFloat()) },
            valueLabel = { if (axis.key in PERCENT_AXES) "$it%" else "$it" },
            defaultValue = axis.default.roundToInt(),
        )
    }
}
