package de.kinderalltag.domain

/** Only explicitly changed shared fields override older per-occurrence customizations. */
fun changedSeriesFields(before: TaskRevision, after: TaskRevision): Set<String> = buildSet {
    if (before.title != after.title) add("title")
    if (before.notes != after.notes) add("notes")
    if (before.childId != after.childId) add("childId")
    if (before.responsibleParentId != after.responsibleParentId) add("responsibleParentId")
}
