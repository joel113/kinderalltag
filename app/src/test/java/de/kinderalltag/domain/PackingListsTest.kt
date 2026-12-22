package de.kinderalltag.domain

import de.kinderalltag.text.LocalizedArgumentException
import org.junit.Assert.*
import org.junit.Test

class PackingListsTest {
    @Test
    fun `template input is trimmed and blank lines are omitted in order`() {
        assertEquals("Zu Oma", packingName("  Zu Oma  "))
        assertEquals(
            listOf("Zahnbürste", "Buch, Spiel", "Jacke"),
            packingItems(" Zahnbürste\r\n\r\n Buch, Spiel \n Jacke "),
        )
    }

    @Test
    fun `invalid names and items are rejected`() {
        for (invalidName in listOf(" ", "z".repeat(121), "Zu\nOma")) {
            assertThrows(LocalizedArgumentException::class.java) { packingName(invalidName) }
        }
        for (invalidItems in
            listOf(
                "\n ",
                "Zahnbürste\n Zahnbürste ",
                "x".repeat(121),
                (1..101).joinToString("\n"),
            )) {
            assertThrows(LocalizedArgumentException::class.java) { packingItems(invalidItems) }
        }
    }

    @Test
    fun `outings preserve template snapshots and start with independent unchecked items`() {
        val templateItems = mutableListOf("Jacke", "Kuscheltier")
        val template = PackingTemplate("oma", "Zu Oma", templateItems)
        val first = template.start("weekend", " Samstag bei Oma ", 1000)
        val checked = first.copy(checkedItems = setOf("Jacke"))

        templateItems += "Buch"
        val updated = template.copy(name = "Bei Oma")
        val second = updated.start("next-weekend", updated.name, 2000)

        assertEquals("Samstag bei Oma", first.name)
        assertEquals("Zu Oma", first.templateName)
        assertEquals(1000L, first.startedMillis)
        assertEquals(listOf("Jacke", "Kuscheltier"), first.items)
        assertEquals(setOf("Jacke"), checked.checkedItems)
        assertEquals(listOf("Jacke", "Kuscheltier", "Buch"), second.items)
        assertTrue(second.checkedItems.isEmpty())
        assertFalse(second.archived)
    }
}
