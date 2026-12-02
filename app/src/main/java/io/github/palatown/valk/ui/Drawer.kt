package io.github.palatown.valk.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Map buttons that fold away behind a handle, to leave the map clear. The handle sits on the
 * screen-edge side ([atTop]: above the buttons; otherwise below them); tap it, or swipe toward
 * the edge to fold and away from it to open. Whether it's folded is remembered under [key].
 */
@Composable
fun MapDrawer(key: String, atTop: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val prefs = LocalContext.current.let { c -> remember { c.getSharedPreferences("valk", 0) } }
    var folded by remember { mutableStateOf(prefs.getBoolean(key, false)) }
    fun fold(f: Boolean) { if (f != folded) { folded = f; prefs.edit().putBoolean(key, f).apply() } }

    val handle = @Composable {
        Surface(
            onClick = { fold(!folded) },
            shape = RoundedCornerShape(50), tonalElevation = 3.dp, shadowElevation = 4.dp,
            modifier = Modifier
                .semantics { contentDescription = if (folded) "Show buttons" else "Hide buttons" }
                .pointerInput(atTop) {
                    detectVerticalDragGestures { _, dy ->
                        val towardEdge = if (atTop) dy < -4 else dy > 4
                        val away = if (atTop) dy > 4 else dy < -4
                        if (towardEdge) fold(true) else if (away) fold(false)
                    }
                },
        ) {
            Box(Modifier.size(width = 56.dp, height = 24.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 28.dp, height = 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(50)))
            }
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (atTop) handle()
        AnimatedVisibility(visible = !folded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(
                Modifier.padding(top = if (atTop) 12.dp else 0.dp, bottom = if (atTop) 0.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = content,
            )
        }
        if (!atTop) handle()
    }
}
