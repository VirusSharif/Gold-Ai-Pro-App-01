package com.example.data.local

import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.ForecastEvidenceSnapshot
import com.example.domain.model.ForecastRecordStatus
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquidityTargetPrediction
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketForecast
import com.example.domain.model.MarketRegime
import com.example.domain.model.MathematicalMarketMetrics
import com.example.domain.model.PredictedBehaviorType
import com.example.domain.model.ReversalZonePrediction
import com.example.domain.model.SignalDirection
import com.example.domain.model.StructureBreakType
import com.example.domain.model.Timeframe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

class ForecastRepository(
    private val forecastDao: ForecastDao
) {
    fun observeRecentForecasts(symbol: String, limit: Int = 25): Flow<List<MarketForecast>> =
        forecastDao.observeRecentForSymbol(symbol, limit).map { rows ->
            rows.mapNotNull { it.toDomainOrNull() }
        }

    suspend fun getRecentForecastsOnce(symbol: String, limit: Int = 25): List<MarketForecast> =
        forecastDao.getRecentForSymbolOnce(symbol, limit).mapNotNull { it.toDomainOrNull() }

    suspend fun saveForecast(forecast: MarketForecast) {
        forecastDao.upsertForecast(forecast.toEntity())
    }

    suspend fun saveForecasts(forecasts: List<MarketForecast>) {
        if (forecasts.isEmpty()) return
        forecastDao.upsertAll(forecasts.map { it.toEntity() })
    }

    private fun MarketForecast.toEntity(): ForecastEntity {
        val payload = JSONObject().apply {
            put("confidenceReason", confidenceReason)
            put("expectedMoveMinPoints", expectedMoveMinPoints)
            put("expectedMoveMaxPoints", expectedMoveMaxPoints)
            put("expectedMoveAtr", expectedMoveAtr)
            put("tp2Prob", tp2Prob)
            put("tp3Prob", tp3Prob)
            putOpt("plannedEntry", plannedEntry)
            putOpt("structuralInvalidationLevel", structuralInvalidationLevel)
            putOpt("plannedStopLoss", plannedStopLoss)
            putOpt("riskRewardTp1", riskRewardTp1)
            putOpt("riskRewardTp2", riskRewardTp2)
            putOpt("riskRewardTp3", riskRewardTp3)
            put("expectedTimeHorizonLabel", expectedTimeHorizonLabel)
            put("expectedHorizonMinMinutes", expectedHorizonMinMinutes)
            put("expectedHorizonMaxMinutes", expectedHorizonMaxMinutes)
            put("invalidationCondition", invalidationCondition)
            put("detailedExplanation", detailedExplanation)
            putOpt("target1ReachedAtMs", target1ReachedAtMs)
            putOpt("target2ReachedAtMs", target2ReachedAtMs)
            putOpt("target3ReachedAtMs", target3ReachedAtMs)
            putOpt("invalidatedAtMs", invalidatedAtMs)
            put("multiTimeframeNotes", JSONArray(multiTimeframeNotes))
            mostProbableTarget?.let { put("mostProbableTarget", targetToJson(it)) }
            put("alternativeTargets", JSONArray().apply {
                alternativeTargets.forEach { put(targetToJson(it)) }
            })
            reversalZone?.let { rz ->
                put("reversalZone", JSONObject().apply {
                    put("zoneLow", rz.zoneLow)
                    put("zoneHigh", rz.zoneHigh)
                    put("centerPrice", rz.centerPrice)
                    put("opposingDirection", rz.opposingDirection.name)
                    put("strengthScore", rz.strengthScore)
                    put("drivers", JSONArray(rz.drivers))
                    put("isDevelopingReversal", rz.isDevelopingReversal)
                    put("developingNote", rz.developingNote)
                })
            }
            put("mathMetrics", JSONObject().apply {
                put("atr1m", mathMetrics.atr1m)
                put("atr5m", mathMetrics.atr5m)
                put("atr15m", mathMetrics.atr15m)
                put("volatilityAdjustedExpectedMovePoints", mathMetrics.volatilityAdjustedExpectedMovePoints)
                put("returnDistributionMean", mathMetrics.returnDistributionMean)
                put("returnDistributionStdDev", mathMetrics.returnDistributionStdDev)
                put("returnSkewness", mathMetrics.returnSkewness)
                put("velocityPerBar", mathMetrics.velocityPerBar)
                put("accelerationPerBar", mathMetrics.accelerationPerBar)
                put("trendStrengthScore", mathMetrics.trendStrengthScore)
                put("regressionSlopeAtr", mathMetrics.regressionSlopeAtr)
                put("regressionR2", mathMetrics.regressionR2)
                put("marketRegime", mathMetrics.marketRegime.name)
                put("historicalSimilaritySamples", mathMetrics.historicalSimilaritySamples)
                put("historicalMatchedDirectionRate", mathMetrics.historicalMatchedDirectionRate)
                put("historicalMatchedTargetHitRate", mathMetrics.historicalMatchedTargetHitRate)
                put("expectedValueR", mathMetrics.expectedValueR)
            })
            put("evidenceSnapshot", JSONObject().apply {
                putOpt("lastSweepTimeMs", evidenceSnapshot.lastSweepTimeMs)
                putOpt("lastSweepSide", evidenceSnapshot.lastSweepSide?.name)
                putOpt("lastBreakTimeMs", evidenceSnapshot.lastBreakTimeMs)
                putOpt("lastBreakType", evidenceSnapshot.lastBreakType?.name)
                put("atrAtForecast", evidenceSnapshot.atrAtForecast)
                put("volatilityRatioAtForecast", evidenceSnapshot.volatilityRatioAtForecast)
                put("liquidityPoolCount", evidenceSnapshot.liquidityPoolCount)
                put("directionMarginProb", evidenceSnapshot.directionMarginProb)
            })
        }

        return ForecastEntity(
            id = id,
            symbol = symbol,
            executionTimeframe = executionTimeframe.code,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            revisionNumber = revisionNumber,
            previousForecastId = previousForecastId,
            revisionReason = revisionReason,
            status = status.name,
            currentPrice = currentPrice,
            predictedDirection = predictedDirection.name,
            predictedBehavior = predictedBehavior.name,
            confidenceLevel = confidenceLevel.name,
            expectedMovePoints = expectedMovePoints,
            target1 = target1,
            target2 = target2,
            target3 = target3,
            bullishProb = bullishContinuationProb,
            bearishProb = bearishContinuationProb,
            reversalProb = reversalProb,
            tp1Prob = tp1Prob,
            slBeforeTpProb = slBeforeTpProb,
            payloadJson = payload.toString()
        )
    }

    private fun ForecastEntity.toDomainOrNull(): MarketForecast? {
        return try {
            val obj = JSONObject(payloadJson)
            val mtfArr = obj.optJSONArray("multiTimeframeNotes")
            val mtfNotes = buildList {
                if (mtfArr != null) {
                    for (i in 0 until mtfArr.length()) add(mtfArr.getString(i))
                }
            }
            val primaryTarget = obj.optJSONObject("mostProbableTarget")?.let { jsonToTarget(it) }
            val altArr = obj.optJSONArray("alternativeTargets")
            val altTargets = buildList {
                if (altArr != null) {
                    for (i in 0 until altArr.length()) {
                        jsonToTarget(altArr.getJSONObject(i))?.let { add(it) }
                    }
                }
            }
            val rzObj = obj.optJSONObject("reversalZone")
            val reversalZone = rzObj?.let {
                val driversArr = it.optJSONArray("drivers")
                val drivers = buildList {
                    if (driversArr != null) {
                        for (i in 0 until driversArr.length()) add(driversArr.getString(i))
                    }
                }
                ReversalZonePrediction(
                    zoneLow = it.getDouble("zoneLow"),
                    zoneHigh = it.getDouble("zoneHigh"),
                    centerPrice = it.getDouble("centerPrice"),
                    opposingDirection = SignalDirection.valueOf(it.getString("opposingDirection")),
                    strengthScore = it.getInt("strengthScore"),
                    drivers = drivers,
                    isDevelopingReversal = it.optBoolean("isDevelopingReversal", false),
                    developingNote = it.optString("developingNote", "")
                )
            }
            val mathObj = obj.getJSONObject("mathMetrics")
            val mathMetrics = MathematicalMarketMetrics(
                atr1m = mathObj.getDouble("atr1m"),
                atr5m = mathObj.getDouble("atr5m"),
                atr15m = mathObj.getDouble("atr15m"),
                volatilityAdjustedExpectedMovePoints = mathObj.getDouble("volatilityAdjustedExpectedMovePoints"),
                returnDistributionMean = mathObj.getDouble("returnDistributionMean"),
                returnDistributionStdDev = mathObj.getDouble("returnDistributionStdDev"),
                returnSkewness = mathObj.getDouble("returnSkewness"),
                velocityPerBar = mathObj.getDouble("velocityPerBar"),
                accelerationPerBar = mathObj.getDouble("accelerationPerBar"),
                trendStrengthScore = mathObj.getDouble("trendStrengthScore"),
                regressionSlopeAtr = mathObj.getDouble("regressionSlopeAtr"),
                regressionR2 = mathObj.getDouble("regressionR2"),
                marketRegime = MarketRegime.valueOf(mathObj.getString("marketRegime")),
                historicalSimilaritySamples = mathObj.getInt("historicalSimilaritySamples"),
                historicalMatchedDirectionRate = mathObj.getDouble("historicalMatchedDirectionRate"),
                historicalMatchedTargetHitRate = mathObj.getDouble("historicalMatchedTargetHitRate"),
                expectedValueR = mathObj.getDouble("expectedValueR")
            )
            val evObj = obj.getJSONObject("evidenceSnapshot")
            val evidence = ForecastEvidenceSnapshot(
                lastSweepTimeMs = if (evObj.has("lastSweepTimeMs") && !evObj.isNull("lastSweepTimeMs")) evObj.getLong("lastSweepTimeMs") else null,
                lastSweepSide = if (evObj.has("lastSweepSide") && !evObj.isNull("lastSweepSide")) LiquiditySide.valueOf(evObj.getString("lastSweepSide")) else null,
                lastBreakTimeMs = if (evObj.has("lastBreakTimeMs") && !evObj.isNull("lastBreakTimeMs")) evObj.getLong("lastBreakTimeMs") else null,
                lastBreakType = if (evObj.has("lastBreakType") && !evObj.isNull("lastBreakType")) StructureBreakType.valueOf(evObj.getString("lastBreakType")) else null,
                atrAtForecast = evObj.getDouble("atrAtForecast"),
                volatilityRatioAtForecast = evObj.getDouble("volatilityRatioAtForecast"),
                liquidityPoolCount = evObj.getInt("liquidityPoolCount"),
                directionMarginProb = evObj.getDouble("directionMarginProb")
            )

            MarketForecast(
                id = id,
                symbol = symbol,
                executionTimeframe = Timeframe.fromCode(executionTimeframe),
                createdAtMs = createdAtMs,
                updatedAtMs = updatedAtMs,
                revisionNumber = revisionNumber,
                previousForecastId = previousForecastId,
                revisionReason = revisionReason,
                status = ForecastRecordStatus.valueOf(status),
                currentPrice = currentPrice,
                predictedDirection = MarketBias.valueOf(predictedDirection),
                predictedBehavior = PredictedBehaviorType.valueOf(predictedBehavior),
                confidenceLevel = ConfidenceLevel.valueOf(confidenceLevel),
                confidenceReason = obj.optString("confidenceReason", ""),
                expectedMovePoints = expectedMovePoints,
                expectedMoveMinPoints = obj.optDouble("expectedMoveMinPoints", expectedMovePoints * 0.6),
                expectedMoveMaxPoints = obj.optDouble("expectedMoveMaxPoints", expectedMovePoints * 1.4),
                expectedMoveAtr = obj.optDouble("expectedMoveAtr", 1.0),
                mostProbableTarget = primaryTarget,
                alternativeTargets = altTargets,
                target1 = target1,
                target2 = target2,
                target3 = target3,
                reversalZone = reversalZone,
                bullishContinuationProb = bullishProb,
                bearishContinuationProb = bearishProb,
                reversalProb = reversalProb,
                tp1Prob = tp1Prob,
                tp2Prob = obj.optDouble("tp2Prob", tp1Prob * 0.7),
                tp3Prob = obj.optDouble("tp3Prob", tp1Prob * 0.45),
                slBeforeTpProb = slBeforeTpProb,
                plannedEntry = if (obj.has("plannedEntry") && !obj.isNull("plannedEntry")) obj.getDouble("plannedEntry") else null,
                structuralInvalidationLevel = if (obj.has("structuralInvalidationLevel") && !obj.isNull("structuralInvalidationLevel")) obj.getDouble("structuralInvalidationLevel") else null,
                plannedStopLoss = if (obj.has("plannedStopLoss") && !obj.isNull("plannedStopLoss")) obj.getDouble("plannedStopLoss") else null,
                riskRewardTp1 = if (obj.has("riskRewardTp1") && !obj.isNull("riskRewardTp1")) obj.getDouble("riskRewardTp1") else null,
                riskRewardTp2 = if (obj.has("riskRewardTp2") && !obj.isNull("riskRewardTp2")) obj.getDouble("riskRewardTp2") else null,
                riskRewardTp3 = if (obj.has("riskRewardTp3") && !obj.isNull("riskRewardTp3")) obj.getDouble("riskRewardTp3") else null,
                expectedTimeHorizonLabel = obj.optString("expectedTimeHorizonLabel", "--"),
                expectedHorizonMinMinutes = obj.optInt("expectedHorizonMinMinutes", 3),
                expectedHorizonMaxMinutes = obj.optInt("expectedHorizonMaxMinutes", 20),
                invalidationCondition = obj.optString("invalidationCondition", ""),
                detailedExplanation = obj.optString("detailedExplanation", ""),
                mathMetrics = mathMetrics,
                multiTimeframeNotes = mtfNotes,
                evidenceSnapshot = evidence,
                target1ReachedAtMs = if (obj.has("target1ReachedAtMs") && !obj.isNull("target1ReachedAtMs")) obj.getLong("target1ReachedAtMs") else null,
                target2ReachedAtMs = if (obj.has("target2ReachedAtMs") && !obj.isNull("target2ReachedAtMs")) obj.getLong("target2ReachedAtMs") else null,
                target3ReachedAtMs = if (obj.has("target3ReachedAtMs") && !obj.isNull("target3ReachedAtMs")) obj.getLong("target3ReachedAtMs") else null,
                invalidatedAtMs = if (obj.has("invalidatedAtMs") && !obj.isNull("invalidatedAtMs")) obj.getLong("invalidatedAtMs") else null
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun targetToJson(t: LiquidityTargetPrediction): JSONObject = JSONObject().apply {
        put("price", t.price)
        put("label", t.label)
        put("category", t.category.name)
        put("side", t.side.name)
        put("isExternal", t.isExternal)
        put("reachProbability", t.reachProbability)
        put("distancePoints", t.distancePoints)
        put("distanceAtr", t.distanceAtr)
        put("tierRank", t.tierRank)
    }

    private fun jsonToTarget(obj: JSONObject): LiquidityTargetPrediction? = try {
        LiquidityTargetPrediction(
            price = obj.getDouble("price"),
            label = obj.getString("label"),
            category = LiquidityCategory.valueOf(obj.getString("category")),
            side = LiquiditySide.valueOf(obj.getString("side")),
            isExternal = obj.getBoolean("isExternal"),
            reachProbability = obj.getDouble("reachProbability"),
            distancePoints = obj.getDouble("distancePoints"),
            distanceAtr = obj.getDouble("distanceAtr"),
            tierRank = obj.getInt("tierRank")
        )
    } catch (_: Exception) {
        null
    }
}
