package com.example.winavf.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One dialog surface for every modal in the app: confirmations, notices,
 * option pickers, rename input and the ADB permission commands. Replaces the
 * legacy Java ProductDialog visuals with the Nothing OS 3.0 card.
 */
@Composable
fun OpenAvfDialog(dialog: DialogState, actions: OpenAvfActions) {
    val p = LocalPalette.current
    val s = strings()
    var shown by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { shown = true }
    val enter by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.66f, stiffness = 520f),
        label = "dialog-enter",
    )
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = enter }
            .background(Color(0xAA000000))
            .pressClick({ actions.dismissDialog() }, pressScale = 1f),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(24.dp)
        Column(
            Modifier
                .graphicsLayer {
                    val sc = 0.9f + 0.1f * enter
                    scaleX = sc; scaleY = sc
                    translationY = (1f - enter) * 34f
                }
                .padding(24.dp)
                .widthIn(max = 470.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(p.surface)
                .border(1.dp, p.borderStrong, shape)
                .pressClick({}, pressScale = 1f)
                .padding(22.dp),
        ) {
            Text(dialog.title, color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(12.dp))
            when (dialog) {
                is DialogState.Message -> {
                    Text(
                        dialog.body,
                        color = p.text2,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                    if (!dialog.monoBlock.isNullOrEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            dialog.monoBlock,
                            color = p.text,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.bg)
                                .border(1.dp, p.border, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    if (dialog.shizukuActionLabel != null) {
                        PrimaryButton(
                            text = dialog.shizukuActionLabel,
                            onClick = { actions.grantAvfViaShizuku() },
                            enabled = dialog.shizukuActionEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        if (dialog.cancelLabel != null) {
                            SecondaryButton(dialog.cancelLabel, { actions.dismissDialog() })
                        }
                        if (dialog.shizukuActionLabel != null && !dialog.monoBlock.isNullOrEmpty()) {
                            SecondaryButton(s["btn_copy_adb"], { actions.copyAdbPermissions() })
                        }
                        PrimaryButton(
                            text = dialog.confirmLabel ?: s["btn_ok"],
                            onClick = { actions.dialogConfirm() },
                            accent = dialog.destructive,
                        )
                    }
                }
                is DialogState.Choice -> {
                    if (dialog.body.isNotEmpty()) {
                        Text(dialog.body, color = p.text2, fontSize = 13.sp, lineHeight = 20.sp)
                        Spacer(Modifier.height(12.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        dialog.options.forEachIndexed { index, option ->
                            val selected = index == dialog.selected
                            val primary = index == dialog.primary
                            val shape2 = RoundedCornerShape(14.dp)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(shape2)
                                    .background(if (primary) p.accent else if (selected) p.surface2 else p.bg)
                                    .border(1.dp, if (selected || primary) p.accent else p.borderStrong, shape2)
                                    .pressClick({ actions.dialogChoice(index) }, pressScale = 0.98f)
                                    .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val icon = dialog.icons?.getOrNull(index)
                                if (icon != null) {
                                    PixelIcon(icon, tint = if (primary) Color.White else p.text2, size = 15.dp)
                                } else {
                                    PixelIcon(if (selected) "check" else "chev", tint = if (primary) Color.White else p.text2, size = 14.dp)
                                }
                                Text(
                                    option,
                                    color = if (primary) Color.White else p.text,
                                    fontSize = 14.sp,
                                    fontWeight = if (selected || primary) FontWeight.SemiBold else FontWeight.Medium,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SecondaryButton(s["btn_cancel"], { actions.dismissDialog() })
                    }
                }
                is DialogState.Input -> {
                    var value by remember(dialog.title, dialog.initial) { mutableStateOf(dialog.initial) }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(p.bg, RoundedCornerShape(12.dp))
                            .border(1.dp, p.borderStrong, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        BasicTextField(
                            value = value,
                            onValueChange = { value = it.take(dialog.maxLength) },
                            singleLine = true,
                            textStyle = TextStyle(color = p.text, fontSize = 14.sp, fontFamily = OpenAvfFonts.Sans),
                            cursorBrush = SolidColor(p.text),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        SecondaryButton(s["btn_cancel"], { actions.dismissDialog() })
                        PrimaryButton(s["btn_save"], { actions.dialogSaveInput(value.trim()) }, enabled = value.trim().isNotEmpty())
                    }
                }
            }
        }
    }
}
