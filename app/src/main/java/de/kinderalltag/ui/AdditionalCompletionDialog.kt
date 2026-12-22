package de.kinderalltag.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.kinderalltag.data.*
import de.kinderalltag.domain.*
import de.kinderalltag.text.*
import java.time.*
import java.util.UUID

@Composable
internal fun AdditionalCompletionDialog(
    task: TaskRevision,
    state: FamilyState,
    now: Instant,
    onDismiss: () -> Unit,
    onSave: (Occurrence, String) -> Unit,
) {
    val today = now.atZone(FAMILY_ZONE).toLocalDate()
    var date by rememberSaveable(task.taskId) { mutableStateOf(today) }
    var time by
        rememberSaveable(task.taskId) {
            mutableStateOf(now.atZone(FAMILY_ZONE).toLocalTime().withSecond(0).withNano(0))
        }
    var parentId by rememberSaveable(task.taskId) { mutableStateOf(state.uid) }
    val token = rememberSaveable(task.taskId) { UUID.randomUUID().toString() }
    val sourceId = state.revisions.firstOrNull { it.taskId == task.taskId }?.id
    val valid =
        sourceId != null &&
            date.atTime(time).atZone(FAMILY_ZONE).toInstant() <= now &&
            state.parents.any { it.id == parentId } &&
            state.error == null &&
            state.authorized &&
            state.children.none { it.id == task.childId && it.archived } &&
            activeDeletions(state.itemOperations).none {
                it.type == ItemType.TASK &&
                    it.itemId == task.taskId &&
                    it.scope == OperationScope.ALL
            }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text(TextKey.ADDITIONAL_TASK_COMPLETION)) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(task.title, style = MaterialTheme.typography.titleMedium)
                Text(text(TextKey.ADDITIONAL_TASK_COMPLETION_HELP))
                DatePickerField(
                    text(TextKey.DATE),
                    date,
                    { it?.let { value -> date = value } },
                    maxDate = today,
                )
                TimePickerField(text(TextKey.TIME), time, { time = it })
                if (date.atTime(time).atZone(FAMILY_ZONE).toInstant() > now)
                    Text(
                        text(TextKey.ADDITIONAL_TASK_COMPLETION_PAST_ONLY),
                        color = MaterialTheme.colorScheme.error,
                    )
                Text(text(TextKey.COMPLETED_BY), style = MaterialTheme.typography.titleSmall)
                state.parents.forEach { parent ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(parentId == parent.id, { parentId = parent.id })
                        TextButton(onClick = { parentId = parent.id }) { Text(parent.name) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onSave(
                        additionalTaskCompletion(
                            task,
                            requireNotNull(sourceId),
                            date,
                            time,
                            token,
                            now,
                        ),
                        requireNotNull(parentId),
                    )
                },
            ) {
                Text(text(TextKey.MARK_AS_COMPLETED))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(text(TextKey.CANCEL)) } },
    )
}
