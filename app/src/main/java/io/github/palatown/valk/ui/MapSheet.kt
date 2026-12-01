package io.github.palatown.valk.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * A menu over the bottom of the map that leaves the rest of the map uncovered and usable:
 * no dimming, and panning works around it. Under half the screen to start; the handle
 * makes it taller (drag up or tap) or closes it (drag down), as does Back.
 */
@Composable
fun BoxScope.MapSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = onDismiss)
    var tall by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(0f) }
    val screen = LocalConfiguration.current.screenHeightDp
    val threshold = with(LocalDensity.current) { 64.dp.toPx() }
    Surface(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .offset { IntOffset(0, drag.coerceAtLeast(0f).roundToInt()) }
            .heightIn(max = (screen * if (tall) 0.88f else 0.45f).dp),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 12.dp,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Box(
                Modifier.fillMaxWidth()
                    .pointerInput(tall) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                when {
                                    drag > threshold -> if (tall) tall = false else onDismiss()
                                    drag < -threshold -> tall = true
                                }
                                drag = 0f
                            },
                            onDragCancel = { drag = 0f },
                        ) { change, dy -> change.consume(); drag += dy }
                    }
                    .clickable { tall = !tall }
                    .padding(top = 12.dp, bottom = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(32.dp, 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(2.dp)))
            }
            content()
        }
    }
}
