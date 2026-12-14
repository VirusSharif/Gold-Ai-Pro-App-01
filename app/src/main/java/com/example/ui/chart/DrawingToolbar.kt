package com.example.ui.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.DrawingToolType
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun DrawingToolbar(
    activeTool: DrawingToolType,
    hasSelectedDrawing: Boolean,
    hasAnyDrawings: Boolean,
    showManualDrawings: Boolean,
    onSelectTool: (DrawingToolType) -> Unit,
    onEditSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onToggleShowDrawings: () -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = CharcoalSurface.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                contentPadding = PaddingValues(end = 6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(DrawingToolType.entries) { tool ->
                    val selected = tool == activeTool
                    Surface(
                        onClick = { onSelectTool(tool) },
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) InstitutionalGoldDim else ElevatedSurface,
                        border = BorderStroke(1.dp, if (selected) InstitutionalGold else BorderHairline),
                        modifier = Modifier.testTag("drawing_tool_${tool.name.lowercase()}")
                    ) {
                        Text(
                            text = tool.shortCode,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) InstitutionalGold else TextPrimary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            if (hasSelectedDrawing) {
                IconButton(
                    onClick = onEditSelected,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("edit_selected_drawing_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.EditNote,
                        contentDescription = "Edit selected drawing",
                        tint = InstitutionalGold,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = onDeleteSelected,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("delete_selected_drawing_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Remove selected drawing",
                        tint = BearishRed,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (hasAnyDrawings) {
                IconButton(
                    onClick = onToggleShowDrawings,
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("toggle_manual_drawings_visibility_button")
                ) {
                    Icon(
                        imageVector = if (showManualDrawings) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = if (showManualDrawings) "Hide manual drawings" else "Show manual drawings",
                        tint = if (showManualDrawings) InstitutionalGold else TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Surface(
                    onClick = onClearAll,
                    shape = RoundedCornerShape(6.dp),
                    color = ElevatedSurface,
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.testTag("clear_all_drawings_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear manual drawings",
                            tint = TextSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}
