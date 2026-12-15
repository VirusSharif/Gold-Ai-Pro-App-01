package com.example.ui.chart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.example.domain.model.Candle
import com.example.domain.model.PaperScreenshotEventType
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeScreenshotRecord
import com.example.domain.model.TradeSignal
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Renders an authentic dark-terminal financial chart snapshot (candlesticks, active position box,
 * Entry/SL/TP1/TP2/TP3 lines, price axis, dashed live tracking line, Trade ID, and event badge)
 * directly to internal app storage (`filesDir/paper_screenshots`) with zero storage permissions required.
 */
object ChartScreenshotRenderer {

    private const val WIDTH_PX = 1200
    private const val HEIGHT_PX = 720
    private const val HEADER_H = 68f
    private const val RIGHT_AXIS_W = 132f
    private const val BOTTOM_AXIS_H = 44f

    private const val COLOR_BG = 0xFF080A0E.toInt()
    private const val COLOR_SURFACE = 0xFF10141C.toInt()
    private const val COLOR_ELEVATED = 0xFF171C26.toInt()
    private const val COLOR_BORDER = 0xFF242C3B.toInt()
    private const val COLOR_GREEN = 0xFF00C878.toInt()
    private const val COLOR_GREEN_FILL = 0x2900C878
    private const val COLOR_RED = 0xFFFF4560.toInt()
    private const val COLOR_RED_FILL = 0x2BFF4560
    private const val COLOR_GOLD = 0xFFF0B90B.toInt()
    private const val COLOR_TEXT_PRIMARY = 0xFFEAECEF.toInt()
    private const val COLOR_TEXT_SECONDARY = 0xFF848E9C.toInt()

    fun captureTradeEventScreenshot(
        context: Context,
        tradeId: String,
        signal: TradeSignal,
        eventType: PaperScreenshotEventType,
        eventPrice: Double,
        eventTimestampMs: Long,
        candles: List<Candle>,
        timeframe: Timeframe = signal.executionTimeframe
    ): TradeScreenshotRecord? {
        return try {
            val dir = File(context.filesDir, "paper_screenshots")
            if (!dir.exists()) dir.mkdirs()

            val safeTrade = tradeId.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val file = File(dir, "${safeTrade}_${eventType.name}.png")
            val bmp = renderBitmap(
                tradeId = tradeId,
                signal = signal,
                eventType = eventType,
                eventPrice = eventPrice,
                eventTimestampMs = eventTimestampMs,
                candles = candles,
                timeframe = timeframe
            )
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
            bmp.recycle()

            val dec = SupportedMarkets.find(signal.symbol).priceDecimals
            TradeScreenshotRecord(
                eventType = eventType,
                filePath = file.absolutePath,
                timestampMs = eventTimestampMs,
                price = eventPrice,
                caption = "${eventType.badgeText} @ ${formatPrice(eventPrice, dec)}"
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun renderBitmap(
        tradeId: String,
        signal: TradeSignal,
        eventType: PaperScreenshotEventType,
        eventPrice: Double,
        eventTimestampMs: Long,
        candles: List<Candle>,
        timeframe: Timeframe
    ): Bitmap {
        val bmp = Bitmap.createBitmap(WIDTH_PX, HEIGHT_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(COLOR_BG)

        val decimals = SupportedMarkets.find(signal.symbol).priceDecimals
        val displayCandles = candles.takeLast(80).ifEmpty {
            listOf(
                Candle(
                    openTimeMs = (signal.anchorTimeMs - timeframe.intervalMs),
                    closeTimeMs = signal.anchorTimeMs - 1L,
                    open = signal.entryPrice,
                    high = max(signal.entryPrice, signal.tp1),
                    low = min(signal.entryPrice, signal.stopLoss),
                    close = signal.entryPrice,
                    volume = 1.0,
                    isClosed = true
                ),
                Candle(
                    openTimeMs = signal.anchorTimeMs,
                    closeTimeMs = eventTimestampMs,
                    open = signal.entryPrice,
                    high = max(signal.entryPrice, max(eventPrice, signal.tp1)),
                    low = min(signal.entryPrice, min(eventPrice, signal.stopLoss)),
                    close = eventPrice,
                    volume = 1.0,
                    isClosed = true
                )
            )
        }

        val chartLeft = 16f
        val chartTop = HEADER_H + 8f
        val chartWidth = WIDTH_PX - chartLeft - RIGHT_AXIS_W
        val chartHeight = HEIGHT_PX - chartTop - BOTTOM_AXIS_H

        // Include full signal SL..TP3 levels + visible bars in vertical range so position box never clips
        val barHigh = displayCandles.maxOf { it.high }
        val barLow = displayCandles.minOf { it.low }
        val sigHigh = maxOf(signal.entryPrice, signal.stopLoss, signal.tp1, signal.tp2, signal.tp3, eventPrice)
        val sigLow = minOf(signal.entryPrice, signal.stopLoss, signal.tp1, signal.tp2, signal.tp3, eventPrice)
        val rawMax = max(barHigh, sigHigh)
        val rawMin = min(barLow, sigLow)
        val span = (rawMax - rawMin).coerceAtLeast(abs(signal.entryPrice) * 0.0008).coerceAtLeast(1e-6)
        val minPrice = rawMin - span * 0.14
        val maxPrice = rawMax + span * 0.14

        val futureBars = 18f
        val visibleBars = (displayCandles.size + futureBars).coerceAtLeast(32f)
        val viewport = ChartViewport(
            candles = displayCandles,
            startBar = (displayCandles.size.toFloat() + futureBars) - visibleBars,
            visibleBars = visibleBars,
            minPrice = minPrice,
            maxPrice = maxPrice,
            chartWidth = chartWidth,
            chartHeight = chartHeight,
            intervalMs = timeframe.intervalMs
        )

        fun mapX(worldX: Float): Float = chartLeft + worldX
        fun mapY(worldY: Float): Float = chartTop + worldY

        // Grid lines + right price axis labels
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            strokeWidth = 1f
        }
        val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 20f
            typeface = Typeface.MONOSPACE
        }
        for (i in 0..5) {
            val frac = i / 5f
            val y = chartTop + chartHeight * frac
            canvas.drawLine(chartLeft, y, chartLeft + chartWidth, y, gridPaint)
            val p = maxPrice - (maxPrice - minPrice) * frac
            canvas.drawText(formatPrice(p, decimals), chartLeft + chartWidth + 10f, y + 7f, axisLabelPaint)
        }

        // Right axis divider & bottom time axis
        canvas.drawLine(chartLeft + chartWidth, chartTop, chartLeft + chartWidth, chartTop + chartHeight, gridPaint)
        canvas.drawLine(chartLeft, chartTop + chartHeight, chartLeft + chartWidth, chartTop + chartHeight, gridPaint)

        val timeFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val step = max(1, displayCandles.size / 6)
        for (idx in displayCandles.indices step step) {
            val cx = mapX(ChartCoordinateMapper.candleCenterX(viewport, idx))
            if (cx in chartLeft..(chartLeft + chartWidth - 20f)) {
                canvas.drawText(timeFmt.format(Date(displayCandles[idx].openTimeMs)), cx - 22f, chartTop + chartHeight + 28f, axisLabelPaint)
            }
        }

        // Position box zones (Entry <-> TP3 green, Entry <-> SL red)
        val geom = ChartCoordinateMapper.computePositionBoxGeometry(viewport, signal)
        val boxStartX = mapX(geom.startX).coerceIn(chartLeft, chartLeft + chartWidth - 60f)
        val boxEndX = mapX(geom.endX).coerceIn(boxStartX + 90f, chartLeft + chartWidth)

        val profitPaint = Paint().apply { color = COLOR_GREEN_FILL; style = Paint.Style.FILL }
        val riskPaint = Paint().apply { color = COLOR_RED_FILL; style = Paint.Style.FILL }
        if (geom.profitBottom > geom.profitTop) {
            canvas.drawRect(boxStartX, mapY(geom.profitTop), boxEndX, mapY(geom.profitBottom), profitPaint)
        }
        if (geom.riskBottom > geom.riskTop) {
            canvas.drawRect(boxStartX, mapY(geom.riskTop), boxEndX, mapY(geom.riskBottom), riskPaint)
        }

        // Candlesticks
        val candleW = max(3f, viewport.barStep * 0.62f)
        val wickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        displayCandles.forEachIndexed { idx, c ->
            val cx = mapX(ChartCoordinateMapper.candleCenterX(viewport, idx))
            if (cx < chartLeft || cx > chartLeft + chartWidth) return@forEachIndexed
            val isBull = c.close >= c.open
            val col = if (isBull) COLOR_GREEN else COLOR_RED
            wickPaint.color = col
            bodyPaint.color = col
            val yH = mapY(ChartCoordinateMapper.priceToY(viewport, c.high))
            val yL = mapY(ChartCoordinateMapper.priceToY(viewport, c.low))
            val yO = mapY(ChartCoordinateMapper.priceToY(viewport, c.open))
            val yC = mapY(ChartCoordinateMapper.priceToY(viewport, c.close))
            canvas.drawLine(cx, yH, cx, yL, wickPaint)
            val top = min(yO, yC)
            val bot = max(yO, yC).coerceAtLeast(top + 2f)
            canvas.drawRect(cx - candleW / 2f, top, cx + candleW / 2f, bot, bodyPaint)
        }

        // Position box level lines + right axis badges
        fun drawSignalLevel(price: Double, tag: String, color: Int) {
            val wy = ChartCoordinateMapper.priceToY(viewport, price)
            val sy = mapY(wy).coerceIn(chartTop + 12f, chartTop + chartHeight - 12f)
            val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                strokeWidth = 2.5f
            }
            canvas.drawLine(boxStartX, sy, boxEndX, sy, lineP)

            // Tag pill on left of box
            val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = 18f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            val pillW = tagPaint.measureText(tag) + 14f
            val pillBg = Paint().apply { this.color = 0xE6080A0E.toInt() }
            val pillRect = RectF(boxStartX + 6f, sy - 24f, boxStartX + 6f + pillW, sy - 2f)
            canvas.drawRoundRect(pillRect, 5f, 5f, pillBg)
            canvas.drawText(tag, boxStartX + 13f, sy - 7f, tagPaint)

            // Right axis price badge
            val badgeBg = Paint().apply { this.color = color }
            val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = COLOR_BG
                textSize = 18f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            val priceStr = formatPrice(price, decimals)
            val badgeRect = RectF(chartLeft + chartWidth + 4f, sy - 13f, WIDTH_PX - 6f, sy + 13f)
            canvas.drawRoundRect(badgeRect, 5f, 5f, badgeBg)
            canvas.drawText(priceStr, chartLeft + chartWidth + 10f, sy + 6f, badgeTextPaint)
        }

        val entryCol = when (eventType) {
            PaperScreenshotEventType.SL_HIT -> COLOR_RED
            PaperScreenshotEventType.TP1_HIT, PaperScreenshotEventType.TP2_HIT, PaperScreenshotEventType.TP3_HIT -> COLOR_GREEN
            PaperScreenshotEventType.ENTRY -> COLOR_GOLD
        }
        drawSignalLevel(signal.entryPrice, "ENTRY", entryCol)
        drawSignalLevel(signal.stopLoss, if (eventType == PaperScreenshotEventType.SL_HIT || signal.status == SignalStatus.STOP_LOSS_HIT) "SL HIT" else "SL", COLOR_RED)
        drawSignalLevel(signal.tp1, if (signal.tp1Hit || eventType == PaperScreenshotEventType.TP1_HIT) "TP1 ✓" else "TP1", COLOR_GREEN)
        drawSignalLevel(signal.tp2, if (signal.tp2Hit || eventType == PaperScreenshotEventType.TP2_HIT) "TP2 ✓" else "TP2", COLOR_GREEN)
        drawSignalLevel(signal.tp3, if (signal.tp3Hit || eventType == PaperScreenshotEventType.TP3_HIT) "TP3 ✓" else "TP3", COLOR_GREEN)

        // Dashed movement line from entry anchor to exact event point
        val entryAnchorMs = signal.entryActivatedAtMs ?: signal.anchorTimeMs
        val entryX = mapX(ChartCoordinateMapper.timeToX(viewport, entryAnchorMs)).coerceIn(chartLeft, chartLeft + chartWidth)
        val entryY = mapY(ChartCoordinateMapper.priceToY(viewport, signal.actualEntryPrice ?: signal.entryPrice))
        val evtX = mapX(ChartCoordinateMapper.timeToX(viewport, eventTimestampMs)).coerceIn(entryX, chartLeft + chartWidth)
        val evtY = mapY(ChartCoordinateMapper.priceToY(viewport, eventPrice))

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFD1D4DC.toInt()
            strokeWidth = 3f
            pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
        }
        canvas.drawLine(entryX, entryY, evtX, evtY, trackPaint)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = entryCol }
        canvas.drawCircle(entryX, entryY, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_GOLD })
        canvas.drawCircle(evtX, evtY, 8f, dotPaint)

        // Top HUD Header Banner
        canvas.drawRect(0f, 0f, WIDTH_PX.toFloat(), HEADER_H, Paint().apply { color = COLOR_SURFACE })
        canvas.drawLine(0f, HEADER_H, WIDTH_PX.toFloat(), HEADER_H, gridPaint)

        val dirCol = if (signal.direction == SignalDirection.BUY) COLOR_GREEN else COLOR_RED
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_PRIMARY
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText("${signal.symbol} • ${signal.direction.label} • ${timeframe.label}", 20f, 30f, titlePaint)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_SECONDARY
            textSize = 18f
            typeface = Typeface.MONOSPACE
        }
        val fullUtcFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        canvas.drawText(
            "Trade: $tradeId  |  Price: ${formatPrice(eventPrice, decimals)}  |  ${fullUtcFmt.format(Date(eventTimestampMs))}",
            20f,
            55f,
            subPaint
        )

        // Event badge on right of header
        val eventBadgeCol = when (eventType) {
            PaperScreenshotEventType.ENTRY -> COLOR_GOLD
            PaperScreenshotEventType.SL_HIT -> COLOR_RED
            else -> COLOR_GREEN
        }
        val badgeText = eventType.badgeText
        val badgeTextP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BG
            textSize = 21f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bw = badgeTextP.measureText(badgeText) + 32f
        val evtRect = RectF(WIDTH_PX - bw - 20f, 14f, WIDTH_PX - 20f, HEADER_H - 14f)
        canvas.drawRoundRect(evtRect, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = eventBadgeCol })
        canvas.drawText(badgeText, evtRect.left + 16f, evtRect.centerY() + 7f, badgeTextP)

        // Subtle direction strip on left header edge
        canvas.drawRect(0f, 0f, 6f, HEADER_H, Paint().apply { color = dirCol })

        return bmp
    }
}
