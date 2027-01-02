package dev.simlink.client.ui

import dev.simlink.client.data.Sim
import dev.simlink.client.data.Snapshot
import java.time.LocalDate

internal fun dayHeading(date: LocalDate, previous: LocalDate?, today: LocalDate): String? = when {
    date == previous -> null
    date == today -> "今天"
    date == today.minusDays(1) -> "昨天"
    date.year == today.year -> "${date.monthValue}月${date.dayOfMonth}日"
    else -> "${date.year}/${date.monthValue}/${date.dayOfMonth}"
}

// Use the same physical slot and gateway in the picker and the final confirmation.
internal fun Snapshot.senderLabel(sim: Sim): String = buildList {
    add(sim.title)
    if (sim.name.isNotBlank() || sim.number.isNotBlank()) add("卡槽 ${sim.slot}")
    devices.find { it.id == sim.line.device }?.name?.takeIf { it.isNotBlank() }?.let { add(it) }
}.joinToString(" · ")
