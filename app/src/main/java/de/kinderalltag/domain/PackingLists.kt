package de.kinderalltag.domain

import de.kinderalltag.text.*

private const val MAX_PACKING_TEXT_LENGTH = 120
private const val MAX_PACKING_ITEMS = 100

internal fun packingName(input: String): String =
    input.trim().also {
        requireLocalized(
            it.characterCount() in 1..MAX_PACKING_TEXT_LENGTH && !it.containsLineBreak()
        ) {
            message(TextKey.PACKING_NAME_LENGTH)
        }
    }

internal fun packingItems(input: String): List<String> =
    input
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toList()
        .also(::validatePackingItems)

private fun String.characterCount() = codePointCount(0, length)

private fun String.containsLineBreak() = '\r' in this || '\n' in this

private fun validatePackingItems(items: List<String>) {
    requireLocalized(items.size in 1..MAX_PACKING_ITEMS) { message(TextKey.PACKING_ITEM_COUNT) }
    requireLocalized(
        items.all {
            it.isNotBlank() &&
                it.characterCount() <= MAX_PACKING_TEXT_LENGTH &&
                !it.containsLineBreak()
        }
    ) {
        message(TextKey.PACKING_ITEM_LENGTH)
    }
    requireLocalized(items.toSet().size == items.size) { message(TextKey.PACKING_DUPLICATE_ITEMS) }
}

data class PackingTemplate(
    val id: String,
    val name: String,
    val items: List<String>,
    val version: Long = 0,
) {
    internal fun validate() {
        packingName(name)
        validatePackingItems(items)
        require(version >= 0)
    }

    internal fun start(id: String, outingName: String, startedMillis: Long): PackingOuting =
        PackingOuting(id, packingName(outingName), name, items.toList(), startedMillis)
}

data class PackingOuting(
    val id: String,
    val name: String,
    val templateName: String,
    val items: List<String>,
    val startedMillis: Long,
    val checkedItems: Set<String> = emptySet(),
    val archived: Boolean = false,
) {
    internal fun validate() {
        packingName(name)
        packingName(templateName)
        validatePackingItems(items)
        require(startedMillis > 0 && items.containsAll(checkedItems))
    }
}
