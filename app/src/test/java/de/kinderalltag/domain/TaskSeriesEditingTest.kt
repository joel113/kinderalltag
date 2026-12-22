package de.kinderalltag.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class TaskSeriesEditingTest {
    private val day = LocalDate.of(2026, 11, 23)
    private val now = day.atTime(12, 0).atZone(FAMILY_ZONE).toInstant()
    private val task =
        TaskRevision(
            "source",
            "task",
            "johann",
            "Old",
            times = listOf(LocalTime.of(8, 0), LocalTime.of(18, 0)),
            start = day.minusDays(2),
            effective = day.minusDays(2),
        )
    private val anchor = Occurrence(task, day, LocalTime.of(18, 0))

    private fun series() =
        ItemOperation(
            "series",
            ItemType.TASK,
            task.taskId,
            OperationAction.EDIT,
            OperationScope.ALL,
            anchor.id,
            anchor.originalDate,
            anchor.originalTime,
            task.id,
            "New",
            actualStartMillis = anchor.instant.toEpochMilli(),
            task = ManagedTasks.mapSlots(task, task.copy(id = "new", title = "New")),
            createdMillis = now.toEpochMilli(),
            version = 2,
            seriesFields = setOf("title"),
        )

    private fun instances(
        date: LocalDate,
        ops: List<ItemOperation>,
        events: List<CareEvent> = emptyList(),
    ) = ManagedTasks.occurrences(listOf(task), events, ops, date)

    private fun moved(version: Long = 1) =
        ItemOperation(
            "single",
            ItemType.TASK,
            task.taskId,
            OperationAction.EDIT,
            OperationScope.SINGLE,
            "task_source_${day.minusDays(1)}_28800",
            day.minusDays(1),
            LocalTime.of(8, 0),
            task.id,
            "Custom",
            task =
                task.copy(
                    id = "single",
                    frequency = Frequency.ONCE,
                    start = day.plusDays(2),
                    times = listOf(LocalTime.of(10, 0)),
                    title = "Custom",
                    responsibleParentId = "other",
                ),
            createdMillis = now.minusSeconds(60).toEpochMilli(),
            version = version,
        )

    @Test
    fun overallRenameUpdatesFutureInstancesAndTheDefinitionButPreservesPastTimes() {
        val result = instances(day, listOf(series()))
        assertEquals("Old", result.single { it.time.hour == 8 }.revision.title)
        assertEquals("New", result.single { it.time.hour == 18 }.revision.title)
        assertTrue(instances(day.plusDays(1), listOf(series())).all { it.revision.title == "New" })
        assertEquals(
            "New",
            ManagedTasks.definitions(listOf(task), emptyList(), listOf(series()), now)
                .single()
                .title,
        )
        assertEquals(
            Schedule.occurrences(listOf(task), day.plusDays(1)).map { it.id },
            instances(day.plusDays(1), listOf(series())).map { it.id },
        )
    }

    @Test
    fun renamedMovedInstanceKeepsItsDateTimeIdentityAndCustomParent() {
        val single = moved()
        val occurrence =
            instances(day.plusDays(2), listOf(single, series())).single { it.id == single.anchorId }
        assertEquals("New", occurrence.revision.title)
        assertEquals(LocalTime.of(10, 0), occurrence.time)
        assertEquals("other", occurrence.revision.responsibleParentId)
        assertEquals(day.minusDays(1), occurrence.originalDate)
    }

    @Test
    fun laterInstanceEditsAndConfirmedSnapshotsRemainAuthoritative() {
        val single = moved(version = 3)
        val result =
            instances(day.plusDays(2), listOf(series(), single)).single { it.id == single.anchorId }
        assertEquals("Custom", result.revision.title)
        val completion =
            CareEvent(
                "done",
                anchor.id,
                day,
                EventKind.COMPLETE,
                "p",
                "Parent",
                now.toEpochMilli(),
                taskSnapshot = anchor,
            )
        assertEquals(
            anchor,
            instances(day, listOf(series()), listOf(completion)).single { it.id == anchor.id },
        )
    }

    @Test
    fun metadataMaskContainsOnlyActualChanges() {
        assertEquals(setOf("title"), changedSeriesFields(task, task.copy(title = "New")))
        assertTrue(changedSeriesFields(task, task.copy(times = listOf(LocalTime.NOON))).isEmpty())
    }
}
