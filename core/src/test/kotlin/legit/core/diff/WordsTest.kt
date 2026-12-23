package legit.core.diff

import kotlin.test.Test
import kotlin.test.assertEquals

class WordsTest {

    @Test
    fun compare() {
        val pairs: List<Pair<String, String>>
        val results: List<Pair<String, String>?>

        // 1. Setup
        run {
            pairs = listOf(
                "private async void Send()" to "private async Task Send()",
                "    return total;" to "    return totals;",
                "Add(a, b)" to "Add(a, b, c)",
                "var x = 1;" to "throw new Error(\"no\");",
                "same" to "same",
                "text;\r" to "text;",
            )
        }

        // 2. Test
        run {
            results = pairs.map { (old, new) ->
                compare(old, new)?.let { old.substring(it.first) to new.substring(it.second) }
            }
        }

        // 3. Assert
        run {
            assertEquals(
                listOf("void" to "Task", "total" to "totals", "" to ", c", null, null, "\r" to ""),
                results,
            )
        }
    }

    @Test
    fun markChangesOnlyInEvenPairs() {
        val results: List<List<IntRange?>>

        // 1. Setup
        run { }

        // 2. Test
        run {
            fun removed(text: String) = DiffLine(LineKind.Removed, text, 1, null)
            fun added(text: String) = DiffLine(LineKind.Added, text, null, 1)

            results = listOf(
                listOf(removed("one = 1"), removed("two = 2"), added("one = 3"), added("two = 4")),
                listOf(removed("one = 1"), added("one = 3"), added("two = 4")),
            ).map { lines -> markChanges(lines).map { it.changed } }
        }

        // 3. Assert
        run {
            assertEquals(listOf<IntRange?>(6..6, 6..6, 6..6, 6..6), results[0])
            assertEquals(listOf<IntRange?>(null, null, null), results[1])
        }
    }
}
