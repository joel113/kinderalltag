package de.kinderalltag.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kinderalltag.data.*
import de.kinderalltag.domain.*
import de.kinderalltag.text.*
import java.time.*
import java.util.UUID

internal data class ItemActionTarget(
    val deleting: Boolean,
    val definition: TaskRevision? = null,
    val task: Occurrence? = null,
    val appointment: AppointmentOccurrence? = null,
    val expectedVersion: Long = 0,
)

internal data class TaskEditSelection(
    val occurrence: Occurrence,
    val scope: OperationScope,
    val version: Long,
)

internal fun taskEditBlockReason(
    occurrence: Occurrence?,
    events: List<CareEvent>,
    now: Instant,
    scope: OperationScope = OperationScope.SINGLE,
): String? =
    when {
        occurrence == null -> text(TextKey.PLEASE_SELECT_TASK_OCCURRENCE)
        scope != OperationScope.SINGLE &&
            Schedule.activeCompletions(events, occurrence.id).isNotEmpty() ->
            text(TextKey.THIS_OCCURRENCE_IS_ALREADY_CONFIRMED_AND_REMAINS_UNCHANGED_PLEASE_SELECT)
        occurrence.dueAt <= now && scope != OperationScope.SINGLE ->
            text(TextKey.THIS_OCCURRENCE_S_SCHEDULED_TIME_IS_ALREADY_IN_THE_PAST_ONLY_UPCOMING_RE)
        else -> null
    }

/** Overall edits begin at the next unconfirmed execution; completed snapshots stay pinned. */
internal fun taskSeriesEditSelection(
    state: FamilyState,
    task: TaskRevision,
    now: Instant,
): TaskEditSelection? {
    if (!task.active || task.frequency == Frequency.ONCE) return null
    val occurrence =
        state.futureTaskOccurrences(task.taskId, now).firstOrNull {
            !it.additional && Schedule.activeCompletions(state.events, it.id).isEmpty()
        } ?: return null
    return TaskEditSelection(
        occurrence,
        OperationScope.ALL,
        state.version(ItemType.TASK, task.taskId),
    )
}

internal fun taskOperation(
    occurrence: Occurrence,
    scope: OperationScope,
    action: OperationAction,
    draft: TaskRevision? = null,
) =
    ItemOperation(
        UUID.randomUUID().toString(),
        ItemType.TASK,
        occurrence.revision.taskId,
        action,
        scope,
        occurrence.id,
        occurrence.originalDate,
        occurrence.originalTime,
        occurrence.sourceRevisionId,
        draft?.title ?: occurrence.revision.title,
        actualDate = occurrence.date,
        actualStartMillis =
            (if (action == OperationAction.EDIT && scope != OperationScope.SINGLE) occurrence.dueAt
                else occurrence.instant)
                .toEpochMilli(),
        replacementStartMillis =
            if (scope == OperationScope.SINGLE && draft != null)
                draft.start
                    .atTime(draft.slotTimes.single())
                    .atZone(FAMILY_ZONE)
                    .toInstant()
                    .toEpochMilli()
            else null,
        childId = draft?.childId ?: occurrence.revision.childId,
        task = draft,
    )

internal fun appointmentOperation(
    state: FamilyState,
    occurrence: AppointmentOccurrence,
    scope: OperationScope,
    action: OperationAction,
    draft: AppointmentSeries? = null,
) =
    ItemOperation(
        UUID.randomUUID().toString(),
        ItemType.APPOINTMENT,
        state.rootId(occurrence),
        action,
        scope,
        occurrence.id,
        occurrence.originalDate,
        occurrence.originTime,
        occurrence.sourceSeriesId,
        draft?.details?.title ?: occurrence.details.title,
        actualDate = occurrence.details.date,
        actualStartMillis = occurrence.details.startInstant.toEpochMilli(),
        replacementStartMillis =
            draft?.details?.copy(date = draft.activeFrom)?.startInstant?.toEpochMilli(),
        recipient = draft?.details?.recipient ?: occurrence.details.recipient,
        appointment = draft,
    )

internal fun taskActionOccurrences(
    state: FamilyState,
    task: TaskRevision,
    date: LocalDate,
): List<Occurrence> {
    val live = state.taskOccurrences(date).filter { it.revision.taskId == task.taskId }
    if (task.active) return live
    if (task.frequency == Frequency.WEEKDAYS && date.dayOfWeek !in task.weekdays) return live
    if (
        task.frequency in setOf(Frequency.DAILY, Frequency.WEEKS, Frequency.MONTHS) &&
            !task.copy(active = true).isDue(date)
    )
        return live
    val source = state.revisions.firstOrNull { it.taskId == task.taskId } ?: return emptyList()
    val resumed =
        task.slotTimes.mapIndexed { index, time ->
            val origin = task.slotOrigins.getOrNull(index) ?: "${source.id}|${time.toSecondOfDay()}"
            val originalTime = LocalTime.ofSecondOfDay(origin.substringAfterLast('|').toLong())
            Occurrence(
                task.copy(active = true),
                date,
                time,
                "${task.taskId}_${origin.substringBeforeLast('|')}_${date}_${originalTime.toSecondOfDay()}",
                date,
                originalTime,
                source.id,
            )
        }
    return (live + resumed).distinctBy { it.id }.sortedBy { it.time }
}

internal fun initialTaskActionOccurrence(
    target: ItemActionTarget,
    state: FamilyState,
    now: Instant,
): Occurrence? {
    val task = target.task?.revision ?: target.definition
    return target.task
        ?: task?.let { definition ->
            val openOneOff =
                ManagedTasks.openOneOffOccurrences(
                        definition,
                        state.revisions,
                        state.events,
                        state.itemOperations,
                    )
                    .firstOrNull()
            if (openOneOff != null) return@let openOneOff

            val today = now.atZone(FAMILY_ZONE).toLocalDate()
            val first = maxOf(today, definition.start)
            val upcoming =
                if (definition.active) state.futureTaskOccurrences(definition.taskId, now)
                else {
                    val schedule = definition.copy(active = true)
                    val date = schedule.nextDueDate(first)
                    listOfNotNull(date, date?.let { schedule.nextDueDate(it.plusDays(1)) })
                        .flatMap { taskActionOccurrences(state, definition, it) }
                }
            upcoming.firstOrNull {
                it.dueAt > now &&
                    (target.deleting || Schedule.activeCompletions(state.events, it.id).isEmpty())
            }
                ?: definition
                    .takeIf { it.frequency == Frequency.ONCE }
                    ?.let {
                        val dates =
                            listOf(it.start) +
                                state.itemOperations
                                    .filter { operation ->
                                        operation.type == ItemType.TASK &&
                                            operation.itemId == it.taskId &&
                                            operation.action == OperationAction.EDIT &&
                                            operation.scope == OperationScope.SINGLE
                                    }
                                    .mapNotNull { operation -> operation.task?.start }
                        dates.distinct().sortedDescending().firstNotNullOfOrNull { day ->
                            taskActionOccurrences(state, it, day).firstOrNull()
                        }
                    }
        }
}

@Composable
internal fun ItemActionDialog(
    target: ItemActionTarget,
    state: FamilyState,
    vm: FamilyViewModel,
    onDismiss: () -> Unit,
    onEditTask: (TaskEditSelection) -> Unit,
) {
    val formats = rememberDateTimeFormats()
    val now by vm.clock.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    val task = target.task?.revision ?: target.definition
    val next = remember(target) { initialTaskActionOccurrence(target, state, now) }
    var cursor by
        remember(target) {
            mutableStateOf(
                next?.instant
                    ?: (target.appointment?.details?.date
                            ?: task?.start
                            ?: now.atZone(FAMILY_ZONE).toLocalDate())
                        .atStartOfDay(FAMILY_ZONE)
                        .toInstant()
            )
        }
    var previousPages by remember(target) { mutableStateOf(emptyList<Instant>()) }
    var showDateJump by remember(target) { mutableStateOf(false) }
    val date = cursor.atZone(FAMILY_ZONE).toLocalDate()
    var selectedId by remember(target) { mutableStateOf(next?.id) }
    val choices =
        remember(state, task, cursor) {
            task?.let { taskActionChoices(state, it, cursor) }.orEmpty()
        }
    val instances = choices.take(TASK_OCCURRENCE_PAGE_SIZE)
    val selected =
        instances.firstOrNull { it.id == selectedId }
            ?: instances.firstOrNull {
                target.deleting || taskEditBlockReason(it, state.events, now) == null
            }
            ?: instances.firstOrNull()
    val recurring =
        task?.let { definition ->
            state.revisions.any {
                it.taskId == definition.taskId && it.frequency != Frequency.ONCE
            } ||
                state.itemOperations.any {
                    it.itemId == definition.taskId &&
                        it.scope != OperationScope.SINGLE &&
                        it.task?.frequency?.let { value -> value != Frequency.ONCE } == true
                }
        } ?: (target.appointment?.series?.repeat != AppointmentRepeat.ONCE)
    var scope by
        remember(target) {
            mutableStateOf(
                if (recurring && target.definition != null && target.deleting) OperationScope.ALL
                else if (recurring && target.definition?.active == false) OperationScope.FOLLOWING
                else OperationScope.SINGLE
            )
        }
    var confirming by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target) { vm.operationError.value = null }
    val editBlockReason = taskEditBlockReason(selected, state.events, now, scope)
    val editable = editBlockReason == null
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (target.deleting) text(TextKey.DELETE) else text(TextKey.EDIT_TASK)) },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    task?.title ?: target.appointment?.details?.title.orEmpty(),
                    fontWeight = FontWeight.Bold,
                )
                if (recurring)
                    OperationScope.entries
                        .filter { target.deleting || it != OperationScope.ALL }
                        .forEach { value ->
                            FilterChip(
                                scope == value,
                                {
                                    scope = value
                                    confirming = false
                                },
                                label = { Text(scopeLabel(value)) },
                            )
                        }
                if (task != null && scope != OperationScope.ALL) {
                    if (recurring) {
                        Text(
                            text(TextKey.WHICH_OCCURRENCE),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            if (target.deleting)
                                text(
                                    TextKey.SELECT_THE_DATE_AND_TIME_OF_THE_ENTRY_YOU_WANT_TO_REMOVE
                                )
                            else
                                text(
                                    TextKey
                                        .SELECT_THE_OCCURRENCE_YOU_WANT_TO_CHANGE_YOU_CAN_SET_THE_NEW_DATE_AFTERW
                                ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TaskOccurrenceChoices(
                            instances,
                            selected?.id,
                            state,
                            now,
                            target.deleting,
                            !busy,
                            scope = scope,
                        ) {
                            selectedId = it.id
                            confirming = false
                        }
                        if (instances.isEmpty())
                            Text(text(TextKey.THERE_ARE_NO_OCCURRENCES_FROM_THIS_DATE_ONWARD))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                enabled = !busy && previousPages.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    cursor = previousPages.last()
                                    previousPages = previousPages.dropLast(1)
                                    selectedId = null
                                    confirming = false
                                },
                            ) {
                                Icon(Icons.Default.ChevronLeft, null)
                                Text(text(TextKey.BACK))
                            }
                            OutlinedButton(
                                enabled = !busy && choices.size > TASK_OCCURRENCE_PAGE_SIZE,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    previousPages = previousPages + cursor
                                    cursor = instances.last().instant.plusNanos(1)
                                    selectedId = null
                                    confirming = false
                                },
                            ) {
                                Text(text(TextKey.MORE_196A0A))
                                Icon(Icons.Default.ChevronRight, null)
                            }
                        }
                        TextButton(onClick = { showDateJump = !showDateJump }, enabled = !busy) {
                            Text(
                                if (showDateJump) text(TextKey.CLOSE_DATE_SEARCH)
                                else text(TextKey.JUMP_TO_ANOTHER_DATE)
                            )
                        }
                        if (showDateJump)
                            DatePickerField(
                                text(TextKey.SHOW_OCCURRENCES_FROM),
                                date,
                                { chosen ->
                                    chosen?.let {
                                        previousPages = previousPages + cursor
                                        cursor = it.atStartOfDay(FAMILY_ZONE).toInstant()
                                        selectedId = null
                                        confirming = false
                                        showDateJump = false
                                    }
                                },
                                enabled = !busy,
                            )
                    } else {
                        selected?.let {
                            Text(
                                "${formats.fullDate(it.date)} · ${formats.taskTime(it)}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        if (!target.deleting)
                            Text(
                                text(
                                    if (scope == OperationScope.SINGLE)
                                        TextKey.SINGLE_TASK_RESCHEDULING_HELP
                                    else TextKey.YOU_CAN_CHANGE_THE_DATE_AND_TIME_IN_THE_NEXT_STEP
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        if (selected == null) Text(text(TextKey.THERE_IS_NO_VISIBLE_OCCURRENCE))
                    }
                }
                target.appointment?.let { appointment ->
                    Text(
                        "${formats.fullDate(appointment.details.date)} · ${if (appointment.details.allDay) text(TextKey.ALL_DAY) else formats.time(appointment.details.startTime)}"
                    )
                    if (scope == OperationScope.FOLLOWING)
                        Text(
                            text(
                                TextKey.FROM_ORIGINAL_APPOINTMENT,
                                formats.date(appointment.originalDate),
                                formats.time(appointment.originTime),
                            )
                        )
                }
                if (!target.deleting && editBlockReason != null)
                    Text(editBlockReason, color = MaterialTheme.colorScheme.error)
                if (state.error != null) Text(state.error, color = MaterialTheme.colorScheme.error)
                else if (state.fromCache)
                    Text(text(TextKey.SAVING_REQUIRES_A_CURRENT_SERVER_CONNECTION))
                if (target.deleting)
                    Text(
                        if (confirming)
                            text(
                                TextKey
                                    .DELETE_CONFIRMATIONS_AND_HISTORY_ARE_PRESERVED_YOU_CAN_UNDO_THE_DELETION,
                                scopeLabel(scope),
                            )
                        else
                            text(
                                TextKey
                                    .PAST_OR_CONFIRMED_ENTRIES_CAN_ALSO_BE_REMOVED_FROM_THE_OVERVIEW_THEIR_HI
                            )
                    )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                colors =
                    ButtonDefaults.textButtonColors(
                        contentColor =
                            if (target.deleting) StatusColors.error else AppTheme.colors.primary
                    ),
                enabled =
                    !busy &&
                        (if (!target.deleting) editable
                        else
                            !state.fromCache &&
                                state.error == null &&
                                (scope == OperationScope.ALL ||
                                    selected != null ||
                                    target.appointment != null)),
                onClick = {
                    if (!target.deleting) {
                        selected?.let {
                            onEditTask(TaskEditSelection(it, scope, target.expectedVersion))
                        }
                        return@TextButton
                    }
                    if (!confirming) {
                        confirming = true
                        return@TextButton
                    }
                    val operation =
                        if (target.appointment != null)
                            appointmentOperation(
                                state,
                                target.appointment,
                                scope,
                                OperationAction.DELETE,
                            )
                        else {
                            val anchor =
                                selected
                                    ?: task?.let { definition ->
                                        val source =
                                            state.revisions.first { it.taskId == definition.taskId }
                                        Occurrence(
                                            definition,
                                            date,
                                            definition.slotTimes.first(),
                                            sourceRevisionId = source.id,
                                        )
                                    }
                            anchor?.let {
                                taskOperation(
                                    it,
                                    if (recurring) scope else OperationScope.SINGLE,
                                    OperationAction.DELETE,
                                )
                            }
                        }
                    operation?.let { vm.applyOperation(it, target.expectedVersion, onDismiss) }
                },
            ) {
                Text(
                    if (busy) text(TextKey.SAVING)
                    else if (!target.deleting) text(TextKey.CONTINUE)
                    else if (confirming) text(TextKey.YES_DELETE) else text(TextKey.DELETE_F4B324)
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(text(TextKey.CANCEL)) }
        },
    )
}

internal fun scopeLabel(scope: OperationScope): String =
    when (scope) {
        OperationScope.SINGLE -> text(TextKey.ONLY_THIS_OCCURRENCE)
        OperationScope.FOLLOWING -> text(TextKey.THIS_AND_ALL_FOLLOWING_OCCURRENCES)
        OperationScope.ALL -> text(TextKey.ENTIRE_SERIES)
    }

@Composable
internal fun TrashScreen(state: FamilyState, vm: FamilyViewModel) {
    val formats = rememberDateTimeFormats()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.operationError.collectAsStateWithLifecycle()
    var restoring by remember { mutableStateOf<ItemOperation?>(null) }
    val listError by vm.listError.collectAsStateWithLifecycle()
    var restoringList by remember { mutableStateOf<FamilyListItem?>(null) }
    LaunchedEffect(Unit) { vm.operationError.value = null }
    val deleted = activeDeletions(state.itemOperations).sortedByDescending { it.createdMillis }
    androidx.compose.foundation.lazy.LazyColumn(
        contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 80.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text(TextKey.TRASH),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        item {
            Text(
                text(
                    TextKey.DELETED_OCCURRENCES_AND_SERIES_CONFIRMATIONS_HISTORY_AND_STATISTICS_ARE
                )
            )
        }
        if (deleted.isEmpty() && state.listItems.none { it.deleted })
            item { Text(text(TextKey.THERE_IS_NOTHING_IN_TRASH_YET)) }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        items(deleted, key = { it.id }) { item ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = AppTheme.colors.background),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.title, fontWeight = FontWeight.Bold)
                    Text(
                        (if (item.type == ItemType.TASK) text(TextKey.TASK)
                        else text(TextKey.APPOINTMENT)) + " · " + scopeLabel(item.scope)
                    )
                    if (item.scope != OperationScope.ALL)
                        Text("${formats.date(item.anchorDate)} · ${formats.time(item.anchorTime)}")
                    Text(
                        "${item.authorName} · ${formats.timestamp(Instant.ofEpochMilli(item.createdMillis))}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(
                        onClick = { restoring = item },
                        enabled = !busy && !state.fromCache && state.error == null,
                    ) {
                        Icon(Icons.Default.Restore, null)
                        Spacer(Modifier.width(8.dp))
                        Text(text(TextKey.RESTORE))
                    }
                }
            }
        }
        items(state.listItems.filter { it.deleted }, key = { "list:${it.id}" }) { item ->
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = AppTheme.colors.background),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.title, fontWeight = FontWeight.Bold)
                    Text(listTitle(item.kind))
                    OutlinedButton(
                        enabled =
                            !busy && !state.fromCache && !state.pending && state.error == null,
                        onClick = {
                            vm.listError.value = null
                            restoringList = item
                        },
                    ) {
                        Text(text(TextKey.RESTORE))
                    }
                }
            }
        }
        item { EndOfPageFooter(IllustrationRole.BRAND) }
    }
    restoringList?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!busy) restoringList = null },
            title = { Text(text(TextKey.RESTORE_ABD462)) },
            text = {
                Column {
                    Text(
                        text(
                            TextKey.BECOMES_VISIBLE_AGAIN_WITH_ITS_CURRENT_PURCHASE_STATUS,
                            item.title,
                        )
                    )
                    listError?.let { Text(it, color = StatusColors.error) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && !state.fromCache && !state.pending,
                    onClick = {
                        vm.changeListItem(item, ListAction.RESTORED) { restoringList = null }
                    },
                ) {
                    Text(text(TextKey.RESTORE))
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { restoringList = null }) {
                    Text(text(TextKey.CANCEL))
                }
            },
        )
    }
    restoring?.let { deletion ->
        AlertDialog(
            onDismissRequest = { if (!busy) restoring = null },
            title = { Text(text(TextKey.RESTORE_ABD462)) },
            text = {
                Text(
                    text(
                        TextKey
                            .BECOMES_VISIBLE_AGAIN_USING_THE_CURRENT_SCHEDULE_NEWER_CHANGES_AND_OTHER,
                        deletion.title,
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        vm.applyOperation(
                            deletion.copy(
                                id = UUID.randomUUID().toString(),
                                action = OperationAction.RESTORE,
                                restoresId = deletion.id,
                                task = null,
                                appointment = null,
                            ),
                            state.version(deletion.type, deletion.itemId),
                        ) {
                            restoring = null
                            if (
                                deleted.any {
                                    it.id != deletion.id && deletionsOverlap(it, deletion)
                                }
                            )
                                vm.message.value =
                                    text(TextKey.RESTORED_ANOTHER_DELETION_STILL_HIDES_SOME_PARTS)
                        }
                    },
                ) {
                    Text(text(TextKey.RESTORE))
                }
            },
            dismissButton = {
                TextButton(onClick = { restoring = null }, enabled = !busy) {
                    Text(text(TextKey.CANCEL))
                }
            },
        )
    }
}
