package com.example.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.model.FinalTradeResult
import com.example.domain.model.JournalEntry
import com.example.domain.model.PaperScreenshotEventType
import com.example.domain.model.SignalDirection
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeScreenshotRecord
import com.example.ui.chart.formatPrice
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BearishRedDim
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.BullishGreenDim
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

@Composable
fun TradeJournalDetailDialog(
    entry: JournalEntry,
    onDismiss: () -> Unit,
    onRequestEdit: (JournalEntry) -> Unit
) {
    val dec = SupportedMarkets.find(entry.symbol).priceDecimals
    val isBuy = entry.direction == SignalDirection.BUY
    val dirCol = if (isBuy) BullishGreen else BearishRed
    val utcFmt = remember {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }
    var activeScreenshotIndex by remember { mutableStateOf<Int?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ObsidianBg,
            modifier = Modifier
                .fillMaxSize()
                .testTag("journal_detail_dialog")
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Bar
                Surface(color = CharcoalSurface) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${entry.symbol} • ${entry.direction.label}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = dirCol
                                )
                                Surface(
                                    color = resultBadgeBg(entry.finalResult),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = entry.finalResult.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = resultBadgeText(entry.finalResult),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "ID: ${entry.id} • ${entry.timeframe.uppercase(Locale.US)} • ${entry.strategy}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        Row {
                            IconButton(onClick = { onRequestEdit(entry) }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit trade notes", tint = InstitutionalGold)
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Default.Close, contentDescription = "Close details", tint = TextPrimary)
                            }
                        }
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(14.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    // 1. Key Trade Metrics & P/L Summary
                    item {
                        Surface(
                            color = CharcoalSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Execution & P/L Summary", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    DetailMetric("Entry", formatPrice(entry.actualEntry ?: entry.plannedEntry, dec), TextPrimary)
                                    DetailMetric("Stop Loss", formatPrice(entry.stopLoss, dec), BearishRed)
                                    DetailMetric("Planned R:R", "1:${fmt2(entry.riskRewardPlanned)}", InstitutionalGold)
                                }
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    DetailMetric("TP1 (${entry.allocationTp1Pct}%)", formatPrice(entry.tp1, dec), BullishGreen)
                                    DetailMetric("TP2 (${entry.allocationTp2Pct}%)", formatPrice(entry.tp2, dec), BullishGreen)
                                    DetailMetric("TP3 (${entry.allocationTp3Pct}%)", formatPrice(entry.tp3, dec), BullishGreen)
                                }
                                HorizontalDivider(color = BorderHairline)
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    val netCol = if (entry.realizedRMultiple >= 0) BullishGreen else BearishRed
                                    DetailMetric(
                                        "Net Realized",
                                        "${if (entry.realizedRMultiple >= 0) "+" else ""}${fmt2(entry.realizedRMultiple)}R (${fmtUsd(entry.realizedPnlUsd)})",
                                        netCol
                                    )
                                    DetailMetric(
                                        "Gross / Costs",
                                        "${fmt2(entry.grossRMultiple)}R / -${fmt2(entry.tradingCostR)}R",
                                        TextSecondary
                                    )
                                    DetailMetric(
                                        "Remaining",
                                        "${entry.remainingQtyPct}%",
                                        if (entry.remainingQtyPct > 0) InstitutionalGold else TextSecondary
                                    )
                                }
                                val entryTimeStr = (entry.entryActivatedAtMs ?: entry.createdAtMs).let { utcFmt.format(Date(it)) }
                                val exitTimeStr = (entry.closedAtMs ?: entry.outcomeTimestampMs)?.let { utcFmt.format(Date(it)) } ?: "Still Open"
                                val durStr = entry.holdingDurationMs?.let { formatDurationShort(it) } ?: "Active"
                                Text("Entry Time: $entryTimeStr", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                                Text("Exit Time: $exitTimeStr • Hold: $durStr", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                            }
                        }
                    }

                    // 2. Trade Progress Stepper & Partial Closes
                    item {
                        Surface(
                            color = CharcoalSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Trade Progress & Partial Closes", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                                TradeMilestoneRow(
                                    label = "Triggered",
                                    achieved = entry.wasExecuted,
                                    priceText = formatPrice(entry.actualEntry ?: entry.plannedEntry, dec),
                                    timeText = entry.entryActivatedAtMs?.let { utcFmt.format(Date(it)) } ?: "Pending",
                                    accentColor = InstitutionalGold
                                )
                                TradeMilestoneRow(
                                    label = "TP1 (${entry.allocationTp1Pct}%)",
                                    achieved = entry.tp1Hit,
                                    priceText = formatPrice(entry.tp1HitPrice ?: entry.tp1, dec),
                                    timeText = entry.tp1HitAtMs?.let { utcFmt.format(Date(it)) } ?: "Not hit",
                                    accentColor = BullishGreen
                                )
                                TradeMilestoneRow(
                                    label = "TP2 (${entry.allocationTp2Pct}%)",
                                    achieved = entry.tp2Hit,
                                    priceText = formatPrice(entry.tp2HitPrice ?: entry.tp2, dec),
                                    timeText = entry.tp2HitAtMs?.let { utcFmt.format(Date(it)) } ?: "Not hit",
                                    accentColor = BullishGreen
                                )
                                TradeMilestoneRow(
                                    label = "TP3 (${entry.allocationTp3Pct}%)",
                                    achieved = entry.tp3Hit,
                                    priceText = formatPrice(entry.tp3HitPrice ?: entry.tp3, dec),
                                    timeText = entry.tp3HitAtMs?.let { utcFmt.format(Date(it)) } ?: "Not hit",
                                    accentColor = BullishGreen
                                )
                                if (entry.slHit || entry.outcome == TradeOutcome.SL_HIT) {
                                    TradeMilestoneRow(
                                        label = "Stop Loss",
                                        achieved = true,
                                        priceText = formatPrice(entry.slHitPrice ?: entry.stopLoss, dec),
                                        timeText = entry.slHitAtMs?.let { utcFmt.format(Date(it)) } ?: "Hit",
                                        accentColor = BearishRed
                                    )
                                }

                                if (entry.partialCloses.isNotEmpty()) {
                                    HorizontalDivider(color = BorderHairline)
                                    Text("Executed Partial Legs", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                                    entry.partialCloses.forEach { leg ->
                                        val legCol = if (leg.netR >= 0) BullishGreen else BearishRed
                                        Row(
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = "${leg.legLabel} @ ${formatPrice(leg.hitPrice, dec)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = TextPrimary
                                            )
                                            Text(
                                                text = "${if (leg.netR >= 0) "+" else ""}${fmt2(leg.netR)}R (${fmtUsd(leg.pnlUsd)})",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = legCol
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 3. Chart Screenshots Gallery (only events that actually occurred)
                    if (entry.screenshots.isNotEmpty()) {
                        item {
                            Surface(
                                color = CharcoalSurface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, BorderHairline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Trade Chart Screenshots (${entry.screenshots.size})",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = InstitutionalGold
                                        )
                                        Text("Tap to zoom / compare", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                                    }
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        itemsIndexed(entry.screenshots) { idx, shot ->
                                            ScreenshotThumbnailCard(
                                                record = shot,
                                                utcFmt = utcFmt,
                                                onClick = { activeScreenshotIndex = idx }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 4. AI Entry Reasoning
                    if (entry.entryReasoning.isNotBlank()) {
                        item {
                            AnalysisTextCard(
                                title = "AI Entry Trade Justification",
                                body = entry.entryReasoning,
                                borderColor = InstitutionalGold.copy(alpha = 0.5f)
                            )
                        }
                    }

                    // 5. AI Take Profit Success Analysis
                    if (entry.tpSuccessAnalysis.isNotBlank()) {
                        item {
                            AnalysisTextCard(
                                title = "AI Take Profit Success Analysis",
                                body = entry.tpSuccessAnalysis,
                                borderColor = BullishGreen.copy(alpha = 0.55f)
                            )
                        }
                    }

                    // 6. AI Stop Loss Failure Analysis
                    if (entry.slFailureAnalysis.isNotBlank()) {
                        item {
                            AnalysisTextCard(
                                title = "AI Stop Loss Failure Analysis",
                                body = entry.slFailureAnalysis,
                                borderColor = BearishRed.copy(alpha = 0.55f)
                            )
                        }
                    }

                    // 7. Signal Snapshot & Notes
                    item {
                        AnalysisTextCard(
                            title = "Execution Snapshot & Trader Notes",
                            body = buildString {
                                if (entry.analysisSnapshotSummary.isNotBlank()) {
                                    appendLine(entry.analysisSnapshotSummary)
                                }
                                if (entry.notes.isNotBlank()) {
                                    append("Notes: ${entry.notes}")
                                }
                            }.ifBlank { "No notes recorded." },
                            borderColor = BorderHairline
                        )
                    }
                }
            }
        }
    }

    activeScreenshotIndex?.let { startIdx ->
        if (entry.screenshots.isNotEmpty()) {
            FullScreenScreenshotViewerDialog(
                screenshots = entry.screenshots,
                initialIndex = startIdx.coerceIn(0, entry.screenshots.lastIndex),
                utcFmt = utcFmt,
                onDismiss = { activeScreenshotIndex = null }
            )
        }
    }
}

@Composable
private fun ScreenshotThumbnailCard(
    record: TradeScreenshotRecord,
    utcFmt: SimpleDateFormat,
    onClick: () -> Unit
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = record.filePath) {
        value = withContext(Dispatchers.IO) {
            val file = File(record.filePath)
            if (file.exists()) {
                BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            } else null
        }
    }
    val badgeCol = when (record.eventType) {
        PaperScreenshotEventType.ENTRY -> InstitutionalGold
        PaperScreenshotEventType.SL_HIT -> BearishRed
        else -> BullishGreen
    }

    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier
            .width(210.dp)
            .clickable(onClick = onClick)
            .testTag("screenshot_thumb_${record.eventType.name}")
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
                    .background(ObsidianBg)
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!,
                        contentDescription = record.caption.ifBlank { record.eventType.label },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = "Rendering chart...",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                Surface(
                    color = badgeCol,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Text(
                        text = record.eventType.badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = ObsidianBg,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Default.ZoomIn,
                    contentDescription = "Zoom screenshot",
                    tint = TextPrimary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(18.dp)
                )
            }
            Column(modifier = Modifier.padding(8.dp)) {
                Text(
                    text = record.caption.ifBlank { record.eventType.label },
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = utcFmt.format(Date(record.timestampMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun FullScreenScreenshotViewerDialog(
    screenshots: List<TradeScreenshotRecord>,
    initialIndex: Int,
    utcFmt: SimpleDateFormat,
    onDismiss: () -> Unit
) {
    var selectedIdx by remember { mutableIntStateOf(initialIndex) }
    var scale by remember(selectedIdx) { mutableFloatStateOf(1f) }
    var offset by remember(selectedIdx) { mutableStateOf(Offset.Zero) }
    val current = screenshots[selectedIdx.coerceIn(0, screenshots.lastIndex)]

    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = current.filePath) {
        value = withContext(Dispatchers.IO) {
            val file = File(current.filePath)
            if (file.exists()) {
                BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            } else null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = ObsidianBg,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(color = CharcoalSurface) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${current.eventType.label} Screenshot",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = InstitutionalGold
                            )
                            Text(
                                text = "${current.caption} • ${utcFmt.format(Date(current.timestampMs))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Close viewer", tint = TextPrimary)
                        }
                    }
                }

                // Event comparison selector (Entry vs TP1 / TP2 / TP3 / SL)
                if (screenshots.size > 1) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        itemsIndexed(screenshots) { idx, shot ->
                            FilterChip(
                                selected = idx == selectedIdx,
                                onClick = { selectedIdx = idx },
                                label = { Text(shot.eventType.badgeText, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(ObsidianBg)
                        .pointerInput(selectedIdx) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.2f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.4f
                                    }
                                }
                            )
                        }
                        .pointerInput(selectedIdx) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 4.5f)
                                scale = nextScale
                                offset = if (nextScale > 1.01f) offset + pan else Offset.Zero
                            }
                        }
                ) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap!!,
                            contentDescription = current.caption,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y
                                )
                        )
                    } else {
                        Text("Screenshot unavailable on disk.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                }

                Surface(color = CharcoalSurface) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text("Pinch or double-tap to zoom • Switch tabs above to compare Entry vs Exit", style = MaterialTheme.typography.labelSmall, color = TextSecondary, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { scale = 1f; offset = Offset.Zero },
                            colors = ButtonDefaults.buttonColors(containerColor = ElevatedSurface, contentColor = TextPrimary)
                        ) {
                            Text("Reset Zoom", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailMetric(label: String, value: String, color: Color) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun TradeMilestoneRow(
    label: String,
    achieved: Boolean,
    priceText: String,
    timeText: String,
    accentColor: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (achieved) accentColor else BorderHairline)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (achieved) FontWeight.Bold else FontWeight.Normal,
                color = if (achieved) TextPrimary else TextSecondary
            )
        }
        Text(
            text = if (achieved) "$priceText • $timeText" else "$priceText (pending)",
            style = MaterialTheme.typography.labelSmall,
            color = if (achieved) accentColor else TextSecondary
        )
    }
}

@Composable
private fun AnalysisTextCard(title: String, body: String, borderColor: Color) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
        }
    }
}

fun resultBadgeBg(result: FinalTradeResult): Color = when (result) {
    FinalTradeResult.WIN -> BullishGreenDim
    FinalTradeResult.LOSS -> BearishRedDim
    FinalTradeResult.PARTIAL, FinalTradeResult.OPEN, FinalTradeResult.BREAKEVEN -> InstitutionalGoldDim
    else -> ElevatedSurface
}

fun resultBadgeText(result: FinalTradeResult): Color = when (result) {
    FinalTradeResult.WIN -> BullishGreen
    FinalTradeResult.LOSS -> BearishRed
    FinalTradeResult.PARTIAL, FinalTradeResult.OPEN, FinalTradeResult.BREAKEVEN -> InstitutionalGold
    FinalTradeResult.AMBIGUOUS, FinalTradeResult.UNVERIFIED -> AmberWarning
    else -> TextSecondary
}

fun formatDurationShort(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return if (mins >= 60L) {
        "${mins / 60L}h ${mins % 60L}m"
    } else if (mins > 0L) {
        "${mins}m ${secs}s"
    } else {
        "${secs}s"
    }
}

private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmtUsd(usd: Double): String {
    val sign = if (usd >= 0.0) "+" else "-"
    return "${sign}$${String.format(Locale.US, "%.2f", abs(usd))}"
}
