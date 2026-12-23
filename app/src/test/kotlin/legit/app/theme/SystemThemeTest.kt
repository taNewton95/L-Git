package legit.app.theme

import kotlin.test.Test
import kotlin.test.assertEquals

class SystemThemeTest {

    @Test
    fun parseColourScheme() {
        val answers: List<String>
        val results: List<Boolean?>

        // 1. Setup
        run {
            answers = listOf("(<<uint32 1>>,)\n", "(<<uint32 2>>,)\n", "(<<uint32 0>>,)\n", "Error: no such interface")
        }

        // 2. Test
        run {
            results = answers.map { parseColourScheme(it) }
        }

        // 3. Assert
        run {
            assertEquals(listOf(true, false, false, null), results)
        }
    }
}
