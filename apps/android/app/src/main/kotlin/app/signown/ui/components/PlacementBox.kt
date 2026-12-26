package app.signown.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.signown.pdf.NormalizedPlacement
import app.signown.pdf.PlacementMath
import kotlin.math.roundToInt

/**
 * Something on a page that can be dragged, and resized from its bottom-right corner.
 *
 * [onTransform] receives a function rather than a finished value because several drag events can
 * arrive before the next recomposition; each must build on the latest placement.
 */
@Composable
fun PlacementBox(
    placement: NormalizedPlacement,
    ratio: Float?,
    pageSize: IntSize,
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onTransform: ((NormalizedPlacement) -> NormalizedPlacement) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val transform by rememberUpdatedState(onTransform)
    val select by rememberUpdatedState(onSelect)
    val color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF94A3B8)

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (placement.left * pageSize.width).roundToInt(),
                    (placement.top * pageSize.height).roundToInt(),
                )
            }
            .size(
                with(density) { (placement.width * pageSize.width).toDp() },
                with(density) { (placement.height * pageSize.height).toDp() },
            )
            .semantics { contentDescription = "$label, drag to move" }
            .pointerInput(pageSize) { detectTapGestures { select() } }
            .pointerInput(pageSize) {
                detectDragGestures(onDragStart = { select() }) { change, drag ->
                    change.consume()
                    transform { PlacementMath.move(it, drag.x / pageSize.width, drag.y / pageSize.height) }
                }
            },
    ) {
        Box(Modifier.fillMaxSize(), content = content)
        Box(Modifier.fillMaxSize().border(1.5.dp, color, RoundedCornerShape(3.dp)))
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(18.dp, 18.dp)
                    .size(36.dp)
                    .semantics { contentDescription = "Resize $label" }
                    .pointerInput(pageSize, ratio) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            transform {
                                PlacementMath.resize(it, drag.x / pageSize.width, drag.y / pageSize.height, ratio)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(18.dp).background(color, CircleShape).border(2.dp, Color.White, CircleShape))
            }
        }
    }
}
