package de.kinderalltag.domain

import de.kinderalltag.text.*
import java.time.Instant

fun appointmentRecipientName(recipient: AppointmentRecipient, sections: List<Child>): String =
    if (recipient.household) text(TextKey.HOUSEHOLD)
    else
        recipient.childIds.sorted().joinToString(", ") { id ->
            sections.firstOrNull { it.id == id }?.name
                ?: when (id) {
                    "ferdinand" -> "Ferdinand"
                    "johann" -> "Johann"
                    else -> text(TextKey.AREA)
                }
        }

data class FamilyReminder(
    val id: String,
    val date: String,
    val title: String,
    val at: Instant,
    val expiresAt: Instant,
    val kind: String,
    val fingerprint: String = "",
    val itemTitle: String = title,
    val subjectId: String? = null,
    val recipient: AppointmentRecipient? = null,
    val subjectName: String? = null,
)

fun AppointmentOccurrence.reminderFingerprint(): String = details.toString()

object FamilyReminders {
    fun taskNeedsReminder(
        id: String,
        date: java.time.LocalDate,
        scheduledAt: Instant,
        uid: String?,
        revisions: List<TaskRevision>,
        events: List<CareEvent>,
        operations: List<ItemOperation>,
        now: Instant,
        children: List<Child> = emptyList(),
    ): Boolean {
        if (Schedule.activeCompletions(events, id).isNotEmpty()) return false
        val occurrence =
            ManagedTasks.occurrences(revisions, events, operations, date).firstOrNull {
                it.id == id
            } ?: return false
        return !occurrence.allDay &&
            children.none { it.id == occurrence.revision.childId && it.archived } &&
            isResponsible(occurrence.revision.responsibleParentId, uid) &&
            occurrence.instant == scheduledAt &&
            occurrence.instant <= now &&
            now < date.plusDays(1).atStartOfDay(FAMILY_ZONE).toInstant()
    }

    fun appointmentNeedsReminder(
        id: String,
        date: java.time.LocalDate,
        scheduledAt: Instant,
        fingerprint: String,
        uid: String?,
        children: List<Child>,
        appointments: List<AppointmentSeries>,
        exceptions: List<AppointmentException>,
        activity: List<AppointmentActivity>,
        operations: List<ItemOperation>,
        now: Instant,
    ): Boolean {
        val occurrence =
            ManagedAppointments.occurrences(
                    appointments,
                    exceptions,
                    activity,
                    operations,
                    date,
                    date,
                )
                .firstOrNull { it.id == id } ?: return false
        return occurrence.details.recipient.visibleFor(children) &&
            isResponsible(occurrence.details.responsibleParentId, uid) &&
            occurrence.details.reminderInstant == scheduledAt &&
            scheduledAt <= now &&
            occurrence.details.endInstant > now &&
            occurrence.reminderFingerprint() == fingerprint
    }

    fun plan(
        uid: String?,
        sections: List<Child>,
        revisions: List<TaskRevision>,
        events: List<CareEvent>,
        appointments: List<AppointmentSeries>,
        exceptions: List<AppointmentException>,
        now: Instant,
        pendingIds: Set<String> = emptySet(),
        limit: Int = 300,
        operations: List<ItemOperation> = emptyList(),
        activity: List<AppointmentActivity> = emptyList(),
    ): List<FamilyReminder> {
        if (uid == null) return emptyList()
        val today = now.atZone(FAMILY_ZONE).toLocalDate()
        val tasks =
            (0L..6L)
                .flatMap {
                    ManagedTasks.occurrences(revisions, events, operations, today.plusDays(it))
                }
                .filter {
                    !it.allDay &&
                        (it.instant > now || it.id in pendingIds) &&
                        Schedule.activeCompletions(events, it.id).isEmpty()
                }
                .filter {
                    isResponsible(it.revision.responsibleParentId, uid) &&
                        sections.none { child -> child.id == it.revision.childId && child.archived }
                }
                .map {
                    FamilyReminder(
                        it.id,
                        it.date.toString(),
                        "${sections.firstOrNull { child -> child.id == it.revision.childId }?.name ?: text(TextKey.AREA)}: ${it.revision.title}",
                        it.instant,
                        it.date.plusDays(1).atStartOfDay(FAMILY_ZONE).toInstant(),
                        "task",
                        itemTitle = it.revision.title,
                        subjectId = it.revision.childId,
                        subjectName =
                            sections.firstOrNull { child -> child.id == it.revision.childId }?.name,
                    )
                }
        val appointmentsDue =
            ManagedAppointments.occurrences(
                    appointments,
                    exceptions,
                    activity,
                    operations,
                    today.minusDays(1),
                    today.plusDays(8),
                )
                .filter {
                    isResponsible(it.details.responsibleParentId, uid) &&
                        it.details.recipient.visibleFor(sections)
                }
                .mapNotNull {
                    val at = it.details.reminderInstant ?: return@mapNotNull null
                    if (
                        (at <= now && it.id !in pendingIds) ||
                            at > now.plusSeconds(7 * 86400L) ||
                            it.details.endInstant <= now
                    )
                        return@mapNotNull null
                    FamilyReminder(
                        it.id,
                        it.details.date.toString(),
                        "${appointmentRecipientName(it.details.recipient, sections)}: ${it.details.title}",
                        at,
                        it.details.endInstant,
                        "appointment",
                        it.reminderFingerprint(),
                        itemTitle = it.details.title,
                        recipient = it.details.recipient,
                        subjectName = appointmentRecipientName(it.details.recipient, sections),
                    )
                }
        return (tasks + appointmentsDue)
            .filter { it.expiresAt > now }
            .sortedWith(compareBy<FamilyReminder> { it.at }.thenBy { it.id })
            .take(limit)
    }
}

fun reminderDisplayTitle(
    title: String,
    subjectId: String?,
    recipient: AppointmentRecipient?,
    subjectName: String?,
): String {
    val subject =
        when {
            subjectId == "haushalt" || recipient == AppointmentRecipient.HOUSEHOLD ->
                text(TextKey.HOUSEHOLD)
            recipient == AppointmentRecipient.BOTH_CHILDREN &&
                subjectName in listOf("Beide Kinder", "Both children") ->
                text(TextKey.BOTH_CHILDREN)
            else -> subjectName?.takeIf { it.isNotBlank() } ?: text(TextKey.AREA)
        }
    return "$subject: $title"
}
