package legit.core.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChoiceTest {
    private val clash = Part.Clash(listOf("a\n", "b\n"), listOf("c\n"))
    private val parts = listOf(Part.Same(listOf("top\n")), clash, Part.Same(listOf("end")))

    private fun List<Part>.with(choice: Choice) = choose(listOf(choice)).joinToString("")

    @Test
    fun picking() {
        val theirsFirst: Choice
        val texts: List<String>
        val cleared: Choice

        // 1. Setup
        run {}

        // 2. Test
        run {
            theirsFirst = Choice().toggleAll(Side.Theirs, clash).toggle(Side.Ours, 1)
            cleared = theirsFirst.toggle(Side.Ours, 1).toggleAll(Side.Theirs, clash)
            texts = listOf(
                theirsFirst, theirsFirst.swap(), theirsFirst.takeBoth(clash), Choice().takeBoth(clash), Choice.NEITHER,
                theirsFirst.copy(text = "by\nhand"),
            ).map { parts.with(it) }
        }

        // 3. Assert
        run {
            assertEquals(
                listOf(
                    "top\nc\nb\nend", "top\nb\nc\nend", "top\nc\na\nb\nend", "top\na\nb\nc\nend", "top\nend",
                    "top\nby\nhand\nend",
                ),
                texts,
            )
            assertFalse(cleared.isMade)
            assertTrue(Choice.NEITHER.isMade)
        }
    }

    @Test
    fun emptySide() {
        val deleted = Part.Clash(emptyList(), listOf("changed\n"))
        val taken: Choice
        val again: Choice

        // 1. Setup
        run {}

        // 2. Test
        run {
            taken = Choice().toggleAll(Side.Ours, deleted)
            again = taken.toggleAll(Side.Ours, deleted)
        }

        // 3. Assert
        run {
            assertEquals(Choice.NEITHER, taken)
            assertFalse(again.isMade)
            assertEquals(listOf("changed\n"), taken.toggle(Side.Theirs, 0).lines(deleted, "\n"))
        }
    }

    @Test
    fun handWrittenEndings() {
        val windows: List<String>
        val finished: List<String>
        val unfinished: List<String>
        val nothing: List<String>

        // 1. Setup
        run {}

        // 2. Test
        run {
            windows = listOf(Part.Same(listOf("a\r\n")), Part.Clash(listOf("b\r\n"), listOf("c\r\n"))).choose(listOf(Choice(text = "x\ny")))
            finished = listOf(Part.Clash(listOf("b\n"), listOf("c"))).choose(listOf(Choice(text = "x")))
            unfinished = listOf(Part.Clash(listOf("b"), listOf("c"))).choose(listOf(Choice(text = "x\ny")))
            nothing = parts.choose(listOf(Choice(text = "")))
        }

        // 3. Assert
        run {
            assertEquals(listOf("a\r\n", "x\r\n", "y\r\n"), windows)
            assertEquals(listOf("x\n"), finished)
            assertEquals(listOf("x\n", "y"), unfinished)
            assertEquals(listOf("top\n", "end"), nothing)
        }
    }
}
