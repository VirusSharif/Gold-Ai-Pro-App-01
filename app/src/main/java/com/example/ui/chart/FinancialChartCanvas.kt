package com.example.ui.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.TerminalSettings
import com.example.domain.model.Candle
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DrawingToolType
import com.example.domain.model.PositionBoxPresentation
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private data class PendingAnchor(
    val timeMs: Long,
    val price: Double
)

@Composable
fun FinancialChartCanvas(
    symbol: String,
    priceDecimals: Int,
    timeframe: Timeframe,
    candles: List<Candle>,
    activeSignal: TradeSignal?,
    drawings: List<ChartDrawing>,
    activeTool: DrawingToolType,
    selectedDrawingId: String?,
    showManualDrawings: Boolean,
    settings: TerminalSettings,
    showSignalBox: Boolean,
    onSelectDrawing: (String?) -> Unit,
    onCommitDrawing: (ChartDrawing) -> Unit,
    onRequestTextAnnotation: (timeMs: Long, price: Double) -> Unit,
    modifier: Modifier = Modifier,
    liveMarketPrice: Double? = null,
    positionBoxPresentations: Map<String, PositionBoxPresentation> = emptyMap(),
    selectedPositionBoxSignalId: String? = null,
    onSelectPositionBox: (String?) -> Unit = {},
    onUpdatePositionBoxPresentation: (PositionBoxPresentation) -> Unit = {}
) {
    val textMeasurer = rememberTextMeasurer()

    // Continuous float viewport coordinates keep bars, future empty space & anchored overlays synchronized across zoom/pan/resize
    var visibleBars by remember(symbol, timeframe) { mutableFloatStateOf(ChartCoordinateMapper.DEFAULT_VISIBLE_BARS) }
    var rightOffsetBars by remember(symbol, timeframe) {
        mutableFloatStateOf(
            ChartCoordinateMapper.initialRightOffsetForCount(
                candlesCount = candles.size.coerceAtLeast(16),
                visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS,
                configuredRightOffset = settings.defaultRightOffsetBars
            )
        )
    }
    var autoFollowEnabled by remember(symbol, timeframe) { mutableStateOf(true) }
    var previousCandleCount by remember(symbol, timeframe) { mutableIntStateOf(0) }
    var priceZoom by remember(symbol, timeframe) { mutableFloatStateOf(1.0f) }
    var pricePanFactor by remember(symbol, timeframe) { mutableFloatStateOf(0.0f) }
    var crosshairOffset by remember { mutableStateOf<Offset?>(null) }
    var canvasSizePx by remember { mutableStateOf(Size(900f, 600f)) }
    var pendingAnchor by remember(activeTool, symbol, timeframe) { mutableStateOf<PendingAnchor?>(null) }
    var draggingBoxPresentation by remember(symbol, timeframe) { mutableStateOf<PositionBoxPresentation?>(null) }

    val density = LocalDensity.current
    val timeFmt = remember(timeframe) {
        SimpleDateFormat(
            if (timeframe == Timeframe.D1) "MM/dd" else "HH:mm",
            Locale.US
        )
    }

    // Apply configured default right-side empty future space cleanly when candles load or Auto Follow is active.
    LaunchedEffect(candles.size, symbol, timeframe) {
        val currentCount = candles.size
        if (previousCandleCount > 0 && currentCount > previousCandleCount) {
            val addedBars = currentCount - previousCandleCount
            rightOffsetBars = ChartCoordinateMapper.onNewCandlesArrived(
                candlesCount = currentCount,
                addedBars = addedBars,
                visibleBars = visibleBars,
                currentRightOffsetBars = rightOffsetBars,
                autoFollow = autoFollowEnabled
            )
        } else if (currentCount > 0 && previousCandleCount == 0) {
            rightOffsetBars = ChartCoordinateMapper.initialRightOffsetForCount(
                candlesCount = currentCount,
                visibleBars = visibleBars,
                configuredRightOffset = settings.defaultRightOffsetBars
            )
            autoFollowEnabled = true
        }
        previousCandleCount = currentCount
    }

    LaunchedEffect(settings.defaultRightOffsetBars) {
        if (autoFollowEnabled && candles.isNotEmpty()) {
            rightOffsetBars = ChartCoordinateMapper.initialRightOffsetForCount(
                candlesCount = candles.size,
                visibleBars = visibleBars,
                configuredRightOffset = settings.defaultRightOffsetBars
            )
        }
    }

    Box(modifier = modifier.background(ObsidianBg)) {
        if (candles.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Awaiting historical market candles...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
            return@Box
        }

        val rightAxisWidthPx = with(density) { 76.dp.toPx() }
        val bottomAxisHeightPx = with(density) { 24.dp.toPx() }
        val activeChartWidth = (canvasSizePx.width - rightAxisWidthPx).coerceAtLeast(100f)
        val activeChartHeight = (canvasSizePx.height - bottomAxisHeightPx).coerceAtLeast(100f)

        val activeViewport = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = visibleBars,
            rightOffsetBars = rightOffsetBars,
            priceZoom = priceZoom,
            pricePanFactor = pricePanFactor,
            chartWidth = activeChartWidth,
            chartHeight = activeChartHeight,
            intervalMs = timeframe.intervalMs
        )
        val clampedVisible = activeViewport.visibleBars
        val startBar = activeViewport.startBar
        val minPrice = activeViewport.minPrice
        val maxPrice = activeViewport.maxPrice

        val isDisplayableSignal = activeSignal != null &&
            activeSignal.status != SignalStatus.INVALIDATED &&
            activeSignal.status != SignalStatus.EXPIRED
        val isBoxSelected = isDisplayableSignal &&
            showSignalBox &&
            selectedPositionBoxSignalId == activeSignal?.id
        val effectiveBoxPresentation = if (activeSignal != null) {
            if (draggingBoxPresentation?.signalId == activeSignal.id) {
                draggingBoxPresentation
            } else {
                positionBoxPresentations[activeSignal.id]
            }
        } else null

        val currentCandles by rememberUpdatedState(candles)
        val currentStartBar by rememberUpdatedState(startBar)
        val currentVisibleBars by rememberUpdatedState(clampedVisible)
        val currentRightOffsetBars by rememberUpdatedState(rightOffsetBars)
        val currentAutoFollow by rememberUpdatedState(autoFollowEnabled)
        val currentDefaultRightOffset by rememberUpdatedState(settings.defaultRightOffsetBars)
        val currentMinPrice by rememberUpdatedState(minPrice)
        val currentMaxPrice by rememberUpdatedState(maxPrice)
        val currentActiveTool by rememberUpdatedState(activeTool)
        val currentSelectedDrawingId by rememberUpdatedState(selectedDrawingId)
        val currentDrawings by rememberUpdatedState(drawings)
        val currentShowManualDrawings by rememberUpdatedState(showManualDrawings)
        val currentActiveSignal by rememberUpdatedState(activeSignal)
        val currentShowSignalBox by rememberUpdatedState(showSignalBox)
        val currentIsBoxSelected by rememberUpdatedState(isBoxSelected)
        val currentEffectiveBoxPresentation by rememberUpdatedState(effectiveBoxPresentation)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSizePx = Size(it.width.toFloat().coerceAtLeast(100f), it.height.toFloat().coerceAtLeast(100f)) }
                .pointerInput(symbol, timeframe) {
                    // Dedicated horizontal-only drag handler for selected AI Position Box handles.
                    // Never adjusts vertical price levels and leaves chart zoom/pan untouched elsewhere.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val sig = currentActiveSignal
                        if (!currentIsBoxSelected || sig == null || !currentShowSignalBox || currentActiveTool != DrawingToolType.SELECT) {
                            return@awaitEachGesture
                        }

                        val chartWidth = (size.width - 76.dp.toPx()).coerceAtLeast(100f)
                        val chartHeight = (size.height - 24.dp.toPx()).coerceAtLeast(100f)
                        val vp = ChartViewport(
                            candles = currentCandles,
                            startBar = currentStartBar,
                            visibleBars = currentVisibleBars,
                            minPrice = currentMinPrice,
                            maxPrice = currentMaxPrice,
                            chartWidth = chartWidth,
                            chartHeight = chartHeight,
                            intervalMs = timeframe.intervalMs
                        )
                        val pres = currentEffectiveBoxPresentation
                        val geom = ChartCoordinateMapper.computePositionBoxGeometry(vp, sig, pres)
                        val hitRadius = 28.dp.toPx()
                        val vMargin = 18.dp.toPx()
                        val inVertSpan = down.position.y in (geom.boxTop - vMargin)..(geom.boxBottom + vMargin)
                        val distRight = abs(down.position.x - geom.endX)
                        val distLeft = abs(down.position.x - geom.startX)

                        val hitHandle = when {
                            !inVertSpan -> PositionBoxHandle.NONE
                            distRight <= hitRadius && distLeft <= hitRadius ->
                                if (distRight <= distLeft) PositionBoxHandle.RIGHT else PositionBoxHandle.LEFT
                            distRight <= hitRadius -> PositionBoxHandle.RIGHT
                            distLeft <= hitRadius -> PositionBoxHandle.LEFT
                            else -> PositionBoxHandle.NONE
                        }
                        if (hitHandle == PositionBoxHandle.NONE) return@awaitEachGesture

                        val slopChange = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                            change.consume()
                        } ?: return@awaitEachGesture

                        var latestPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
                            viewport = vp,
                            signal = sig,
                            currentPresentation = pres,
                            handle = hitHandle,
                            targetX = slopChange.position.x.coerceIn(0f, chartWidth)
                        )
                        draggingBoxPresentation = latestPres

                        drag(slopChange.id) { change ->
                            if (this@awaitEachGesture.currentEvent.changes.count { it.pressed } > 1) {
                                return@drag
                            }
                            change.consume()
                            val clampedX = change.position.x.coerceIn(0f, chartWidth)
                            val liveVp = ChartViewport(
                                candles = currentCandles,
                                startBar = currentStartBar,
                                visibleBars = currentVisibleBars,
                                minPrice = currentMinPrice,
                                maxPrice = currentMaxPrice,
                                chartWidth = chartWidth,
                                chartHeight = chartHeight,
                                intervalMs = timeframe.intervalMs
                            )
                            latestPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
                                viewport = liveVp,
                                signal = sig,
                                currentPresentation = latestPres,
                                handle = hitHandle,
                                targetX = clampedX
                            )
                            draggingBoxPresentation = latestPres
                        }

                        onUpdatePositionBoxPresentation(latestPres)
                        draggingBoxPresentation = null
                    }
                }
                .pointerInput(symbol, timeframe) {
                    detectTapGestures(
                        onDoubleTap = {
                            crosshairOffset = null
                            visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS
                            rightOffsetBars = ChartCoordinateMapper.initialRightOffsetForCount(
                                candlesCount = currentCandles.size,
                                visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS,
                                configuredRightOffset = currentDefaultRightOffset
                            )
                            autoFollowEnabled = true
                            priceZoom = 1.0f
                            pricePanFactor = 0.0f
                        },
                        onLongPress = { pos ->
                            val chartWidth = (size.width - 76.dp.toPx()).coerceAtLeast(100f)
                            val chartHeight = (size.height - 24.dp.toPx()).coerceAtLeast(100f)
                            if (pos.x <= chartWidth && pos.y <= chartHeight) {
                                crosshairOffset = pos
                            }
                        },
                        onTap = { pos ->
                            val chartWidth = (size.width - 76.dp.toPx()).coerceAtLeast(100f)
                            val chartHeight = (size.height - 24.dp.toPx()).coerceAtLeast(100f)
                            if (pos.x > chartWidth || pos.y > chartHeight) {
                                crosshairOffset = null
                                onSelectPositionBox(null)
                                return@detectTapGestures
                            }

                            val vp = ChartViewport(
                                candles = currentCandles,
                                startBar = currentStartBar,
                                visibleBars = currentVisibleBars,
                                minPrice = currentMinPrice,
                                maxPrice = currentMaxPrice,
                                chartWidth = chartWidth,
                                chartHeight = chartHeight,
                                intervalMs = timeframe.intervalMs
                            )
                            val tapTime = ChartCoordinateMapper.xToTime(vp, pos.x)
                            val tapPrice = ChartCoordinateMapper.yToPrice(vp, pos.y)
                            val tool = currentActiveTool

                            if (tool == DrawingToolType.SELECT) {
                                val hit = if (currentShowManualDrawings) {
                                    currentDrawings.lastOrNull { d ->
                                        val x1 = ChartCoordinateMapper.timeToX(vp, d.time1Ms)
                                        val y1 = ChartCoordinateMapper.priceToY(vp, d.price1)
                                        val x2 = ChartCoordinateMapper.timeToX(vp, d.time2Ms)
                                        val y2 = ChartCoordinateMapper.priceToY(vp, d.price2)
                                        when (d.toolType) {
                                            DrawingToolType.HORIZONTAL_LINE,
                                            DrawingToolType.SUPPORT_RESISTANCE,
                                            DrawingToolType.PRICE_MARKER -> abs(pos.y - y1) < 28f
                                            DrawingToolType.RECTANGLE,
                                            DrawingToolType.FIB_RETRACEMENT,
                                            DrawingToolType.FIB_EXTENSION,
                                            DrawingToolType.LONG_POSITION,
                                            DrawingToolType.SHORT_POSITION -> {
                                                val left = min(x1, x2) - 18f
                                                val right = max(x1, x2) + 18f
                                                val top = min(y1, y2) - 18f
                                                val bottom = max(y1, y2) + 18f
                                                pos.x in left..right && pos.y in top..bottom
                                            }
                                            DrawingToolType.TEXT_ANNOTATION -> hypot(pos.x - x1, pos.y - y1) < 42f
                                            else -> distancePointToSegment(pos, Offset(x1, y1), Offset(x2, y2)) < 28f
                                        }
                                    }
                                } else null

                                if (hit != null) {
                                    onSelectDrawing(hit.id)
                                    onSelectPositionBox(null)
                                    crosshairOffset = null
                                    return@detectTapGestures
                                }

                                val sig = currentActiveSignal
                                val sigVisible = sig != null &&
                                    sig.status != SignalStatus.INVALIDATED &&
                                    sig.status != SignalStatus.EXPIRED &&
                                    currentShowSignalBox
                                if (sigVisible && sig != null) {
                                    val geom = ChartCoordinateMapper.computePositionBoxGeometry(vp, sig, currentEffectiveBoxPresentation)
                                    val knobRadius = 24.dp.toPx()
                                    val tappedHandleKnob = currentIsBoxSelected && (
                                        hypot(pos.x - geom.endX, pos.y - geom.yEntry) <= knobRadius ||
                                            hypot(pos.x - geom.startX, pos.y - geom.yEntry) <= knobRadius
                                        )
                                    if (tappedHandleKnob) {
                                        crosshairOffset = null
                                        return@detectTapGestures
                                    }
                                    if (currentIsBoxSelected) {
                                        // Deselect active position box cleanly without selecting underlying candlesticks
                                        onSelectPositionBox(null)
                                        onSelectDrawing(null)
                                        crosshairOffset = null
                                        return@detectTapGestures
                                    }
                                    val inBox = pos.x in (geom.startX - 8.dp.toPx())..(geom.endX + 8.dp.toPx()) &&
                                        pos.y in (geom.boxTop - 6.dp.toPx())..(geom.boxBottom + 6.dp.toPx())
                                    if (inBox) {
                                        onSelectPositionBox(sig.id)
                                        onSelectDrawing(null)
                                        crosshairOffset = null
                                        return@detectTapGestures
                                    }
                                }

                                onSelectDrawing(null)
                                onSelectPositionBox(null)
                                crosshairOffset = if (crosshairOffset != null) null else pos
                                return@detectTapGestures
                            }

                            when (tool) {
                                DrawingToolType.HORIZONTAL_LINE,
                                DrawingToolType.SUPPORT_RESISTANCE,
                                DrawingToolType.PRICE_MARKER -> {
                                    onCommitDrawing(
                                        ChartDrawing(
                                            id = "DRW_${UUID.randomUUID().toString().take(8)}",
                                            symbol = symbol,
                                            timeframe = timeframe.code,
                                            toolType = tool,
                                            time1Ms = tapTime,
                                            price1 = tapPrice,
                                            time2Ms = vp.candles.last().openTimeMs,
                                            price2 = tapPrice,
                                            label = formatPrice(tapPrice, priceDecimals),
                                            colorHex = if (tool == DrawingToolType.SUPPORT_RESISTANCE) 0xFF29B6F6 else 0xFFF0B90B
                                        )
                                    )
                                }
                                DrawingToolType.TEXT_ANNOTATION -> {
                                    onRequestTextAnnotation(tapTime, tapPrice)
                                }
                                else -> {
                                    val first = pendingAnchor
                                    if (first == null) {
                                        pendingAnchor = PendingAnchor(tapTime, tapPrice)
                                    } else {
                                        val baseRange = (currentMaxPrice - currentMinPrice).coerceAtLeast(abs(first.price) * 0.001)
                                        val color = when (tool) {
                                            DrawingToolType.LONG_POSITION -> 0xFF00C878
                                            DrawingToolType.SHORT_POSITION -> 0xFFFF4560
                                            DrawingToolType.FIB_RETRACEMENT, DrawingToolType.FIB_EXTENSION -> 0xFF9C7AFF
                                            else -> 0xFFF0B90B
                                        }
                                        val (finalSl, tpPrice) = when (tool) {
                                            DrawingToolType.LONG_POSITION -> {
                                                val risk = abs(first.price - tapPrice).coerceAtLeast(baseRange * 0.05)
                                                val sl = if (tapPrice < first.price) tapPrice else first.price - risk
                                                sl to (first.price + abs(first.price - sl) * 2.0)
                                            }
                                            DrawingToolType.SHORT_POSITION -> {
                                                val risk = abs(tapPrice - first.price).coerceAtLeast(baseRange * 0.05)
                                                val sl = if (tapPrice > first.price) tapPrice else first.price + risk
                                                sl to (first.price - abs(sl - first.price) * 2.0)
                                            }
                                            else -> tapPrice to null
                                        }
                                        onCommitDrawing(
                                            ChartDrawing(
                                                id = "DRW_${UUID.randomUUID().toString().take(8)}",
                                                symbol = symbol,
                                                timeframe = timeframe.code,
                                                toolType = tool,
                                                time1Ms = first.timeMs,
                                                price1 = first.price,
                                                time2Ms = tapTime,
                                                price2 = finalSl,
                                                price3 = tpPrice,
                                                colorHex = color
                                            )
                                        )
                                        pendingAnchor = null
                                    }
                                }
                            }
                        }
                    )
                }
                .pointerInput(symbol, timeframe) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val chartWidth = (size.width - 76.dp.toPx()).coerceAtLeast(100f)
                        val chartHeight = (size.height - 24.dp.toPx()).coerceAtLeast(100f)

                        val vp = ChartViewport(
                            candles = currentCandles,
                            startBar = currentStartBar,
                            visibleBars = currentVisibleBars,
                            minPrice = currentMinPrice,
                            maxPrice = currentMaxPrice,
                            chartWidth = chartWidth,
                            chartHeight = chartHeight,
                            intervalMs = timeframe.intervalMs
                        )

                        // Selected manual drawing drag/resize (only when not pinching)
                        val selected = currentDrawings.firstOrNull { it.id == currentSelectedDrawingId }
                        if (selected != null && currentActiveTool == DrawingToolType.SELECT && abs(zoom - 1f) < 0.005f) {
                            val x1 = ChartCoordinateMapper.timeToX(vp, selected.time1Ms)
                            val y1 = ChartCoordinateMapper.priceToY(vp, selected.price1)
                            val x2 = ChartCoordinateMapper.timeToX(vp, selected.time2Ms)
                            val y2 = ChartCoordinateMapper.priceToY(vp, selected.price2)
                            val near1 = hypot(centroid.x - x1, centroid.y - y1) < 42f
                            val near2 = hypot(centroid.x - x2, centroid.y - y2) < 42f
                            val nearLine = distancePointToSegment(centroid, Offset(x1, y1), Offset(x2, y2)) < 36f

                            if (near1 || near2 || nearLine) {
                                val priceDelta = -(pan.y / chartHeight) * (vp.maxPrice - vp.minPrice)
                                val deltaBars = pan.x / vp.barStep
                                val timeShiftMs = (deltaBars * timeframe.intervalMs).roundToLong()
                                val updated = when {
                                    near1 -> selected.copy(
                                        time1Ms = selected.time1Ms + timeShiftMs,
                                        price1 = selected.price1 + priceDelta
                                    )
                                    near2 -> selected.copy(
                                        time2Ms = selected.time2Ms + timeShiftMs,
                                        price2 = selected.price2 + priceDelta
                                    )
                                    else -> selected.copy(
                                        time1Ms = selected.time1Ms + timeShiftMs,
                                        time2Ms = selected.time2Ms + timeShiftMs,
                                        price1 = selected.price1 + priceDelta,
                                        price2 = selected.price2 + priceDelta,
                                        price3 = selected.price3?.plus(priceDelta)
                                    )
                                }
                                onCommitDrawing(updated)
                                return@detectTransformGestures
                            }
                        }

                        // Right-axis vertical drag adjusts price scale directly
                        if (centroid.x > chartWidth && abs(zoom - 1f) < 0.01f) {
                            val factor = 1f - (pan.y / chartHeight) * 2.2f
                            priceZoom = (priceZoom * factor).coerceIn(0.25f, 6.0f)
                            return@detectTransformGestures
                        }

                        if (abs(zoom - 1f) > 0.005f) {
                            // Anchor pinch zoom strictly to the candle bar under the pinch centroid,
                            // or scale configured future space proportionally while Auto Follow is ON.
                            val pivotRatio = (centroid.x / chartWidth).coerceIn(0f, 1f)
                            val (nextVisible, nextRight) = ChartCoordinateMapper.applyZoom(
                                candlesCount = currentCandles.size,
                                currentVisibleBars = vp.visibleBars,
                                currentRightOffsetBars = currentRightOffsetBars,
                                zoomFactor = zoom,
                                pivotRatio = pivotRatio,
                                autoFollow = currentAutoFollow,
                                panPx = pan.x,
                                chartWidth = chartWidth
                            )
                            visibleBars = nextVisible
                            rightOffsetBars = nextRight
                        } else {
                            // Unrestricted horizontal pan (left into history, right into future space) & vertical price pan
                            if (abs(pan.x) > 1.5f) {
                                rightOffsetBars = ChartCoordinateMapper.applyHorizontalPan(
                                    candlesCount = currentCandles.size,
                                    visibleBars = vp.visibleBars,
                                    currentRightOffsetBars = currentRightOffsetBars,
                                    panPx = pan.x,
                                    chartWidth = chartWidth
                                )
                                autoFollowEnabled = false
                            }
                            if (abs(pan.y) > 0.5f) {
                                pricePanFactor = (pricePanFactor + (pan.y / chartHeight) * 0.9f).coerceIn(-2.0f, 2.0f)
                            }
                        }
                    }
                }
        ) {
            val rightAxisWidth = 76.dp.toPx()
            val bottomAxisHeight = 24.dp.toPx()
            val chartWidth = (size.width - rightAxisWidth).coerceAtLeast(1f)
            val chartHeight = (size.height - bottomAxisHeight).coerceAtLeast(1f)

            val viewport = ChartViewport(
                candles = candles,
                startBar = startBar,
                visibleBars = clampedVisible,
                minPrice = minPrice,
                maxPrice = maxPrice,
                chartWidth = chartWidth,
                chartHeight = chartHeight,
                intervalMs = timeframe.intervalMs
            )

            val barStep = viewport.barStep
            val bodyWidth = (barStep * 0.64f).coerceIn(2f, 24f)

            val firstDrawIdx = max(0, floor(startBar.toDouble()).toInt() - 1)
            val lastDrawIdx = min(candles.lastIndex, ceil((startBar + clampedVisible).toDouble()).toInt() + 1)

            // 1. Minimal Subtle Gridlines & Right Price Axis Labels
            val gridCount = 5
            val axisTextStyle = TextStyle(
                fontFamily = JetBrainsMonoFamily,
                fontSize = 10.sp,
                color = TextSecondary
            )
            for (g in 0..gridCount) {
                val frac = g.toFloat() / gridCount
                val y = chartHeight * frac
                drawLine(
                    color = BorderHairline.copy(alpha = 0.22f),
                    start = Offset(0f, y),
                    end = Offset(chartWidth, y),
                    strokeWidth = 1f
                )
                val priceAtGrid = maxPrice - frac * (maxPrice - minPrice)
                drawText(
                    textMeasurer = textMeasurer,
                    text = formatPrice(priceAtGrid, priceDecimals),
                    topLeft = Offset(chartWidth + 6.dp.toPx(), (y - 7.dp.toPx()).coerceIn(2f, chartHeight - 14.dp.toPx())),
                    style = axisTextStyle
                )
            }

            // Minimal Vertical Time Gridlines & Clear Time Labels (extends naturally into empty future space without fake candles)
            val timeStep = max(1, (clampedVisible / 5f).roundToInt())
            val firstGridBar = floor(startBar.toDouble()).toInt()
            val lastGridBar = ceil((startBar + clampedVisible).toDouble()).toInt()
            val startAligned = if (firstGridBar >= 0) {
                (firstGridBar / timeStep) * timeStep
            } else {
                ((firstGridBar - timeStep + 1) / timeStep) * timeStep
            }
            val firstCandleTime = candles.first().openTimeMs
            val lastCandleTime = candles.last().openTimeMs
            for (idx in startAligned..lastGridBar step timeStep) {
                val x = ChartCoordinateMapper.candleCenterX(viewport, idx)
                if (x in 0f..chartWidth) {
                    drawLine(
                        color = BorderHairline.copy(alpha = 0.16f),
                        start = Offset(x, 0f),
                        end = Offset(x, chartHeight),
                        strokeWidth = 1f
                    )
                    val barTimeMs = when {
                        idx in candles.indices -> candles[idx].openTimeMs
                        idx < 0 -> firstCandleTime + idx.toLong() * timeframe.intervalMs
                        else -> lastCandleTime + (idx - candles.lastIndex).toLong() * timeframe.intervalMs
                    }
                    drawText(
                        textMeasurer = textMeasurer,
                        text = timeFmt.format(Date(barTimeMs)),
                        topLeft = Offset((x - 16.dp.toPx()).coerceIn(2f, chartWidth - 36.dp.toPx()), chartHeight + 4.dp.toPx()),
                        style = axisTextStyle
                    )
                }
            }

            // Axis separator borders
            drawLine(BorderHairline.copy(alpha = 0.65f), Offset(chartWidth, 0f), Offset(chartWidth, chartHeight), 1.2f)
            drawLine(BorderHairline.copy(alpha = 0.65f), Offset(0f, chartHeight), Offset(size.width, chartHeight), 1.2f)

            // Clip chart interior so bars, position boxes, and drawings clip cleanly when zooming/scrolling off-screen
            clipRect(left = 0f, top = 0f, right = chartWidth, bottom = chartHeight) {
                // 2. Optional Volume Histogram (strictly disabled by default)
                if (settings.showVolumeBars) {
                    val sliceMaxVol = (firstDrawIdx..lastDrawIdx).maxOfOrNull { candles[it].volume }?.coerceAtLeast(0.0) ?: 0.0
                    if (sliceMaxVol > 0.0) {
                        val volZoneH = chartHeight * 0.12f
                        for (idx in firstDrawIdx..lastDrawIdx) {
                            val c = candles[idx]
                            val x = ChartCoordinateMapper.candleCenterX(viewport, idx)
                            val h = ((c.volume / sliceMaxVol).toFloat() * volZoneH).coerceAtLeast(1f)
                            val col = if (c.close >= c.open) BullishGreen.copy(alpha = 0.18f) else BearishRed.copy(alpha = 0.18f)
                            drawRect(
                                color = col,
                                topLeft = Offset(x - bodyWidth / 2f, chartHeight - h),
                                size = Size(bodyWidth, h)
                            )
                        }
                    }
                }

                // 3. Position Box shaded zones (behind candles so candlesticks remain unobstructed)
                if (isDisplayableSignal && showSignalBox) {
                    drawSignalPositionBoxZones(
                        signal = activeSignal!!,
                        presentation = effectiveBoxPresentation,
                        viewport = viewport
                    )
                }

                // 4. Clean Institutional Candlesticks (Historical + Live)
                for (idx in firstDrawIdx..lastDrawIdx) {
                    val c = candles[idx]
                    val x = ChartCoordinateMapper.candleCenterX(viewport, idx)
                    val isBull = c.close >= c.open
                    val color = if (isBull) BullishGreen else BearishRed
                    val yHigh = ChartCoordinateMapper.priceToY(viewport, c.high)
                    val yLow = ChartCoordinateMapper.priceToY(viewport, c.low)
                    val yOpen = ChartCoordinateMapper.priceToY(viewport, c.open)
                    val yClose = ChartCoordinateMapper.priceToY(viewport, c.close)

                    drawLine(color, Offset(x, yHigh), Offset(x, yLow), strokeWidth = 1.5f)
                    val top = min(yOpen, yClose)
                    val bot = max(yOpen, yClose)
                    val h = (bot - top).coerceAtLeast(2f)
                    drawRect(
                        color = color,
                        topLeft = Offset(x - bodyWidth / 2f, top),
                        size = Size(bodyWidth, h)
                    )
                }

                // 5. Position Box level lines, tags, interactive resize handles, and Live Price Movement Tracking Line
                if (isDisplayableSignal && showSignalBox) {
                    drawSignalPositionBoxOverlay(
                        signal = activeSignal!!,
                        presentation = effectiveBoxPresentation,
                        isSelected = isBoxSelected,
                        viewport = viewport,
                        textMeasurer = textMeasurer
                    )
                    drawTrackingLineContent(
                        signal = activeSignal,
                        liveMarketPrice = liveMarketPrice,
                        viewport = viewport
                    )
                }

                // 5. User Manual Drawings (same time-price CoordinateMapper)
                if (showManualDrawings) {
                    drawings.forEach { d ->
                        drawUserDrawingContent(
                            drawing = d,
                            isSelected = d.id == selectedDrawingId,
                            priceDecimals = priceDecimals,
                            viewport = viewport,
                            textMeasurer = textMeasurer
                        )
                    }
                }

                // Pending 2-tap anchor preview
                pendingAnchor?.let { anchor ->
                    val ax = ChartCoordinateMapper.timeToX(viewport, anchor.timeMs)
                    val ay = ChartCoordinateMapper.priceToY(viewport, anchor.price)
                    drawCircle(InstitutionalGold, radius = 6.dp.toPx(), center = Offset(ax, ay))
                    drawCircle(ObsidianBg, radius = 3.dp.toPx(), center = Offset(ax, ay))
                }

                // Live price dashed line inside clipped chart area
                val lastCandle = candles.last()
                val lastY = ChartCoordinateMapper.priceToY(viewport, lastCandle.close)
                val lastCol = if (lastCandle.close >= lastCandle.open) BullishGreen else BearishRed
                if (lastY in -2f..(chartHeight + 2f)) {
                    drawLine(
                        color = lastCol.copy(alpha = 0.85f),
                        start = Offset(0f, lastY),
                        end = Offset(chartWidth, lastY),
                        strokeWidth = 1.2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                    )
                }

                // Crosshair dashed lines inside clipped chart area
                crosshairOffset?.let { pos ->
                    if (pos.x in 0f..chartWidth && pos.y in 0f..chartHeight) {
                        drawLine(TextSecondary.copy(alpha = 0.7f), Offset(pos.x, 0f), Offset(pos.x, chartHeight), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                        drawLine(TextSecondary.copy(alpha = 0.7f), Offset(0f, pos.y), Offset(chartWidth, pos.y), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                    }
                }
            }

            // Right-Axis Price Badges (drawn outside chart clipRect, strictly when inside Y viewport!)
            if (activeSignal != null &&
                activeSignal.status != SignalStatus.INVALIDATED &&
                activeSignal.status != SignalStatus.EXPIRED &&
                showSignalBox
            ) {
                drawSignalAxisBadges(
                    signal = activeSignal,
                    priceDecimals = priceDecimals,
                    viewport = viewport,
                    textMeasurer = textMeasurer
                )
            }

            if (showManualDrawings) {
                drawings.filter { it.toolType == DrawingToolType.HORIZONTAL_LINE }.forEach { d ->
                    val y1 = ChartCoordinateMapper.priceToY(viewport, d.price1)
                    if (y1 in -2f..(chartHeight + 2f)) {
                        drawAxisPriceBadge(
                            textMeasurer = textMeasurer,
                            priceText = formatPrice(d.price1, priceDecimals),
                            x = chartWidth + 2.dp.toPx(),
                            y = y1,
                            bgColor = Color(d.colorHex),
                            textColor = ObsidianBg,
                            maxChartHeight = chartHeight
                        )
                    }
                }
            }

            val lastCandle = candles.last()
            val lastY = ChartCoordinateMapper.priceToY(viewport, lastCandle.close)
            val lastCol = if (lastCandle.close >= lastCandle.open) BullishGreen else BearishRed
            if (lastY in -2f..(chartHeight + 2f)) {
                drawAxisPriceBadge(
                    textMeasurer = textMeasurer,
                    priceText = formatPrice(lastCandle.close, priceDecimals),
                    x = chartWidth + 2.dp.toPx(),
                    y = lastY,
                    bgColor = lastCol,
                    textColor = ObsidianBg,
                    maxChartHeight = chartHeight
                )
            }

            crosshairOffset?.let { pos ->
                if (pos.x in 0f..chartWidth && pos.y in 0f..chartHeight) {
                    val cPrice = ChartCoordinateMapper.yToPrice(viewport, pos.y)
                    drawAxisPriceBadge(
                        textMeasurer = textMeasurer,
                        priceText = formatPrice(cPrice, priceDecimals),
                        x = chartWidth + 2.dp.toPx(),
                        y = pos.y,
                        bgColor = ElevatedSurface,
                        textColor = TextPrimary,
                        maxChartHeight = chartHeight
                    )
                }
            }
        }

        // Crosshair OHLCV compact readout in top-left corner when active (future space displays projected time + price, never fake OHLC)
        crosshairOffset?.let { pos ->
            val continuousBar = activeViewport.startBar + (pos.x / activeViewport.barStep) - 0.5f
            val readoutText = if (continuousBar in -0.5f..(candles.lastIndex + 0.5f)) {
                val idx = continuousBar.roundToInt().coerceIn(0, candles.lastIndex)
                val c = candles[idx]
                "O:${formatPrice(c.open, priceDecimals)} H:${formatPrice(c.high, priceDecimals)} L:${formatPrice(c.low, priceDecimals)} C:${formatPrice(c.close, priceDecimals)}"
            } else {
                val futureTimeMs = ChartCoordinateMapper.xToTime(activeViewport, pos.x)
                val cursorPrice = ChartCoordinateMapper.yToPrice(activeViewport, pos.y)
                "Future ${timeFmt.format(Date(futureTimeMs))} • ${formatPrice(cursorPrice, priceDecimals)}"
            }
            Surface(
                color = ElevatedSurface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                Text(
                    text = readoutText,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Bottom-left compact zoom, Auto Follow toggle, and reset controls
        val defaultRightOffset = ChartCoordinateMapper.initialRightOffsetForCount(
            candlesCount = candles.size,
            visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS,
            configuredRightOffset = settings.defaultRightOffsetBars
        )
        val isViewModified = !autoFollowEnabled ||
            priceZoom != 1.0f ||
            abs(pricePanFactor) > 0.01f ||
            abs(visibleBars - ChartCoordinateMapper.DEFAULT_VISIBLE_BARS) > 1f ||
            abs(rightOffsetBars - defaultRightOffset) > 1f
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 8.dp, bottom = 30.dp)
        ) {
            ChartControlPill(
                onClick = {
                    val (nextVis, nextRight) = ChartCoordinateMapper.applyZoom(
                        candlesCount = candles.size,
                        currentVisibleBars = clampedVisible,
                        currentRightOffsetBars = rightOffsetBars,
                        zoomFactor = 1.25f,
                        pivotRatio = 0.5f,
                        autoFollow = autoFollowEnabled,
                        chartWidth = activeChartWidth
                    )
                    visibleBars = nextVis
                    rightOffsetBars = nextRight
                },
                icon = Icons.Default.Add,
                desc = "Zoom in chart",
                modifier = Modifier.testTag("chart_zoom_in")
            )
            ChartControlPill(
                onClick = {
                    val (nextVis, nextRight) = ChartCoordinateMapper.applyZoom(
                        candlesCount = candles.size,
                        currentVisibleBars = clampedVisible,
                        currentRightOffsetBars = rightOffsetBars,
                        zoomFactor = 0.8f,
                        pivotRatio = 0.5f,
                        autoFollow = autoFollowEnabled,
                        chartWidth = activeChartWidth
                    )
                    visibleBars = nextVis
                    rightOffsetBars = nextRight
                },
                icon = Icons.Default.Remove,
                desc = "Zoom out chart",
                modifier = Modifier.testTag("chart_zoom_out")
            )
            Surface(
                onClick = {
                    if (autoFollowEnabled) {
                        autoFollowEnabled = false
                    } else {
                        autoFollowEnabled = true
                        rightOffsetBars = ChartCoordinateMapper.initialRightOffsetForCount(
                            candlesCount = candles.size,
                            visibleBars = clampedVisible,
                            configuredRightOffset = settings.defaultRightOffsetBars
                        )
                    }
                },
                color = if (autoFollowEnabled) InstitutionalGold.copy(alpha = 0.16f) else ElevatedSurface.copy(alpha = 0.85f),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, if (autoFollowEnabled) InstitutionalGold.copy(alpha = 0.75f) else BorderHairline),
                modifier = Modifier
                    .height(34.dp)
                    .testTag("chart_auto_follow_toggle")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(
                                color = if (autoFollowEnabled) BullishGreen else TextSecondary.copy(alpha = 0.5f),
                                shape = CircleShape
                            )
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Auto",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (autoFollowEnabled) InstitutionalGold else TextSecondary
                    )
                }
            }
            if (isViewModified) {
                Surface(
                    onClick = {
                        visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS
                        rightOffsetBars = defaultRightOffset
                        autoFollowEnabled = true
                        priceZoom = 1.0f
                        pricePanFactor = 0.0f
                        crosshairOffset = null
                    },
                    color = InstitutionalGold.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, InstitutionalGold),
                    modifier = Modifier
                        .height(34.dp)
                        .testTag("chart_reset_view")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CenterFocusStrong,
                            contentDescription = "Reset chart view",
                            tint = InstitutionalGold,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = InstitutionalGold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartControlPill(
    onClick: () -> Unit,
    icon: ImageVector,
    desc: String,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ElevatedSurface.copy(alpha = 0.85f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(34.dp)
        ) {
            Icon(icon, contentDescription = desc, tint = TextSecondary, modifier = Modifier.size(16.dp))
        }
    }
}

private fun DrawScope.drawSignalPositionBoxZones(
    signal: TradeSignal,
    presentation: PositionBoxPresentation?,
    viewport: ChartViewport
) {
    val geom = ChartCoordinateMapper.computePositionBoxGeometry(viewport, signal, presentation)
    // Skip drawing if the anchored box has scrolled completely off-screen horizontally
    if (geom.endX < 0f || geom.startX > viewport.chartWidth) return

    val isConditional = signal.status.isAwaitingExecution
    val isSlHit = signal.status == SignalStatus.STOP_LOSS_HIT
    val profitZoneAlpha = when {
        isSlHit -> 0.06f
        isConditional -> 0.09f
        else -> 0.16f
    }
    val riskZoneAlpha = when {
        isSlHit -> 0.24f
        isConditional -> 0.10f
        else -> 0.16f
    }

    // Green Profit Zone (Entry <-> TP3)
    if (geom.profitBottom > geom.profitTop) {
        drawRect(
            color = BullishGreen.copy(alpha = profitZoneAlpha),
            topLeft = Offset(geom.startX, geom.profitTop),
            size = Size(geom.boxWidth, geom.profitBottom - geom.profitTop)
        )
    }

    // Red Risk Zone (Entry <-> SL)
    if (geom.riskBottom > geom.riskTop) {
        drawRect(
            color = BearishRed.copy(alpha = riskZoneAlpha),
            topLeft = Offset(geom.startX, geom.riskTop),
            size = Size(geom.boxWidth, geom.riskBottom - geom.riskTop)
        )
    }
}

private fun DrawScope.drawSignalPositionBoxOverlay(
    signal: TradeSignal,
    presentation: PositionBoxPresentation?,
    isSelected: Boolean,
    viewport: ChartViewport,
    textMeasurer: TextMeasurer
) {
    val geom = ChartCoordinateMapper.computePositionBoxGeometry(viewport, signal, presentation)
    // Skip drawing if the anchored box has scrolled completely off-screen horizontally
    if (geom.endX < 0f || geom.startX > viewport.chartWidth) return

    val isSlHit = signal.status == SignalStatus.STOP_LOSS_HIT
    val isUnverifiedOrAmbiguous = signal.status == SignalStatus.AMBIGUOUS || signal.status == SignalStatus.UNVERIFIED

    val entryColor = when {
        isSlHit -> BearishRed
        isUnverifiedOrAmbiguous -> Color(0xFFFFA726)
        signal.status == SignalStatus.ENTRY_TRIGGERED -> CyanAccent
        signal.status == SignalStatus.TP1_HIT || signal.status == SignalStatus.TP2_HIT || signal.status == SignalStatus.TP3_HIT -> BullishGreen
        else -> InstitutionalGold
    }
    val entryTag = "ENTRY • ${signal.status.label}"
    val slTag = if (isSlHit) "SL HIT" else "SL"

    val pillX = max(geom.startX + 4.dp.toPx(), 4.dp.toPx()).coerceAtMost(max(4.dp.toPx(), geom.endX - 48.dp.toPx()))

    fun drawLevelLine(y: Float, tag: String, color: Color) {
        if (y < -4f || y > viewport.chartHeight + 4f) return
        drawLine(
            color = color.copy(alpha = 0.92f),
            start = Offset(geom.startX, y),
            end = Offset(geom.endX, y),
            strokeWidth = 2f
        )
        drawTagPill(
            textMeasurer = textMeasurer,
            text = tag,
            topLeft = Offset(pillX, (y - 14.dp.toPx()).coerceIn(2f, viewport.chartHeight - 16.dp.toPx())),
            color = color
        )
    }

    drawLevelLine(geom.yEntry, entryTag, entryColor)
    if (signal.statusExplanation.isNotBlank() && geom.yEntry in -4f..(viewport.chartHeight - 18.dp.toPx())) {
        val compactWhy = signal.statusExplanation.let { txt ->
            if (txt.length > 52) txt.take(49) + "..." else txt
        }
        drawTagPill(
            textMeasurer = textMeasurer,
            text = compactWhy,
            topLeft = Offset(
                pillX,
                (geom.yEntry + 4.dp.toPx()).coerceIn(2f, viewport.chartHeight - 16.dp.toPx())
            ),
            color = if (signal.isFeedStaleOrDisconnected) Color(0xFFFFA726) else entryColor.copy(alpha = 0.85f)
        )
    }
    drawLevelLine(geom.ySl, slTag, BearishRed)
    drawLevelLine(geom.yTp1, if (signal.tp1Hit) "TP1✓" else "TP1", BullishGreen)
    drawLevelLine(geom.yTp2, if (signal.tp2Hit) "TP2✓" else "TP2", BullishGreen)
    drawLevelLine(geom.yTp3, if (signal.tp3Hit) "TP3✓" else "TP3", BullishGreen)

    // Interactive horizontal-only resize handles shown strictly when Position Box is selected
    if (isSelected) {
        val topClamped = geom.boxTop.coerceIn(0f, viewport.chartHeight)
        val botClamped = geom.boxBottom.coerceIn(0f, viewport.chartHeight)
        val handleY = geom.yEntry.coerceIn(12.dp.toPx(), (viewport.chartHeight - 12.dp.toPx()).coerceAtLeast(12.dp.toPx()))
        val handleOuterR = 8.dp.toPx()
        val handleInnerR = 4.5.dp.toPx()

        for (edgeX in listOf(geom.startX, geom.endX)) {
            if (edgeX in -handleOuterR..(viewport.chartWidth + handleOuterR)) {
                drawLine(
                    color = InstitutionalGold.copy(alpha = 0.85f),
                    start = Offset(edgeX, topClamped),
                    end = Offset(edgeX, botClamped),
                    strokeWidth = 2.2f
                )
                drawCircle(
                    color = InstitutionalGold,
                    radius = handleOuterR,
                    center = Offset(edgeX, handleY)
                )
                drawCircle(
                    color = ObsidianBg,
                    radius = handleInnerR,
                    center = Offset(edgeX, handleY)
                )
            }
        }
    }
}

private fun DrawScope.drawTrackingLineContent(
    signal: TradeSignal,
    liveMarketPrice: Double?,
    viewport: ChartViewport
) {
    val track = ChartCoordinateMapper.computeTrackingLineGeometry(viewport, signal, liveMarketPrice) ?: return
    val lineColor = if (track.isLiveTracking) {
        Color(0xFFD1D4DC).copy(alpha = 0.82f)
    } else {
        Color(0xFF9EA4B0).copy(alpha = 0.65f)
    }

    drawLine(
        color = lineColor,
        start = Offset(track.startX, track.startY),
        end = Offset(track.endX, track.endY),
        strokeWidth = 2.2f,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
    )
    drawCircle(
        color = lineColor,
        radius = 3.dp.toPx(),
        center = Offset(track.startX, track.startY)
    )
    drawCircle(
        color = if (track.isLiveTracking) InstitutionalGold.copy(alpha = 0.9f) else lineColor,
        radius = 3.dp.toPx(),
        center = Offset(track.endX, track.endY)
    )
}

private fun DrawScope.drawSignalAxisBadges(
    signal: TradeSignal,
    priceDecimals: Int,
    viewport: ChartViewport,
    textMeasurer: TextMeasurer
) {
    val geom = ChartCoordinateMapper.computePositionBoxGeometry(viewport, signal)
    val isSlHit = signal.status == SignalStatus.STOP_LOSS_HIT
    val isUnverifiedOrAmbiguous = signal.status == SignalStatus.AMBIGUOUS || signal.status == SignalStatus.UNVERIFIED
    val entryColor = when {
        isSlHit -> BearishRed
        isUnverifiedOrAmbiguous -> Color(0xFFFFA726)
        signal.status == SignalStatus.ENTRY_TRIGGERED -> CyanAccent
        signal.status == SignalStatus.TP1_HIT || signal.status == SignalStatus.TP2_HIT || signal.status == SignalStatus.TP3_HIT -> BullishGreen
        else -> InstitutionalGold
    }

    val levels = listOf(
        geom.yEntry to (signal.entryPrice to entryColor),
        geom.ySl to (signal.stopLoss to BearishRed),
        geom.yTp1 to (signal.tp1 to BullishGreen),
        geom.yTp2 to (signal.tp2 to BullishGreen),
        geom.yTp3 to (signal.tp3 to BullishGreen)
    )
    levels.forEach { (y, pair) ->
        if (y in -2f..(viewport.chartHeight + 2f)) {
            drawAxisPriceBadge(
                textMeasurer = textMeasurer,
                priceText = formatPrice(pair.first, priceDecimals),
                x = viewport.chartWidth + 2.dp.toPx(),
                y = y,
                bgColor = pair.second,
                textColor = ObsidianBg,
                maxChartHeight = viewport.chartHeight
            )
        }
    }
}

private fun DrawScope.drawUserDrawingContent(
    drawing: ChartDrawing,
    isSelected: Boolean,
    priceDecimals: Int,
    viewport: ChartViewport,
    textMeasurer: TextMeasurer
) {
    val color = Color(drawing.colorHex)
    val strokeW = if (isSelected) 3.2f else 2f
    val x1 = ChartCoordinateMapper.timeToX(viewport, drawing.time1Ms)
    val y1 = ChartCoordinateMapper.priceToY(viewport, drawing.price1)
    val x2 = ChartCoordinateMapper.timeToX(viewport, drawing.time2Ms)
    val y2 = ChartCoordinateMapper.priceToY(viewport, drawing.price2)
    val barStep = viewport.barStep

    when (drawing.toolType) {
        DrawingToolType.HORIZONTAL_LINE -> {
            drawLine(color, Offset(0f, y1), Offset(viewport.chartWidth, y1), strokeWidth = strokeW)
            val defaultPriceLbl = formatPrice(drawing.price1, priceDecimals)
            if (drawing.label.isNotBlank() && drawing.label != defaultPriceLbl) {
                drawTagPill(textMeasurer, drawing.label, Offset(8.dp.toPx(), y1 - 15.dp.toPx()), color)
            }
        }
        DrawingToolType.SUPPORT_RESISTANCE -> {
            val band = 8.dp.toPx()
            drawRect(color.copy(alpha = 0.16f), Offset(0f, y1 - band), Size(viewport.chartWidth, band * 2f))
            drawLine(color, Offset(0f, y1), Offset(viewport.chartWidth, y1), strokeWidth = strokeW)
            drawTagPill(textMeasurer, drawing.label.ifBlank { "S/R" }, Offset(8.dp.toPx(), y1 - 15.dp.toPx()), color)
        }
        DrawingToolType.PRICE_MARKER -> {
            drawCircle(color, radius = 5.dp.toPx(), center = Offset(x1, y1))
            drawTagPill(textMeasurer, drawing.label.ifBlank { formatPrice(drawing.price1, priceDecimals) }, Offset(x1 + 8.dp.toPx(), y1 - 8.dp.toPx()), color)
        }
        DrawingToolType.TEXT_ANNOTATION -> {
            drawCircle(color, radius = 4.dp.toPx(), center = Offset(x1, y1))
            drawTagPill(textMeasurer, drawing.label.ifBlank { "Note" }, Offset(x1 + 6.dp.toPx(), y1 - 10.dp.toPx()), color)
        }
        DrawingToolType.TREND_LINE -> {
            drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = strokeW)
        }
        DrawingToolType.RAY -> {
            val dx = x2 - x1
            val dy = y2 - y1
            val endX = if (dx >= 0f) viewport.chartWidth else 0f
            val endY = if (abs(dx) > 1f) y1 + dy * ((endX - x1) / dx) else y2
            drawLine(color, Offset(x1, y1), Offset(endX, endY), strokeWidth = strokeW)
        }
        DrawingToolType.RECTANGLE -> {
            val left = min(x1, x2)
            val top = min(y1, y2)
            val w = abs(x2 - x1).coerceAtLeast(barStep * 0.5f)
            val h = abs(y2 - y1).coerceAtLeast(4f)
            drawRect(color.copy(alpha = 0.16f), Offset(left, top), Size(w, h))
            drawRect(color, Offset(left, top), Size(w, h), style = Stroke(strokeW))
        }
        DrawingToolType.FIB_RETRACEMENT -> {
            val levels = listOf(0.0, 0.382, 0.5, 0.618, 0.705, 0.786, 1.0)
            val left = min(x1, x2)
            val right = max(x1, x2).coerceAtLeast(left + barStep * 4f)
            val diff = drawing.price2 - drawing.price1
            levels.forEach { lvl ->
                val p = drawing.price1 + diff * lvl
                val ly = ChartCoordinateMapper.priceToY(viewport, p)
                drawLine(color.copy(alpha = 0.8f), Offset(left, ly), Offset(right, ly), strokeWidth = 1.4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f)))
                drawTagPill(textMeasurer, "${String.format(Locale.US, "%.3f", lvl)} (${formatPrice(p, priceDecimals)})", Offset(left + 4f, ly - 13.dp.toPx()), color)
            }
        }
        DrawingToolType.FIB_EXTENSION -> {
            val levels = listOf(0.0, 0.618, 1.0, 1.272, 1.618, 2.0)
            val left = min(x1, x2)
            val right = max(x1, x2).coerceAtLeast(left + barStep * 4f)
            val diff = drawing.price2 - drawing.price1
            levels.forEach { lvl ->
                val p = drawing.price1 + diff * lvl
                val ly = ChartCoordinateMapper.priceToY(viewport, p)
                drawLine(color.copy(alpha = 0.8f), Offset(left, ly), Offset(right, ly), strokeWidth = 1.4f)
                drawTagPill(textMeasurer, "EXT ${String.format(Locale.US, "%.3f", lvl)}", Offset(left + 4f, ly - 13.dp.toPx()), color)
            }
        }
        DrawingToolType.LONG_POSITION, DrawingToolType.SHORT_POSITION -> {
            val left = min(x1, x2)
            val right = max(x1, x2).coerceAtLeast(left + barStep * 4f)
            val tp = drawing.price3 ?: drawing.price1
            val yTp = ChartCoordinateMapper.priceToY(viewport, tp)
            drawRect(BullishGreen.copy(alpha = 0.18f), Offset(left, min(y1, yTp)), Size(right - left, abs(y1 - yTp)))
            drawRect(BearishRed.copy(alpha = 0.18f), Offset(left, min(y1, y2)), Size(right - left, abs(y1 - y2)))
            drawLine(InstitutionalGold, Offset(left, y1), Offset(right, y1), strokeWidth = 2f)
            drawLine(BearishRed, Offset(left, y2), Offset(right, y2), strokeWidth = 2f)
            drawLine(BullishGreen, Offset(left, yTp), Offset(right, yTp), strokeWidth = 2f)
            drawTagPill(textMeasurer, if (drawing.toolType == DrawingToolType.LONG_POSITION) "LONG 1:2" else "SHORT 1:2", Offset(left + 4f, y1 - 14.dp.toPx()), color)
        }
        DrawingToolType.SELECT -> Unit
    }

    if (isSelected) {
        drawCircle(InstitutionalGold, radius = 6.dp.toPx(), center = Offset(x1, y1))
        drawCircle(ObsidianBg, radius = 3.dp.toPx(), center = Offset(x1, y1))
        if (drawing.toolType != DrawingToolType.HORIZONTAL_LINE &&
            drawing.toolType != DrawingToolType.SUPPORT_RESISTANCE &&
            drawing.toolType != DrawingToolType.PRICE_MARKER &&
            drawing.toolType != DrawingToolType.TEXT_ANNOTATION
        ) {
            drawCircle(InstitutionalGold, radius = 6.dp.toPx(), center = Offset(x2, y2))
            drawCircle(ObsidianBg, radius = 3.dp.toPx(), center = Offset(x2, y2))
        }
    }
}

private fun DrawScope.drawTagPill(
    textMeasurer: TextMeasurer,
    text: String,
    topLeft: Offset,
    color: Color
) {
    val style = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        color = color
    )
    val measured = textMeasurer.measure(text, style)
    drawRoundRect(
        color = ObsidianBg.copy(alpha = 0.85f),
        topLeft = topLeft,
        size = Size(measured.size.width + 8f, measured.size.height + 4f),
        cornerRadius = CornerRadius(4f, 4f)
    )
    drawText(
        textLayoutResult = measured,
        topLeft = Offset(topLeft.x + 4f, topLeft.y + 2f)
    )
}

private fun DrawScope.drawAxisPriceBadge(
    textMeasurer: TextMeasurer,
    priceText: String,
    x: Float,
    y: Float,
    bgColor: Color,
    textColor: Color,
    maxChartHeight: Float
) {
    val style = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = textColor
    )
    val measured = textMeasurer.measure(priceText, style)
    val padX = 5.dp.toPx()
    val padY = 2.dp.toPx()
    val boxH = measured.size.height + padY * 2
    val clampedY = (y - boxH / 2f).coerceIn(0f, (maxChartHeight - boxH).coerceAtLeast(0f))
    drawRoundRect(
        color = bgColor,
        topLeft = Offset(x, clampedY),
        size = Size(measured.size.width + padX * 2, boxH),
        cornerRadius = CornerRadius(4f, 4f)
    )
    drawText(
        textLayoutResult = measured,
        topLeft = Offset(x + padX, clampedY + padY)
    )
}

private fun distancePointToSegment(p: Offset, a: Offset, b: Offset): Float {
    val l2 = (b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)
    if (l2 == 0f) return hypot(p.x - a.x, p.y - a.y)
    val t = (((p.x - a.x) * (b.x - a.x) + (p.y - a.y) * (b.y - a.y)) / l2).coerceIn(0f, 1f)
    val projX = a.x + t * (b.x - a.x)
    val projY = a.y + t * (b.y - a.y)
    return hypot(p.x - projX, p.y - projY)
}

fun formatPrice(price: Double, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", price)
