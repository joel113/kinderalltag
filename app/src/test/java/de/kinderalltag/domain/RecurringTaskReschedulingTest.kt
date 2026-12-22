package de.kinderalltag.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class RecurringTaskReschedulingTest {
    private val first = LocalDate.of(2026, 11, 16)
    private val now = first.plusDays(3).atTime(12, 0).atZone(FAMILY_ZONE).toInstant()
    private val task =
        TaskRevision(
            "source",
            "bathroom",
            "haushalt",
            "Bad putzen",
            frequency = Frequency.WEEKS,
            interval = 2,
            times = listOf(LocalTime.of(9, 0)),
            start = first,
            effective = first,
        )
    private val original = Occurrence(task, first, task.times.single())

    private fun move(
        anchor: Occurrence,
        date: LocalDate,
        time: LocalTime = LocalTime.of(10, 0),
        version: Long = 1,
    ): ItemOperation =
        ItemOperation(
            "move-$version",
            ItemType.TASK,
            task.taskId,
            OperationAction.EDIT,
            OperationScope.SINGLE,
            anchor.id,
            anchor.originalDate,
            anchor.originalTime,
            anchor.sourceRevisionId,
            task.title,
            actualDate = anchor.date,
            actualStartMillis = anchor.instant.toEpochMilli(),
            replacementStartMillis =
                date.atTime(time).atZone(FAMILY_ZONE).toInstant().toEpochMilli(),
            childId = task.childId,
            task =
                task.copy(
                    id = "draft-$version",
                    frequency = Frequency.ONCE,
                    interval = 1,
                    start = date,
                    times = listOf(time),
                    slotOrigins = listOf(anchor.slotOrigin()),
                ),
            createdMillis = now.plusSeconds(version).toEpochMilli(),
            version = version,
        )

    private fun instances(
        date: LocalDate,
        operations: List<ItemOperation>,
        events: List<CareEvent> = emptyList(),
    ) = ManagedTasks.occurrences(listOf(task), events, operations, date)

    private fun complete(occurrence: Occurrence, at: Instant) =
        CareEvent(
            "complete",
            occurrence.id,
            occurrence.date,
            EventKind.COMPLETE,
            "parent",
            "Parent",
            at.toEpochMilli(),
            taskSnapshot = occurrence,
        )

    @Test
    fun overdueBiweeklyInstanceCanMoveEarlierOrLaterWithoutChangingTheSeries() {
        listOf(first.minusDays(2), first.plusDays(5)).forEach { date ->
            val edit = move(original, date)
            assertTrue(instances(first, listOf(edit)).isEmpty())
            val moved = instances(date, listOf(edit)).single()
            assertEquals(original.id, moved.id)
            assertEquals(first, moved.originalDate)
            assertEquals(LocalTime.of(10, 0), moved.time)
            assertEquals(
                Schedule.occurrences(listOf(task), first.plusWeeks(2)),
                instances(first.plusWeeks(2), listOf(edit)),
            )
            assertEquals(
                Frequency.WEEKS,
                ManagedTasks.definitions(listOf(task), emptyList(), listOf(edit), now)
                    .single()
                    .frequency,
            )
        }
    }

    @Test
    fun repeatedMovesAcrossTheEditClockKeepOneIdentityAndOnlyTheLatestLocation() {
        val firstEdit = move(original, first.plusDays(1))
        val intermediate = instances(first.plusDays(1), listOf(firstEdit)).single()
        val secondEdit = move(intermediate, first.minusDays(1), version = 2)
        val edits = listOf(firstEdit, secondEdit)
        assertTrue(instances(first, edits).isEmpty())
        assertTrue(instances(first.plusDays(1), edits).isEmpty())
        assertEquals(original.id, instances(first.minusDays(1), edits).single().id)
    }

    @Test
    fun movingOntoAnotherRegularDayRetainsTwoIndependentInstances() {
        val next = first.plusWeeks(2)
        val edit = move(original, next, LocalTime.of(9, 0))
        val occurrences = instances(next, listOf(edit))
        assertEquals(2, occurrences.size)
        assertEquals(2, occurrences.map { it.id }.toSet().size)
        val moved = occurrences.single { it.id == original.id }
        val events = listOf(complete(moved, now))
        assertEquals(
            1,
            occurrences.count { Schedule.activeCompletions(events, it.id).isNotEmpty() },
        )
    }

    @Test
    fun regularAndMovedInstancesCanBeConfirmedEarlyOrLateAndStopTheirReminders() {
        val future = Occurrence(task, first.plusWeeks(2), LocalTime.of(9, 0))
        val movedEdit = move(original, first.plusDays(1))
        val moved = instances(first.plusDays(1), listOf(movedEdit)).single()
        listOf(future to emptyList(), moved to listOf(movedEdit)).forEach { (occurrence, edits) ->
            listOf(occurrence.instant.minusSeconds(86400), occurrence.instant.plusSeconds(86400))
                .forEach { confirmationTime ->
                    val events = listOf(complete(occurrence, confirmationTime))
                    assertEquals(
                        occurrence,
                        instances(occurrence.date, edits, events).single { it.id == occurrence.id },
                    )
                    assertEquals(1, Schedule.activeCompletions(events, occurrence.id).size)
                    assertFalse(
                        FamilyReminders.taskNeedsReminder(
                            occurrence.id,
                            occurrence.date,
                            occurrence.instant,
                            "parent",
                            listOf(task),
                            events,
                            edits,
                            occurrence.instant,
                        )
                    )
                }
        }
    }

    @Test
    fun confirmedInstancesStayFrozenUntilTheConfirmationIsRetracted() {
        val confirmation = complete(original, now)
        val edit = move(original, first.plusDays(5))
        assertEquals(original, instances(first, listOf(edit), listOf(confirmation)).single())
        assertTrue(instances(first.plusDays(5), listOf(edit), listOf(confirmation)).isEmpty())
        val correction =
            confirmation.copy(id = "undo", kind = EventKind.RETRACT, targetId = confirmation.id)
        assertEquals(
            original.id,
            instances(first.plusDays(5), listOf(edit), listOf(confirmation, correction)).single().id,
        )
    }
}
