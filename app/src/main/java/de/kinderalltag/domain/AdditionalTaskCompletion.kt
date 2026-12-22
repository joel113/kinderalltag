package de.kinderalltag.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/** An independent completion snapshot; it never replaces or advances a scheduled slot. */
fun additionalTaskCompletion(
    task: TaskRevision,
    sourceRevisionId: String,
    date: LocalDate,
    time: LocalTime,
    token: String,
    now: Instant,
): Occurrence {
    require(task.frequency != Frequency.ONCE && task.active)
    require(token.matches(Regex("[A-Za-z0-9_-]{1,100}")))
    require(time.second == 0 && time.nano == 0)
    val occurrence =
        Occurrence(
            task,
            date,
            time,
            stableId = "additional_$token",
            sourceRevisionId = sourceRevisionId,
            additional = true,
        )
    require(occurrence.instant <= now)
    return occurrence
}
