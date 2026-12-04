package com.chiron.feature.timer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

internal fun formatFoodEditorDate(date: LocalDate, today: LocalDate): String {
    val day = date.dayOfMonth
    val suffix = if (day % 100 in 11..13) "th" else when (day % 10) {
        1 -> "st"
        2 -> "nd"
        3 -> "rd"
        else -> "th"
    }
    val locale = Locale.getDefault()
    val base = "${date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)}, " +
        "${date.month.getDisplayName(TextStyle.FULL, locale)} $day$suffix"
    return if (date.year == today.year) base else "$base, ${date.year}"
}

@Composable
internal fun CalorieFoodCard(
    name: String, description: String, calories: String, protein: String, servings: String,
    canDecrease: Boolean, canIncrease: Boolean, enabled: Boolean,
    onEdit: () -> Unit, onDecrease: () -> Unit, onIncrease: () -> Unit, onRemove: () -> Unit
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val macroStyle = MaterialTheme.typography.bodySmall
    val numberStyle = MaterialTheme.typography.titleLarge
    val calorieText = "${compactFoodNumber(calories)} kcal"
    val proteinText = "${compactFoodNumber(protein)} g protein"
    val quantityText = compactFoodNumber(servings)
    val quantityWidth = with(density) {
        textMeasurer.measure(quantityText, numberStyle, softWrap = false).size.width.toDp()
    }.coerceAtLeast(32.dp)
    val servingsWidth = 96.dp + quantityWidth
    val minimumMacroWidth = with(density) {
        maxOf(
            textMeasurer.measure(calorieText, macroStyle, softWrap = false).size.width,
            textMeasurer.measure(proteinText, macroStyle, softWrap = false).size.width
        ).toDp()
    } + 36.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth - 14.dp < minimumMacroWidth + 8.dp + servingsWidth
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
            .padding(start = 12.dp, end = 2.dp, top = 20.dp, bottom = 2.dp)) {
            if (compact) {
                FoodCardMacros(calorieText, proteinText, enabled, onEdit)
                Column(Modifier.width(servingsWidth).align(Alignment.End),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Servings", style = MaterialTheme.typography.labelSmall)
                    FoodCardServings(quantityText, quantityWidth, canDecrease, canIncrease,
                        enabled, onDecrease, onIncrease)
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(end = 8.dp)) {
                        FoodCardMacros(calorieText, proteinText, enabled, onEdit)
                    }
                    FoodCardServings(quantityText, quantityWidth, canDecrease, canIncrease,
                        enabled, onDecrease, onIncrease)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (description.isNotBlank()) Text(description, modifier = Modifier.padding(end = 8.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = (MaterialTheme.typography.bodySmall.fontSize.value - 1f).sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                }
                TextButton(onClick = onRemove, enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text("Remove row", color = if (enabled) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Text(name.ifBlank { "Unnamed food" },
                    Modifier.background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!compact) Box(Modifier.width(servingsWidth), contentAlignment = Alignment.Center) {
                Text("Servings", Modifier.background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FoodCardMacros(calories: String, protein: String, enabled: Boolean, onEdit: () -> Unit) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodySmall
    val combined = "$calories · $protein"
    val combinedWidth = with(density) {
        textMeasurer.measure(combined, style, softWrap = false).size.width.toDp()
    }
    val unitWidth = with(density) {
        maxOf(
            textMeasurer.measure(calories, style, softWrap = false).size.width,
            textMeasurer.measure(protein, style, softWrap = false).size.width
        ).toDp()
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val separateEditRow = maxWidth < unitWidth + 36.dp
        val textWidth = if (separateEditRow) maxWidth else maxWidth - 36.dp
        val values: @Composable () -> Unit = {
            Column {
                if (combinedWidth <= textWidth) {
                    Text(combined, style = style, softWrap = false, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                } else {
                    Text(calories, style = style, softWrap = false, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(protein, style = style, softWrap = false, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Text("per serving", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (separateEditRow) {
            Column(Modifier.fillMaxWidth()) {
                values()
                FoodCardEdit(enabled, onEdit, Modifier.align(Alignment.End))
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { values() }
                Spacer(Modifier.width(4.dp))
                FoodCardEdit(enabled, onEdit)
            }
        }
    }
}

@Composable
private fun FoodCardEdit(enabled: Boolean, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onEdit, enabled = enabled, modifier = modifier.size(32.dp)) {
        Icon(Icons.Default.Edit, "Edit food details", Modifier.size(16.dp))
    }
}

@Composable
private fun FoodCardServings(value: String, valueWidth: Dp, canDecrease: Boolean, canIncrease: Boolean,
    enabled: Boolean, onDecrease: () -> Unit, onIncrease: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onDecrease, enabled = enabled && canDecrease,
            modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Remove, "Decrease servings") }
        Text(value, modifier = Modifier.width(valueWidth), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge, maxLines = 1, softWrap = false)
        IconButton(onClick = onIncrease, enabled = enabled && canIncrease, modifier = Modifier.size(48.dp)) {
            Box(Modifier.fillMaxSize().padding(end = 2.dp), contentAlignment = Alignment.CenterEnd) {
                Icon(Icons.Default.Add, "Increase servings")
            }
        }
    }
}

private fun compactFoodNumber(value: String): String =
    if ('.' in value && !value.contains('e', ignoreCase = true)) {
        value.trimEnd('0').trimEnd('.').ifEmpty { value }
    } else value
