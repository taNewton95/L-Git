package legit.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val ThisYear = DateTimeFormatter.ofPattern("d MMM HH:mm")
private val EarlierYear = DateTimeFormatter.ofPattern("d MMM yyyy")
private val Full = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

/** The time of day matters lately, and the year matters further back. */
fun shortDate(time: Instant): String {
    val local = time.atZone(ZoneId.systemDefault())

    return local.format(if (local.year == LocalDate.now().year) ThisYear else EarlierYear)
}

fun dayOf(time: Instant): String = time.atZone(ZoneId.systemDefault()).format(EarlierYear)

fun fullDate(time: Instant): String = time.atZone(ZoneId.systemDefault()).format(Full)
