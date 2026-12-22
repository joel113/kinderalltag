package de.kinderalltag.data

import de.kinderalltag.domain.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class AdditionalTaskCompletionCodecTest {
    @Test
    fun oldSnapshotsKeepTheirExactFieldsAndNewSnapshotsRoundTripTheExtraMarker() {
        val date = LocalDate.of(2026, 11, 2)
        val task =
            TaskRevision("source", "task", "johann", "Cleaning", start = date, effective = date)
        val scheduled = Occurrence(task, date, LocalTime.of(8, 0))
        assertEquals(7, scheduled.snapshotMap().size)
        assertFalse(scheduled.snapshotMap().containsKey("additional"))
        assertEquals(
            scheduled.copy(stableId = scheduled.id),
            occurrenceSnapshot(scheduled.snapshotMap()),
        )
        val extra =
            additionalTaskCompletion(
                task,
                "source",
                date,
                LocalTime.of(9, 0),
                "uuid",
                date.atTime(10, 0).atZone(FAMILY_ZONE).toInstant(),
            )
        assertEquals(true, extra.snapshotMap()["additional"])
        assertEquals(extra, occurrenceSnapshot(extra.snapshotMap()))
    }
}
