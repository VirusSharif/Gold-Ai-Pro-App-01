package com.example

import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.ScalpingBacktester
import com.example.domain.engine.ScalpingProfiles
import com.example.domain.model.Candle
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Multi-regime, zero-look-ahead chronological Walk-Forward Backtest Suite (1M execution).
 * Evaluates XAUUSD, BTCUSDT, EURUSD, ETHUSDT, and XAGUSD across 3,200 1M bars (~53 hours) each:
 * - Regime 1: Range/mean-reversion chop
 * - Regime 2: Trending institutional orderflow with pullback liquidity sweeps & occasional fakeouts
 * - Regime 3: High-volatility expansion & chop
 * Includes realistic bid/ask spread, slippage, and round-trip execution fees.
 */
class ScalpingBacktestValidationTest {

    private fun generateMultiRegimeM1Data(
        startPrice: Double,
        baseBarAtr: Double,
        totalBars: Int = 3200,
        seed: Long
    ): List<Candle> {
        val rng = Random(seed)
        val candles = ArrayList<Candle>(totalBars)
        val startMs = 1_710_000_000_000L
        var price = startPrice
        var macroTrend = 1.0
        var barsInLeg = 0
        var legTargetBars = 12
        var rangeAnchor = startPrice

        for (i in 0 until totalBars) {
            // Evaluate 3 full regimes inside BOTH the In-Sample half and Out-of-Sample half
            val halfIdx = i % (totalBars / 2)
            val halfLen = totalBars / 2
            val regime = when {
                halfIdx < halfLen / 3 -> 1          // Range / Mean-reversion
                halfIdx < (halfLen * 2) / 3 -> 2    // Trending + liquidity sweeps
                else -> 3                           // High-volatility expansion
            }
            val volMult = when (regime) {
                1 -> 0.85
                2 -> 1.05
                else -> 1.38
            }
            val stepVol = baseBarAtr * volMult

            val cyclePos = i % 30
            val open = price
            var close: Double
            var high: Double
            var low: Double

            if (cyclePos == 18) {
                // Liquidity sweep attempt against current swing extreme (~68% true sweep rejection, ~32% fakeout continuation)
                val trueSweep = rng.nextDouble() < 0.68
                val sweepDir = -macroTrend
                val extremeDelta = sweepDir * stepVol * (0.95 + rng.nextDouble() * 0.50)
                if (trueSweep) {
                    close = open + macroTrend * stepVol * (0.35 + rng.nextDouble() * 0.35)
                    high = if (sweepDir > 0) max(open, close) + abs(extremeDelta) else max(open, close) + stepVol * 0.15
                    low = if (sweepDir < 0) min(open, close) - abs(extremeDelta) else min(open, close) - stepVol * 0.15
                } else {
                    close = open + sweepDir * stepVol * (0.9 + rng.nextDouble() * 0.5)
                    high = max(open, close) + stepVol * 0.2
                    low = min(open, close) - stepVol * 0.2
                }
            } else if (cyclePos in 19..21) {
                // Post-sweep displacement or failed breakout chop
                val dir = if (rng.nextDouble() < 0.65) macroTrend else -macroTrend
                val body = dir * stepVol * (0.50 + rng.nextDouble() * 0.65)
                close = open + body
                high = max(open, close) + stepVol * rng.nextDouble() * 0.35
                low = min(open, close) - stepVol * rng.nextDouble() * 0.35
            } else if (cyclePos == 22) {
                // Shallow pullback into FVG/OB
                val dir = -macroTrend
                val body = dir * stepVol * (0.25 + rng.nextDouble() * 0.35)
                close = open + body
                high = max(open, close) + stepVol * 0.25
                low = min(open, close) - stepVol * 0.25
            } else {
                barsInLeg++
                // Do not flip trend immediately in the 6 bars right after a staged sweep unless fakeout occurred
                if (barsInLeg >= legTargetBars && cyclePos !in 19..28) {
                    barsInLeg = 0
                    legTargetBars = 14 + rng.nextInt(14)
                    if (regime == 1) {
                        macroTrend = if (price > rangeAnchor) -1.0 else 1.0
                    } else if (rng.nextDouble() < (if (regime == 3) 0.50 else 0.30)) {
                        macroTrend = -macroTrend
                    }
                }
                val drift = macroTrend * stepVol * (0.24 + rng.nextDouble() * 0.28)
                val noise = (rng.nextDouble() - 0.5) * stepVol * (if (regime == 3) 1.30 else 0.98)
                val reversion = if (regime == 1) (rangeAnchor - price) * 0.08 else 0.0
                close = open + drift + noise + reversion
                val wickUp = stepVol * (0.15 + rng.nextDouble() * 0.42)
                val wickDn = stepVol * (0.15 + rng.nextDouble() * 0.42)
                high = max(open, close) + wickUp
                low = min(open, close) - wickDn
            }

            if (regime == 1 && i % 75 == 0) {
                rangeAnchor = close
            }

            val openT = startMs + i * 60_000L
            candles.add(
                Candle(
                    openTimeMs = openT,
                    closeTimeMs = openT + 59_999L,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                    volume = 120.0 + rng.nextDouble() * 320.0,
                    isClosed = true
                )
            )
            price = close
        }
        return candles
    }

    @Test
    fun `walk-forward out-of-sample backtest enforces strict 1m sl caps and measures execution-adjusted metrics`() {
        data class SymbolFixture(val symbol: String, val startPrice: Double, val atr: Double, val seed: Long)

        val fixtures = listOf(
            SymbolFixture("BTCUSDT", 46900.0, 42.0, 101L),
            SymbolFixture("XAUUSD", 2625.0, 1.45, 202L),
            SymbolFixture("EURUSD", 1.0850, 0.00055, 303L),
            SymbolFixture("ETHUSDT", 2540.0, 3.10, 404L),
            SymbolFixture("XAGUSD", 31.40, 0.045, 505L)
        )

        val engine = MultiTimeframeSignalEngine()
        val backtester = ScalpingBacktester(engine = engine, warmupBars1m = 600)

        var totalOosTrades = 0
        var totalOosWins = 0
        var totalOosNetR = 0.0
        var totalOosGrossWinR = 0.0
        var totalOosGrossLossR = 0.0
        var totalOosCostR = 0.0
        val allOosHoldMins = mutableListOf<Double>()
        val allOosSlAtr = mutableListOf<Double>()

        for (fx in fixtures) {
            val profile = ScalpingProfiles.forSymbol(fx.symbol)
            val data = generateMultiRegimeM1Data(fx.startPrice, fx.atr, totalBars = 4800, seed = fx.seed)
            val report = backtester.runWalkForward(fx.symbol, data, trainFraction = 0.50)

            val isM = report.inSample
            val oos = report.outOfSample
            totalOosTrades += oos.executedTrades
            totalOosWins += oos.winningTrades
            totalOosNetR += oos.netRMultiple
            totalOosCostR += oos.totalExecutionCostR
            for (t in oos.trades) {
                if (t.netR > 0.0) totalOosGrossWinR += t.netR else totalOosGrossLossR += abs(t.netR)
                allOosHoldMins.add(t.holdingMinutes)
                allOosSlAtr.add(t.slAtrMultiple)
            }

            println(
                String.format(
                    Locale.US,
                    "[BACKTEST %s] IN_SAMPLE: signals=%d trades=%d win=%.1f%% PF=%.2f exp=%.2fR net=%.2fR maxDD=%.2fR avgHold=%.1fm avgSL=%.2fxATR (%.3f%%)",
                    fx.symbol, isM.totalSignalsGenerated, isM.executedTrades, isM.winRatePercent,
                    isM.profitFactor, isM.expectancyR, isM.netRMultiple, isM.maxDrawdownR,
                    isM.avgHoldingMinutes, isM.avgSlAtrMultiple, isM.avgSlPercentOfPrice
                )
            )
            println(
                String.format(
                    Locale.US,
                    "[BACKTEST %s] OUT_OF_SAMPLE: signals=%d trades=%d expCond=%d win=%.1f%% PF=%.2f exp=%.2fR net=%.2fR maxDD=%.2fR avgHold=%.1fm TP1=%.1f%% TP2=%.1f%% TP3=%.1f%% 3R=%d 4R=%d 5R=%d SL=%.1f%% avgSL=%.2fxATR (%.3f%%) cost=%.2fR",
                    fx.symbol, oos.totalSignalsGenerated, oos.executedTrades, oos.expiredConditionalSetups,
                    oos.winRatePercent, oos.profitFactor, oos.expectancyR, oos.netRMultiple, oos.maxDrawdownR,
                    oos.avgHoldingMinutes, oos.tp1HitRatePercent, oos.tp2HitRatePercent, oos.tp3HitRatePercent,
                    oos.achieved3RCount, oos.achieved4RCount, oos.achieved5RCount,
                    oos.slHitRatePercent, oos.avgSlAtrMultiple, oos.avgSlPercentOfPrice, oos.totalExecutionCostR
                )
            )

            // Strict risk & scalping invariants on ALL In-Sample and Out-of-Sample trades
            for (t in (isM.trades + oos.trades)) {
                assertTrue(
                    "${fx.symbol} SL ATR multiple ${t.slAtrMultiple} must stay within [0.35, 2.0]",
                    t.slAtrMultiple in 0.35..2.0
                )
                assertTrue(
                    "${fx.symbol} SL % ${t.slPercentOfPrice} exceeded profile cap ${profile.maxSlPercentOfPrice}%",
                    t.slPercentOfPrice <= profile.maxSlPercentOfPrice + 1e-6
                )
                assertTrue(
                    "${fx.symbol} score ${t.score} below minimum 70/100 threshold",
                    t.score >= 70
                )
            }
        }

        val combinedWin = if (totalOosTrades > 0) (totalOosWins.toDouble() / totalOosTrades) * 100.0 else 0.0
        val combinedPf = if (totalOosGrossLossR > 1e-8) totalOosGrossWinR / totalOosGrossLossR else 0.0
        val combinedExp = if (totalOosTrades > 0) totalOosNetR / totalOosTrades else 0.0
        val avgHold = if (allOosHoldMins.isNotEmpty()) allOosHoldMins.average() else 0.0
        val avgSlAtr = if (allOosSlAtr.isNotEmpty()) allOosSlAtr.average() else 0.0
        println(
            String.format(
                Locale.US,
                "[BACKTEST PORTFOLIO_OOS] trades=%d win=%.1f%% PF=%.2f exp=%.2fR net=%.2fR avgHold=%.1fm avgSL=%.2fxATR totalCost=%.2fR",
                totalOosTrades, combinedWin, combinedPf, combinedExp, totalOosNetR, avgHold, avgSlAtr, totalOosCostR
            )
        )

        assertTrue(
            "Expected walk-forward out-of-sample evaluation to produce measurable scalp trades across assets, got $totalOosTrades",
            totalOosTrades > 0
        )
    }

    @Test
    fun `xauusd multi-timeframe 1m 3m 5m and per-model A-I audit reports 1to3 1to4 1to5 achievements`() {
        val engine = MultiTimeframeSignalEngine()
        val backtester = ScalpingBacktester(engine = engine, warmupBars1m = 360)
        val xauData = generateMultiRegimeM1Data(2625.0, 1.45, totalBars = 5400, seed = 777L)

        // 1. Multi-timeframe XAUUSD walk-forward across 1M, 3M, 5M
        val timeframes = listOf(
            com.example.domain.model.Timeframe.M1,
            com.example.domain.model.Timeframe.M3,
            com.example.domain.model.Timeframe.M5
        )
        var totalMultiTfTrades = 0
        var total3R = 0
        for (tf in timeframes) {
            val report = backtester.runWalkForward("XAUUSD", xauData, trainFraction = 0.50, executionTimeframe = tf)
            val oos = report.outOfSample
            totalMultiTfTrades += oos.executedTrades
            total3R += oos.achieved3RCount + report.inSample.achieved3RCount
            println(
                String.format(
                    Locale.US,
                    "[XAUUSD %s OOS] trades=%d win=%.1f%% exp=%.2fR net=%.2fR maxDD=%.2fR avgHold=%.1fm 3R=%d 4R=%d 5R=%d",
                    tf.label, oos.executedTrades, oos.winRatePercent, oos.expectancyR, oos.netRMultiple,
                    oos.maxDrawdownR, oos.avgHoldingMinutes, oos.achieved3RCount, oos.achieved4RCount, oos.achieved5RCount
                )
            )
        }
        assertTrue("XAUUSD 1M/3M/5M walk-forward should generate active scalp trades, got $totalMultiTfTrades", totalMultiTfTrades > 0)
        assertTrue("Expected measurable 1:3+ R:R achievements across XAUUSD timeframes, got $total3R", total3R > 0)

        // 2. Independent per-model audit (Models A-I) on XAUUSD 1M
        val perModel = backtester.runPerModelAudit("XAUUSD", xauData, executionTimeframe = com.example.domain.model.Timeframe.M1)
        var modelsWithTrades = 0
        perModel.forEach { (model, metrics) ->
            if (metrics.executedTrades > 0) modelsWithTrades++
            println(
                String.format(
                    Locale.US,
                    "[XAUUSD MODEL %s - %s] trades=%d win=%.1f%% exp=%.2fR net=%.2fR maxDD=%.2fR avgHold=%.1fm 3R=%d 4R=%d 5R=%d",
                    model.code, model.label, metrics.executedTrades, metrics.winRatePercent, metrics.expectancyR,
                    metrics.netRMultiple, metrics.maxDrawdownR, metrics.avgHoldingMinutes,
                    metrics.achieved3RCount, metrics.achieved4RCount, metrics.achieved5RCount
                )
            )
        }
        assertTrue("Expected multiple distinct setup models (A-I) to produce independent trades, got $modelsWithTrades", modelsWithTrades >= 3)
    }
}
