package com.example.winavf.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun InstallerView(
    state: AppUiState,
    actions: OpenAvfActions,
    phone: Boolean,
) {
    val p = LocalPalette.current
    val s = strings()
    val stages = Stages.INSTALL
    val target = if (state.installActive) state.installProgress.coerceIn(0, 100) else 100
    val progress = androidx.compose.animation.core.animateIntAsState(target,
        androidx.compose.animation.core.tween(850), label = "installation").value
    val stageIndex = stages.indexOfFirst { progress <= it.end }.coerceAtLeast(0).let {
        if (progress >= 100) stages.lastIndex else it
    }
    val stage = stages[stageIndex]
    val done = progress >= 100 || !state.installActive

    Box(Modifier.fillMaxSize().background(p.bg)) {
        LedMatrix(
            shape = if (state.createOs == OsKind.WINDOWS) LedShape.WINDOWS else LedShape.UBUNTU,
            mode = if (done) LedMode.IDLE else LedMode.INSTALLER,
            progress = progress.toFloat(),
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = if (phone) 16.dp else 34.dp, vertical = if (phone) 16.dp else 28.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // top row
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BrandMark(size = 34.dp)
                    Column {
                        Text(s["inst_title"], color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            if (state.createOs == OsKind.WINDOWS) s["inst_target_win"] else s["inst_target_ubu"],
                            color = p.text2, style = OpenAvfType.mono.copy(fontSize = 11.sp),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton(s["btn_abort"], { actions.cancelInstall() }, small = true)
                }
            }

            // bottom panel
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(p.surface.copy(alpha = 0.9f))
                    .padding(horizontal = 22.dp, vertical = 18.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.language == "en") stage.titleEn else stage.titleRu,
                            color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                        )
                        Text(
                            if (state.language == "en") stage.detailEn else stage.detailRu,
                            color = p.text2, style = OpenAvfType.mono.copy(fontSize = 12.sp),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DotHeading(text = progress.toString(), step = 3.4.dp, radius = 1.3.dp)
                        if (done) {
                            PrimaryButton(s["btn_launch_now"], { actions.finishInstall() }, small = true)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    stages.forEachIndexed { index, st ->
                        val reached = index <= stageIndex
                        Column(Modifier.weight(1f)) {
                            val previous = if (index == 0) 0 else stages[index - 1].end
                            PixelProgress((progress - previous).toFloat() / (st.end - previous), p.accent, p.borderStrong)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                (if (state.language == "ru") st.nameRu else st.nameEn).uppercase(),
                                color = if (reached) p.text2 else p.text3,
                                style = OpenAvfType.monoSmall,
                                fontSize = 9.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
