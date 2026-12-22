package de.kinderalltag.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class OneOffTaskOverviewTest {
    private val today = LocalDate.of(2026, 11, 23)
    private val now = today.atTime(12, 0).atZone(FAMILY_ZONE).toInstant()
    private val task =
        TaskRevision(
            "source",
            "one-off",
            "johann",
            "Einmalig",
            frequency = Frequency.ONCE,
            start = today.minusDays(10),
            effective = today.minusDays(10),
        )
    private val original = Occurrence(task, task.start, task.times.single())

    private fun definitions(
        operations: List<ItemOperation> = emptyList(),
        events: List<CareEvent> = emptyList(),
    ) = ManagedTasks.definitions(listOf(task), events, operations, now)

    private fun move(date: LocalDate): ItemOperation =
        ItemOperation(
            "move",
            ItemType.TASK,
            task.taskId,
            OperationAction.EDIT,
            OperationScope.SINGLE,
            original.id,
            original.originalDate,
            original.originalTime,
            task.id,
            task.title,
            actualDate = original.date,
            actualStartMillis = original.instant.toEpochMilli(),
            childId = task.childId,
            task = task.copy(id = "moved", start = date, times = listOf(LocalTime.of(10, 0))),
            createdMillis = now.toEpochMilli(),
            version = 1,
        )

    @Test
    fun overdueUnfinishedOneOffsRemainListedUntilCompletedAndReturnAfterCorrection() {
        assertEquals(listOf(task), definitions())
        val done =
            CareEvent(
                "done",
                original.id,
                original.date,
                EventKind.COMPLETE,
                "p",
                "Parent",
                now.toEpochMilli(),
                taskSnapshot = original,
            )
        assertTrue(definitions(events = listOf(done)).isEmpty())
        val undo = done.copy(id = "undo", kind = EventKind.RETRACT, targetId = done.id)
        assertEquals(listOf(task), definitions(events = listOf(done, undo)))
    }

    @Test
    fun earlierAndLaterMovesUseTheirActualDatesInTheListWithoutGhosts() {
        listOf(today.minusDays(2), today.plusDays(2)).forEach { date ->
            val edit = move(date)
            assertEquals(listOf(task), definitions(listOf(edit)))
            val actual =
                ManagedTasks.openOneOffOccurrences(task, listOf(task), emptyList(), listOf(edit))
                    .single()
            assertEquals(original.id, actual.id)
            assertEquals(date, actual.date)
            assertEquals(LocalTime.of(10, 0), actual.time)
            assertEquals(
                date,
                taskOverviewTimings(
                        setOf(task.taskId),
                        listOf(task),
                        emptyList(),
                        listOf(edit),
                        now,
                    )
                    .getValue(task.taskId)
                    .date,
            )
        }
    }

    @Test
    fun overdueTasksSortBeforeFutureTasksUsingTheirActualTime() {
        val future =
            task.copy(
                id = "future-source",
                taskId = "future",
                start = today.plusDays(1),
                effective = today,
            )
        val timings =
            taskOverviewTimings(
                setOf(task.taskId, future.taskId),
                listOf(task, future),
                emptyList(),
                emptyList(),
                now,
            )
        assertEquals(task.start, timings.getValue(task.taskId).date)
        assertEquals(listOf(task, future), chronologicalTasks(listOf(future, task), timings))
    }

    @Test
    fun deletedOneOffsStayHiddenUntilRestored() {
        val delete =
            move(task.start).copy(id = "delete", action = OperationAction.DELETE, task = null)
        assertTrue(definitions(listOf(delete)).isEmpty())
        val restore =
            delete.copy(
                id = "restore",
                action = OperationAction.RESTORE,
                restoresId = delete.id,
                createdMillis = now.plusSeconds(1).toEpochMilli(),
            )
        assertEquals(listOf(task), definitions(listOf(delete, restore)))
    }

    @Test
    fun thisDoesNotResurfaceEndedRecurringSchedules() {
        val recurring = task.copy(frequency = Frequency.DAILY, end = today.minusDays(1))
        assertTrue(
            ManagedTasks.definitions(listOf(recurring), emptyList(), emptyList(), now).isEmpty()
        )
        assertTrue(
            ManagedTasks.openOneOffOccurrences(
                    recurring,
                    listOf(recurring),
                    emptyList(),
                    emptyList(),
                )
                .isEmpty()
        )
    }
}
