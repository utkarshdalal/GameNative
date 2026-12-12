package app.gamenative.externaldisplay.gw2

import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Core Tyria world boss rotation. Every boss spawns at the same UTC times every day
 * (24-hour cycle that resets at 00:00 UTC), so no API is needed.
 */
object Gw2BossSchedule {

    data class Boss(val name: String, val zone: String, val hardcore: Boolean, val minutesUtc: List<Int>)

    data class Occurrence(val boss: Boss, val start: Instant)

    private fun every(hours: Int, firstHour: Int, minute: Int): List<Int> =
        (firstHour until 24 step hours).map { it * 60 + minute }

    private fun at(vararg hhmm: String): List<Int> = hhmm.map {
        val (h, m) = it.split(":")
        h.toInt() * 60 + m.toInt()
    }

    val bosses: List<Boss> = listOf(
        Boss("Admiral Taidha Covington", "Bloodtide Coast", false, every(3, 0, 0)),
        Boss("Svanir Shaman Chief", "Wayfarer Foothills", false, every(2, 0, 15)),
        Boss("Megadestroyer", "Mount Maelstrom", false, every(3, 0, 30)),
        Boss("Fire Elemental", "Metrica Province", false, every(2, 0, 45)),
        Boss("The Shatterer", "Blazeridge Steppes", false, every(3, 1, 0)),
        Boss("Great Jungle Wurm", "Caledon Forest", false, every(2, 1, 15)),
        Boss("Modniir Ulgoth", "Harathi Hinterlands", false, every(3, 1, 30)),
        Boss("Shadow Behemoth", "Queensdale", false, every(2, 1, 45)),
        Boss("Golem Mark II", "Mount Maelstrom", false, every(3, 2, 0)),
        Boss("Claw of Jormag", "Frostgorge Sound", false, every(3, 2, 30)),
        Boss("Tequatl the Sunless", "Sparkfly Fen", true, at("00:00", "03:00", "07:00", "11:30", "16:00", "19:00")),
        Boss("Triple Trouble", "Bloodtide Coast", true, at("01:00", "04:00", "08:00", "12:30", "16:30", "20:30")),
        Boss("Karka Queen", "Southsun Cove", true, at("02:00", "06:00", "10:30", "15:00", "18:00", "23:00")),
    )

    /** How long after its start an event is still shown as "Up now". */
    val activeWindow: Duration = Duration.ofMinutes(15)

    /** Events that started within [activeWindow] or start in the next 24 hours, soonest first. */
    fun upcoming(now: Instant, limit: Int): List<Occurrence> {
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val from = now.minus(activeWindow)
        val until = now.plus(Duration.ofHours(24))
        return listOf(today.minusDays(1), today, today.plusDays(1)).flatMap { day ->
            val midnight = day.atStartOfDay(ZoneOffset.UTC).toInstant()
            bosses.flatMap { boss -> boss.minutesUtc.map { Occurrence(boss, midnight.plus(Duration.ofMinutes(it.toLong()))) } }
        }.filter { it.start.isAfter(from) && it.start.isBefore(until) }
            .sortedBy { it.start }
            .take(limit)
    }
}
