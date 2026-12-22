package de.kinderalltag.domain

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class AdditionalTaskCompletionTest {
    private val first = LocalDate.of(2026, 11, 2)
    private val gap = first.plusWeeks(1)
    private val now = gap.plusDays(1).atTime(12, 0).atZone(FAMILY_ZONE).toInstant()
    private val task =
        TaskRevision(
            "source",
            "clean-bathroom",
            "haushalt",
            "Bad putzen",
            frequency = Frequency.WEEKS,
            weekdays = setOf(DayOfWeek.MONDAY),
            interval = 2,
            start = first,
            effective = first,
        )

    private fun extra(date: LocalDate = gap, token: String = "one") =
        additionalTaskCompletion(task, "source", date, LocalTime.of(9, 0), token, now)

    private fun event(occurrence: Occurrence, id: String = "extra-event") =
        CareEvent(
            id,
            occurrence.id,
            occurrence.date,
            EventKind.COMPLETE,
            "a",
            "Parent A",
            now.toEpochMilli(),
            completedById = "b",
            completedByName = "Parent B",
            taskSnapshot = occurrence,
        )

    @Test
    fun extraOnAnUnscheduledDayKeepsTheNextBiweeklyOccurrenceUnchanged() {
        val before =
            ManagedTasks.futureOccurrences(listOf(task), emptyList(), emptyList(), task.taskId, now)
                .first()
        val extra = extra()
        val events = listOf(event(extra))
        assertEquals(
            extra,
            ManagedTasks.occurrences(listOf(task), events, emptyList(), gap).single(),
        )
        assertEquals(
            before,
            ManagedTasks.futureOccurrences(listOf(task), events, emptyList(), task.taskId, now)
                .first(),
        )
        assertEquals(first.plusWeeks(2), before.date)
        assertTrue(Schedule.activeCompletions(events, before.id).isEmpty())
    }

    @Test
    fun extraOnAScheduledDayDoesNotCompleteOrReplaceTheScheduledSlot() {
        val additional = extra(first)
        val events = listOf(event(additional))
        val occurrences = ManagedTasks.occurrences(listOf(task), events, emptyList(), first)
        assertEquals(2, occurrences.size)
        assertEquals(1, occurrences.count { it.additional })
        assertEquals(
            1,
            occurrences.count { Schedule.activeCompletions(events, it.id).isNotEmpty() },
        )
        assertTrue(
            Schedule.activeCompletions(events, occurrences.single { !it.additional }.id).isEmpty()
        )
    }

    @Test
    fun extraDoesNotHideAnOverdueRegularOccurrence() {
        val events = listOf(event(extra()))
        val overdue =
            overdueTaskOccurrences(listOf(task), events, emptyList(), gap.plusDays(1), now, 14)
        assertEquals(first, overdue.single().date)
        assertFalse(overdue.single().additional)
    }

    @Test
    fun trackerHistoryAndStatisticsIncludeExtrasAndCreditTheSelectedParent() {
        val occurrence = extra()
        val events = listOf(event(occurrence))
        val cells =
            taskCompletionOverview(
                task.taskId,
                listOf(task),
                events,
                emptyList(),
                HistoryPeriod(first, gap),
                now,
            )
        assertEquals(
            TaskCompletionStatus.COMPLETED,
            cells.single { it.occurrence.additional }.status,
        )
        assertEquals(
            TaskCompletionStatus.MISSING,
            cells.single { !it.occurrence.additional }.status,
        )
        val parents = listOf(Parent("a", "A"), Parent("b", "B"))
        val history =
            activityHistory(
                listOf(task),
                events,
                emptyList(),
                emptyList(),
                emptyList(),
                parents,
                HistoryPeriod(first, gap.plusDays(1)),
            )
        val stats = eventStatistics(history, events, parents, emptyList())
        assertEquals(1, stats.total.completedTasks)
        assertEquals(1, stats.parents.single { it.id == "b" }.counts.completedTasks)
        assertEquals(0, stats.parents.single { it.id == "a" }.counts.completedTasks)
    }

    @Test
    fun retractingAnExtraPreservesTheScheduledOccurrencesAndAuditHistory() {
        val occurrence = extra()
        val completion = event(occurrence)
        val undo = completion.copy(id = "undo", kind = EventKind.RETRACT, targetId = completion.id)
        val events = listOf(completion, undo)
        assertTrue(ManagedTasks.occurrences(listOf(task), events, emptyList(), gap).isEmpty())
        assertEquals(
            Schedule.occurrences(listOf(task), first).single(),
            ManagedTasks.occurrences(listOf(task), events, emptyList(), first).single(),
        )
        assertEquals(
            2,
            activityHistory(
                    listOf(task),
                    events,
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    HistoryPeriod(first, gap.plusDays(1)),
                )
                .size,
        )
    }

    @Test
    fun separateOfflineExtrasHaveIndependentIdsAndDuplicateConfirmationsCountOnce() {
        val one = extra(token = "one")
        val two = extra(token = "two")
        val events =
            listOf(
                event(one).copy(pending = true),
                event(one, "duplicate").copy(pending = true),
                event(two, "second").copy(pending = true),
            )
        assertNotEquals(one.id, two.id)
        assertEquals(2, ManagedTasks.occurrences(listOf(task), events, emptyList(), gap).size)
        val history =
            activityHistory(
                listOf(task),
                events,
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                HistoryPeriod(first, gap.plusDays(1)),
            )
        assertEquals(
            2,
            eventStatistics(history, events, emptyList(), emptyList()).total.completedTasks,
        )
    }

    @Test
    fun extrasRequireARecurringActiveTaskAndAnActualPastTime() {
        assertThrows(IllegalArgumentException::class.java) {
            additionalTaskCompletion(
                task.copy(frequency = Frequency.ONCE, interval = 1),
                "source",
                gap,
                LocalTime.of(9, 0),
                "one",
                now,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            additionalTaskCompletion(
                task.copy(active = false),
                "source",
                gap,
                LocalTime.of(9, 0),
                "one",
                now,
            )
        }
        assertThrows(IllegalArgumentException::class.java) { extra(gap.plusDays(2)) }
    }
}
