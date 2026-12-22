package de.kinderalltag.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kinderalltag.data.FamilyState
import de.kinderalltag.domain.PackingOuting
import de.kinderalltag.domain.PackingTemplate
import de.kinderalltag.domain.packingItems
import de.kinderalltag.domain.packingName
import de.kinderalltag.text.*
import java.text.Collator
import java.text.NumberFormat
import java.time.Instant
import java.util.UUID

private enum class PackingDialog {
    NEW_TEMPLATE,
    EDIT_TEMPLATE,
    DELETE_TEMPLATE,
    START,
    ARCHIVE,
}

@Composable
internal fun PackingListsPage(
    state: FamilyState,
    vm: FamilyViewModel,
    busy: Boolean,
    outingId: String?,
    showArchive: Boolean,
    onOpenOuting: (String) -> Unit,
    onOpenArchive: () -> Unit,
    onReturnToOverview: () -> Unit,
) {
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by rememberSaveable { mutableStateOf<PackingDialog?>(null) }
    val error by vm.listError.collectAsStateWithLifecycle()
    val formats = rememberDateTimeFormats()

    fun openDialog(target: PackingDialog, template: PackingTemplate? = null) {
        vm.listError.value = null
        templateId = template?.id
        dialog = target
    }

    fun closeDialog() {
        dialog = null
        templateId = null
        vm.listError.value = null
    }

    val outing = state.packingOutings.firstOrNull { it.id == outingId }
    val template = state.packingTemplates.firstOrNull { it.id == templateId }

    if (outingId != null) {
        PackingOutingPage(
            outing,
            formats,
            busy,
            onArchive = { openDialog(PackingDialog.ARCHIVE) },
            onCheck = { item, checked -> outing?.let { vm.checkPackingItem(it, item, checked) } },
        )
    } else {
        val outings =
            state.packingOutings
                .filter { it.archived == showArchive }
                .sortedWith(
                    compareByDescending<PackingOuting> { it.startedMillis }.thenBy { it.id }
                )
        val templates =
            remember(state.packingTemplates, formats.locale) {
                val alphabet = Collator.getInstance(formats.locale)
                state.packingTemplates.sortedWith(
                    Comparator<PackingTemplate> { first, second ->
                            alphabet.compare(first.name, second.name)
                        }
                        .thenBy { it.id }
                )
            }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PackingHeading(
                        if (showArchive) TextKey.PACKING_ARCHIVE else TextKey.PACKING_ACTIVE
                    )
                    if (!showArchive) {
                        TextButton(onClick = onOpenArchive) { Text(text(TextKey.PACKING_ARCHIVE)) }
                    }
                }
            }
            if (outings.isEmpty()) {
                item {
                    Text(
                        text(
                            if (showArchive) TextKey.PACKING_NO_ARCHIVED
                            else TextKey.PACKING_NO_ACTIVE
                        )
                    )
                }
            }
            items(outings, key = { "outing-" + it.id }) { row ->
                Card(onClick = { onOpenOuting(row.id) }, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(row.name, style = MaterialTheme.typography.titleMedium)
                        PackingOutingSummary(row, formats)
                    }
                }
            }
            if (!showArchive) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PackingHeading(TextKey.PACKING_TEMPLATES)
                        TextButton(
                            onClick = { openDialog(PackingDialog.NEW_TEMPLATE) },
                            enabled = !busy,
                        ) {
                            Text(text(TextKey.PACKING_NEW_TEMPLATE))
                        }
                    }
                }
                if (templates.isEmpty()) item { Text(text(TextKey.PACKING_NO_TEMPLATES)) }
                items(templates, key = { "template-" + it.id }) { row ->
                    PackingTemplateCard(
                        row,
                        busy,
                        onStart = { openDialog(PackingDialog.START, row) },
                        onEdit = { openDialog(PackingDialog.EDIT_TEMPLATE, row) },
                        onDelete = { openDialog(PackingDialog.DELETE_TEMPLATE, row) },
                    )
                }
            }
        }
    }

    val dismiss = { if (!busy) closeDialog() }
    when (dialog) {
        PackingDialog.NEW_TEMPLATE,
        PackingDialog.EDIT_TEMPLATE -> {
            if (dialog == PackingDialog.NEW_TEMPLATE || template != null) {
                key(template?.id) {
                    PackingTemplateDialog(template, busy, error, dismiss) { draft ->
                        vm.savePackingTemplate(draft, template == null, ::closeDialog)
                    }
                }
            }
        }
        PackingDialog.START ->
            if (template != null) {
                PackingStartDialog(template, error, dismiss) { name ->
                    vm.startPackingOuting(template, name)?.let {
                        onOpenOuting(it)
                        closeDialog()
                    }
                }
            }
        PackingDialog.DELETE_TEMPLATE ->
            if (template != null) {
                val version = rememberSaveable(template.id) { template.version }
                PackingConfirmDialog(
                    TextKey.PACKING_DELETE_TEMPLATE,
                    TextKey.PACKING_DELETE_TEMPLATE_HELP,
                    TextKey.DELETE,
                    busy,
                    error,
                    dismiss,
                ) {
                    vm.deletePackingTemplate(template.copy(version = version), ::closeDialog)
                }
            }
        PackingDialog.ARCHIVE ->
            if (outing?.archived == false) {
                PackingConfirmDialog(
                    TextKey.PACKING_ARCHIVE_OUTING,
                    TextKey.PACKING_ARCHIVE_HELP,
                    TextKey.ARCHIVE,
                    busy,
                    error,
                    dismiss,
                ) {
                    vm.archivePackingOuting(outing) {
                        closeDialog()
                        onReturnToOverview()
                    }
                }
            }
        null -> Unit
    }
}

@Composable
private fun PackingHeading(key: TextKey) {
    Text(text(key), style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun PackingOutingSummary(outing: PackingOuting, formats: DateTimeFormats) {
    Text(
        formats.timestamp(Instant.ofEpochMilli(outing.startedMillis)),
        style = MaterialTheme.typography.bodyMedium,
    )
    val numbers = remember(formats.locale) { NumberFormat.getIntegerInstance(formats.locale) }
    Text(
        text(
            TextKey.PACKING_PROGRESS,
            numbers.format(outing.checkedItems.size),
            numbers.format(outing.items.size),
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun PackingOutingPage(
    outing: PackingOuting?,
    formats: DateTimeFormats,
    busy: Boolean,
    onArchive: () -> Unit,
    onCheck: (String, Boolean) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        if (outing == null) {
            item { Text(text(TextKey.PACKING_NOT_AVAILABLE)) }
        } else {
            item {
                Column(
                    Modifier.padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(outing.name, style = MaterialTheme.typography.headlineSmall)
                    if (outing.name != outing.templateName) {
                        Text(text(TextKey.PACKING_FROM_TEMPLATE, outing.templateName))
                    }
                    PackingOutingSummary(outing, formats)
                }
            }
            items(outing.items, key = { it }) { label ->
                val checked = label in outing.checkedItems
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(checked, enabled = !outing.archived, role = Role.Checkbox) {
                            onCheck(label, it)
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked, onCheckedChange = null, enabled = !outing.archived)
                    Text(label)
                }
                HorizontalDivider()
            }
            if (!outing.archived) {
                item {
                    TextButton(onClick = onArchive, enabled = !busy) { Text(text(TextKey.ARCHIVE)) }
                }
            }
        }
    }
}

@Composable
private fun PackingTemplateCard(
    template: PackingTemplate,
    busy: Boolean,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    template.name,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Box {
                    IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                        Icon(Icons.Default.MoreVert, contentDescription = text(TextKey.MORE_196A0A))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(text(TextKey.EDIT)) },
                            onClick = {
                                menuOpen = false
                                onEdit()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(text(TextKey.DELETE)) },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
            TextButton(onClick = onStart, enabled = !busy) { Text(text(TextKey.PACKING_START)) }
        }
    }
}

@Composable
private fun PackingTemplateDialog(
    template: PackingTemplate?,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (PackingTemplate) -> Unit,
) {
    val id = rememberSaveable { template?.id ?: UUID.randomUUID().toString() }
    val version = rememberSaveable { template?.version ?: 0L }
    var name by rememberSaveable { mutableStateOf(template?.name.orEmpty()) }
    var labels by rememberSaveable { mutableStateOf(template?.items?.joinToString("\n").orEmpty()) }
    var validation by rememberSaveable { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text(
                    if (template == null) TextKey.PACKING_NEW_TEMPLATE
                    else TextKey.PACKING_EDIT_TEMPLATE
                )
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    name,
                    {
                        name = it
                        validation = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text(TextKey.NAME)) },
                    singleLine = true,
                    enabled = !busy,
                )
                OutlinedTextField(
                    labels,
                    {
                        labels = it
                        validation = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text(TextKey.PACKING_ITEMS)) },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !busy,
                )
                PackingError(validation ?: error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    try {
                        validation = null
                        onSave(
                            PackingTemplate(id, packingName(name), packingItems(labels), version)
                        )
                    } catch (e: LocalizedArgumentException) {
                        validation = e.message
                    }
                },
            ) {
                Text(text(TextKey.SAVE))
            }
        },
        dismissButton = { PackingCancel(busy, onDismiss) },
    )
}

@Composable
private fun PackingStartDialog(
    template: PackingTemplate,
    error: String?,
    onDismiss: () -> Unit,
    onStart: (String) -> Unit,
) {
    var name by rememberSaveable(template.id) { mutableStateOf(template.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text(TextKey.PACKING_START)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text(TextKey.PACKING_OUTING_NAME)) },
                    singleLine = true,
                )
                PackingError(error)
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(name) }) { Text(text(TextKey.PACKING_START)) }
        },
        dismissButton = { PackingCancel(false, onDismiss) },
    )
}

@Composable
private fun PackingConfirmDialog(
    title: TextKey,
    description: TextKey,
    action: TextKey,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text(title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text(description))
                PackingError(error)
            }
        },
        confirmButton = { TextButton(onClick = confirm, enabled = !busy) { Text(text(action)) } },
        dismissButton = { PackingCancel(busy, onDismiss) },
    )
}

@Composable
private fun PackingCancel(busy: Boolean, onDismiss: () -> Unit) {
    TextButton(onClick = onDismiss, enabled = !busy) { Text(text(TextKey.CANCEL)) }
}

@Composable
private fun PackingError(error: String?) {
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
}
