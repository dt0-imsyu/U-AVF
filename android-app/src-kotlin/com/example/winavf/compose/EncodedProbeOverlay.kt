package com.example.winavf.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.winavf.ui.UiLanguage

/** Live metrics text shared between EncodedDisplayProbe and the Compose overlay. */
object EncodedProbeOverlayState {
    var status by mutableStateOf("")
}

@Composable
fun EncodedProbeOverlay(onExit: () -> Unit) {
    val lang = remember { StringsData.codeFor(UiLanguage.selected()) }
    val strings = remember(lang) { OpenAvfStrings(lang) }
    CompositionLocalProvider(LocalStrings provides strings, LocalPalette provides OledPalette) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier.align(Alignment.TopEnd).padding(14.dp)
            ) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE60C0C0F))
                        .border(1.dp, Color(0xFF32323B), RoundedCornerShape(50))
                        .pressClick(onExit, pressScale = 0.95f)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PixelIcon("display", tint = Color.White, size = 14.dp)
                    Text(strings["btn_close"], color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
            if (EncodedProbeOverlayState.status.isNotEmpty()) {
                Box(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                    Text(
                        EncodedProbeOverlayState.status,
                        color = Color(0xFFDADAE2),
                        style = OpenAvfType.mono.copy(fontSize = 11.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 620.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xB3000000))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** Java entry point: installs the overlay into a ComposeView owned by the probe dialog. */
fun installEncodedProbeOverlay(view: ComposeView, onExit: Runnable) {
    view.setContent { EncodedProbeOverlay { onExit.run() } }
}
