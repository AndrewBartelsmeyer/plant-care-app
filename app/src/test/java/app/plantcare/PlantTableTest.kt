package app.plantcare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class PlantTableTest {
    private val pothos = Plant("11111111-aaaa", "Pothos, \"Neon\"", "Kitchen", LocalDate.of(2026, 3, 4), "When dry\nabout weekly", 7,
        "=Monthly", LocalDate.of(2026, 2, 1), 30, "abc-1.jpg", "6 in, \"clay\"")
    private val bare = Plant("22222222-bbbb", "Aloë", "", null, "", null, "", null, null)

    @Test fun csvRoundTrip() = assertEquals(listOf(pothos, bare), PlantTable.fromCsv(PlantTable.toCsv(listOf(pothos, bare))))

    @Test fun csvNeutralisesFormulas() = assertTrue("'=Monthly" in PlantTable.toCsv(listOf(pothos)))

    @Test fun readsSomeoneElsesSheet() {
        val csv = "Room,Plant,Last Watered,Days since water,Water Instructions,Water Interval,Fertilizer instructions,Last Fertilized,Photo,Pot size\r\n" +
            "Den,Fern,12/25/25,3,Keep moist,7 days,Monthly,1/2/26,https://drive.google.com/x,6 in clay\r\n,,,,,,,,,\r\n"
        val p = PlantTable.fromCsv(csv, Locale.UK).single()
        assertEquals("Fern", p.name)
        assertEquals("Den", p.room)
        assertEquals(LocalDate.of(2025, 12, 25), p.lastWatered)
        assertEquals(LocalDate.of(2026, 1, 2), p.lastFertilized) // 12/25 shows the file is month-first
        assertEquals(7, p.waterIntervalDays)
        assertEquals("", p.photo)
        assertEquals("6 in clay", p.potDetails)
    }

    @Test fun semicolonsAndTitleRow() =
        assertEquals("Fern", PlantTable.fromCsv("My plants;;\nPlant;Room;Location\nFern;Den;x").single().name)

    @Test fun ambiguousDatesFollowRegion() {
        assertTrue(PlantTable.isDayFirst(listOf("3/4/2026"), Locale.UK))
        assertFalse(PlantTable.isDayFirst(listOf("3/4/2026"), Locale.US))
        assertTrue(PlantTable.isDayFirst(listOf("3/4/2026", "25/4/2026"), Locale.US))
        assertNull(PlantTable.parseDate("31/2/2026", true))
        assertEquals(LocalDate.of(2026, 3, 4), PlantTable.parseDate("Mar 4, 2026", false))
    }

    @Test fun copiedRowsGetTheirOwnId() {
        val rows = listOf(listOf("Plant", "Plant ID"), listOf("A", "12345678"), listOf("B", "12345678"))
        val (a, b) = PlantTable.parse(rows)
        assertEquals("12345678", a.id)
        assertNotEquals(a.id, b.id)
    }

    @Test fun rejectsUnsafePhotoNames() {
        val rows = listOf(listOf("Plant", "Photo file"), listOf("A", "../../databases/plants.db"))
        assertEquals("", PlantTable.parse(rows).single().photo)
    }

    @Test fun needsAPlantColumn() {
        assertThrows(ImportException::class.java) { PlantTable.fromCsv("a,b\n1,2") }
    }
}
