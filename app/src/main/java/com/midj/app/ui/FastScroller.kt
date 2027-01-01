package com.midj.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Barra desplazadora rápida inteligente (Fast Scroller) para listas largas (>1,000 elementos).
 *  - Se coloca en el margen derecho con zona táctil estrecha (solo arrastre vertical) para no
 *    estorbar los botones ⋮ ni los clics de las filas.
 *  - Se atenúa suavemente en reposo y se resalta al desplazar o arrastrar.
 *  - Al arrastrar muestra una burbuja flotante coherente con el orden activo (A–Z/#, "Dic 2026", etc.).
 */
@Composable
fun BoxScope.SmartFastScroller(
    listState: LazyListState,
    itemCount: Int,
    labelForIndex: (Int) -> String,
    headerItemCount: Int = 0,
    minItemsToShow: Int = 12,
    modifier: Modifier = Modifier,
) {
    if (itemCount < minItemsToShow) return

    val accent = MaterialTheme.colorScheme.primary
    val accent2 = MaterialTheme.colorScheme.secondary
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var trackHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var dragTargetIndex by remember { mutableIntStateOf(0) }
    var visibleActive by remember { mutableStateOf(false) }

    val isScrolling by remember(listState) { derivedStateOf { listState.isScrollInProgress } }

    LaunchedEffect(isScrolling, isDragging) {
        if (isScrolling || isDragging) {
            visibleActive = true
        } else {
            delay(1500)
            visibleActive = false
        }
    }

    val scrollFraction by remember(listState, itemCount, headerItemCount) {
        derivedStateOf {
            if (itemCount <= 1) return@derivedStateOf 0f
            val layout = listState.layoutInfo
            val visibleDataItems = layout.visibleItemsInfo.count { it.index >= headerItemCount }.coerceAtLeast(1)
            val maxFirst = (itemCount - visibleDataItems).coerceAtLeast(1)
            val dataIdx = (listState.firstVisibleItemIndex - headerItemCount).coerceIn(0, maxFirst)
            (dataIdx.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
        }
    }

    val effectiveFraction = if (isDragging) dragFraction else scrollFraction
    val thumbHeightDp = 44.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val usableHeightPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val thumbTopPx = (effectiveFraction * usableHeightPx).roundToInt()

    val barAlpha by animateFloatAsState(
        targetValue = when {
            isDragging -> 1f
            visibleActive -> 0.88f
            else -> 0.24f
        },
        animationSpec = tween(durationMillis = 220),
        label = "fastScrollAlpha",
    )
    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 7.dp else if (visibleActive) 5.dp else 3.5.dp,
        animationSpec = tween(durationMillis = 160),
        label = "fastScrollThumbW",
    )
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
        label = "fastScrollBubbleAlpha",
    )
    val bubbleScale by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0.86f,
        animationSpec = tween(durationMillis = 140),
        label = "fastScrollBubbleScale",
    )

    val currentBubbleLabel = remember(dragTargetIndex, itemCount, labelForIndex) {
        if (itemCount <= 0) "" else labelForIndex(dragTargetIndex.coerceIn(0, itemCount - 1))
    }

    // Burbuja flotante alineada verticalmente con el pulgar (a la izquierda de la barra)
    if (bubbleAlpha > 0.02f && currentBubbleLabel.isNotEmpty()) {
        val bubbleHeightPx = with(density) { 44.dp.toPx() }
        val bubbleTopPx = (thumbTopPx + (thumbHeightPx - bubbleHeightPx) / 2f)
            .roundToInt()
            .coerceIn(0, (trackHeightPx - bubbleHeightPx).toInt().coerceAtLeast(0))

        Surface(
            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp, topEnd = 22.dp, bottomEnd = 6.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            border = BorderStroke(
                1.4.dp,
                Brush.linearGradient(listOf(accent, accent2)),
            ),
            shadowElevation = 10.dp,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 26.dp)
                .offset { IntOffset(0, bubbleTopPx) }
                .alpha(bubbleAlpha)
                .scale(bubbleScale)
                .widthIn(min = 50.dp),
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = currentBubbleLabel,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = accent,
                    maxLines = 1,
                )
            }
        }
    }

    // Carril interactivo estrecho en el borde derecho (solo arrastre vertical para no interceptar toques a ⋮)
    Box(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(22.dp)
            .padding(vertical = 8.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(itemCount, headerItemCount, usableHeightPx) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        val frac = ((offset.y - thumbHeightPx / 2f) / usableHeightPx).coerceIn(0f, 1f)
                        dragFraction = frac
                        val idx = (frac * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
                        dragTargetIndex = idx
                        scope.launch { listState.scrollToItem(headerItemCount + idx) }
                    },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        val frac = ((change.position.y - thumbHeightPx / 2f) / usableHeightPx).coerceIn(0f, 1f)
                        dragFraction = frac
                        val idx = (frac * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
                        if (idx != dragTargetIndex) {
                            dragTargetIndex = idx
                            scope.launch { listState.scrollToItem(headerItemCount + idx) }
                        }
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                )
            },
        contentAlignment = Alignment.TopEnd,
    ) {
        // Guía tenue visible al interactuar
        if (visibleActive || isDragging) {
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .fillMaxHeight()
                    .width(2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDragging) 0.55f else 0.25f)),
            )
        }
        // Indicador / pulgar deslizante
        Box(
            modifier = Modifier
                .padding(end = 2.dp)
                .offset { IntOffset(0, thumbTopPx) }
                .width(thumbWidth)
                .height(thumbHeightDp)
                .alpha(barAlpha)
                .clip(RoundedCornerShape(percent = 50))
                .background(
                    if (isDragging) Brush.verticalGradient(listOf(accent, accent2))
                    else Brush.verticalGradient(listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.65f)))
                ),
        )
    }
}
