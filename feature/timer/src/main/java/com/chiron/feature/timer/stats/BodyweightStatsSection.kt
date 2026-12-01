package com.chiron.feature.timer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chiron.core.common.UnitConversion
import com.chiron.core.model.BodyWeightEntry
import com.chiron.core.ui.theme.CoolGray
import com.chiron.core.ui.theme.MonospaceFamily
import com.chiron.core.ui.theme.SolidSlate
import com.chiron.core.ui.theme.ThinOutline
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun BodyweightStatsSection(
    stats: BodyweightStats,
    entries: List<BodyWeightEntry>,
    localInKg: Boolean,
    unit: String,
    modifier: Modifier = Modifier
) {
    val zone = ZoneId.systemDefault()
    val today = LocalStatsToday.current
    val selection = BodyweightPointCalculator.selectLatestWeights(entries, today, zone)
    val latest = selection.latest
    val dateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SolidSlate),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ThinOutline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            val change = stats.change?.let {
                if (localInKg) UnitConversion.lbsToKg(it) else it
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatTile(
                    label = if (latest?.date == today) "Current weight" else "Latest weight",
                    value = "${presentedWeight(latest?.entry?.weightLbs, localInKg)} $unit",
                    detail = latest?.date?.format(dateFormatter) ?: "No weigh-ins yet",
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = "Change",
                    value = change?.let {
                        "${if (it > 0.0) "+" else ""}${UnitConversion.formatNumber(it)} $unit"
                    } ?: "--",
                    detail = "In visible range",
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = ThinOutline, thickness = 0.5.dp)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatTile("Average", "${presentedWeight(stats.average, localInKg)} $unit",
                    Modifier.weight(1f), detail = "In visible range")
                StatTile("Weigh-ins", stats.count.toString(), Modifier.weight(1f),
                    detail = "Total recorded")
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatTile("Lowest", "${presentedWeight(stats.min, localInKg)} $unit", Modifier.weight(1f))
                StatTile("Highest", "${presentedWeight(stats.max, localInKg)} $unit", Modifier.weight(1f))
            }
        }
    }
}

private fun presentedWeight(value: Double?, inKg: Boolean): String {
    if (value == null) return "--"
    val target = if (inKg) UnitConversion.lbsToKg(value) else value
    return UnitConversion.formatNumber(target)
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier, detail: String? = null) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = CoolGray,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            fontFamily = MonospaceFamily
        )
        if (detail != null) {
            Spacer(Modifier.height(3.dp))
            Text(detail, color = CoolGray, fontSize = 10.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
