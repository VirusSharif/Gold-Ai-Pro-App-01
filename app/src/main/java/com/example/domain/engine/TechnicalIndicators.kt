package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.FibonacciLevels
import com.example.domain.model.RsiDivergence
import com.example.domain.model.SwingPoint
import com.example.domain.model.SwingType
import com.example.domain.model.TechnicalSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object TechnicalIndicators {

    fun calculateEmaSeries(candles: List<Candle>, period: Int): List<Double?> {
        if (candles.size < period || period <= 0) return List(candles.size) { null }
        val result = MutableList<Double?>(candles.size) { null }
        val multiplier = 2.0 / (period + 1.0)
        var sum = 0.0
        for (i in 0 until period) {
            sum += candles[i].close
        }
        var ema = sum / period
        result[period - 1] = ema
        for (i in period until candles.size) {
            ema = (candles[i].close - ema) * multiplier + ema
            result[i] = ema
        }
        return result
    }

    fun calculateRsiSeries(candles: List<Candle>, period: Int = 14): List<Double?> {
        if (candles.size <= period) return List(candles.size) { null }
        val result = MutableList<Double?>(candles.size) { null }
        var avgGain = 0.0
        var avgLoss = 0.0
        for (i in 1..period) {
            val delta = candles[i].close - candles[i - 1].close
            if (delta > 0) avgGain += delta else avgLoss += abs(delta)
        }
        avgGain /= period
        avgLoss /= period
        result[period] = computeRsi(avgGain, avgLoss)

        for (i in (period + 1) until candles.size) {
            val delta = candles[i].close - candles[i - 1].close
            val gain = if (delta > 0) delta else 0.0
            val loss = if (delta < 0) abs(delta) else 0.0
            avgGain = ((avgGain * (period - 1)) + gain) / period
            avgLoss = ((avgLoss * (period - 1)) + loss) / period
            result[i] = computeRsi(avgGain, avgLoss)
        }
        return result
    }

    private fun computeRsi(avgGain: Double, avgLoss: Double): Double {
        if (avgLoss == 0.0) return if (avgGain == 0.0) 50.0 else 100.0
        val rs = avgGain / avgLoss
        return 100.0 - (100.0 / (1.0 + rs))
    }

    fun calculateAtrSeries(candles: List<Candle>, period: Int = 14): List<Double> {
        if (candles.isEmpty()) return emptyList()
        if (candles.size == 1) return listOf(max(candles[0].high - candles[0].low, 1e-8))
        val tr = DoubleArray(candles.size)
        tr[0] = candles[0].high - candles[0].low
        for (i in 1 until candles.size) {
            val cur = candles[i]
            val prevClose = candles[i - 1].close
            tr[i] = max(
                cur.high - cur.low,
                max(abs(cur.high - prevClose), abs(cur.low - prevClose))
            )
        }
        val atr = MutableList(candles.size) { tr[0] }
        val warmup = min(period, candles.size)
        var initialAtr = 0.0
        for (i in 0 until warmup) initialAtr += tr[i]
        initialAtr /= warmup
        for (i in 0 until warmup) atr[i] = max(initialAtr, 1e-8)

        var prevAtr = initialAtr
        for (i in warmup until candles.size) {
            prevAtr = ((prevAtr * (period - 1)) + tr[i]) / period
            atr[i] = max(prevAtr, 1e-8)
        }
        return atr
    }

    fun bodyToWickRatio(candle: Candle): Double {
        val totalRange = candle.high - candle.low
        if (totalRange <= 1e-9) return 0.0
        val body = abs(candle.close - candle.open)
        return (body / totalRange).coerceIn(0.0, 1.0)
    }

    fun isDisplacementCandle(candle: Candle, atr: Double): Boolean {
        if (atr <= 0.0) return false
        val body = abs(candle.close - candle.open)
        val ratio = bodyToWickRatio(candle)
        return body >= atr * 1.15 && ratio >= 0.58
    }

    fun detectRsiDivergence(
        rsiSeries: List<Double?>,
        swings: List<SwingPoint>
    ): RsiDivergence {
        val recentLows = swings.filter { it.type == SwingType.LOW }.takeLast(2)
        if (recentLows.size == 2) {
            val p1 = recentLows[0]
            val p2 = recentLows[1]
            val r1 = rsiSeries.getOrNull(p1.candleIndex)
            val r2 = rsiSeries.getOrNull(p2.candleIndex)
            if (r1 != null && r2 != null && p2.price < p1.price && r2 > r1 + 2.0 && r2 < 45.0) {
                return RsiDivergence.BULLISH_REGULAR
            }
        }

        val recentHighs = swings.filter { it.type == SwingType.HIGH }.takeLast(2)
        if (recentHighs.size == 2) {
            val p1 = recentHighs[0]
            val p2 = recentHighs[1]
            val r1 = rsiSeries.getOrNull(p1.candleIndex)
            val r2 = rsiSeries.getOrNull(p2.candleIndex)
            if (r1 != null && r2 != null && p2.price > p1.price && r2 < r1 - 2.0 && r2 > 55.0) {
                return RsiDivergence.BEARISH_REGULAR
            }
        }
        return RsiDivergence.NONE
    }

    fun computeSwingFibonacci(swings: List<SwingPoint>): FibonacciLevels? {
        val lastHigh = swings.lastOrNull { it.type == SwingType.HIGH } ?: return null
        val lastLow = swings.lastOrNull { it.type == SwingType.LOW } ?: return null
        val range = lastHigh.price - lastLow.price
        if (range <= 1e-9) return null

        val isUpswing = lastHigh.candleIndex > lastLow.candleIndex
        return if (isUpswing) {
            // Retracement downward from High back toward Low
            FibonacciLevels(
                anchorHigh = lastHigh.price,
                anchorLow = lastLow.price,
                isUpswing = true,
                level382 = lastHigh.price - range * 0.382,
                level500 = lastHigh.price - range * 0.500,
                level618 = lastHigh.price - range * 0.618,
                level705 = lastHigh.price - range * 0.705,
                level786 = lastHigh.price - range * 0.786,
                ext1272 = lastLow.price + range * 1.272,
                ext1618 = lastLow.price + range * 1.618
            )
        } else {
            // Retracement upward from Low back toward High
            FibonacciLevels(
                anchorHigh = lastHigh.price,
                anchorLow = lastLow.price,
                isUpswing = false,
                level382 = lastLow.price + range * 0.382,
                level500 = lastLow.price + range * 0.500,
                level618 = lastLow.price + range * 0.618,
                level705 = lastLow.price + range * 0.705,
                level786 = lastLow.price + range * 0.786,
                ext1272 = lastHigh.price - range * 1.272,
                ext1618 = lastHigh.price - range * 1.618
            )
        }
    }

    fun buildSnapshot(candles: List<Candle>, swings: List<SwingPoint>): TechnicalSnapshot {
        val ema9 = calculateEmaSeries(candles, 9)
        val ema20 = calculateEmaSeries(candles, 20)
        val ema50 = calculateEmaSeries(candles, 50)
        val ema200 = calculateEmaSeries(candles, 200)
        val rsi = calculateRsiSeries(candles, 14)
        val atrSeries = calculateAtrSeries(candles, 14)
        val currentAtr = atrSeries.lastOrNull() ?: 0.0
        val atrWindow = atrSeries.takeLast(20)
        val avgAtr = if (atrWindow.isNotEmpty()) atrWindow.average() else currentAtr
        val volExpansion = if (avgAtr > 0.0) currentAtr / avgAtr else 1.0

        val recentCandles = candles.takeLast(10)
        val avgBodyWick = if (recentCandles.isNotEmpty()) {
            recentCandles.map(::bodyToWickRatio).average()
        } else 0.5

        val validVolumes = candles.takeLast(21).map { it.volume }.filter { it > 0.0 }
        val volSpike = if (validVolumes.size >= 5 && (candles.lastOrNull()?.volume ?: 0.0) > 0.0) {
            val avgVol = validVolumes.dropLast(1).average()
            if (avgVol > 0.0) candles.last().volume / avgVol else null
        } else null

        return TechnicalSnapshot(
            ema9 = ema9.lastOrNull(),
            ema20 = ema20.lastOrNull(),
            ema50 = ema50.lastOrNull(),
            ema200 = ema200.lastOrNull(),
            ema9Series = ema9,
            ema20Series = ema20,
            ema50Series = ema50,
            ema200Series = ema200,
            rsi14 = rsi.lastOrNull(),
            rsiDivergence = detectRsiDivergence(rsi, swings),
            atr14 = currentAtr,
            volatilityExpansionRatio = volExpansion,
            averageBodyToWickRatio = avgBodyWick,
            volumeSpikeRatio = volSpike,
            fibonacci = computeSwingFibonacci(swings)
        )
    }
}
