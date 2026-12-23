package legit.core.graph

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GraphTest {
    private class Node(override val id: String, vararg parents: String, override val isLoose: Boolean = false) : GraphNode {
        override val parents = parents.toList()
    }

    @Test
    fun straightLine() {
        val result: GraphLayout

        // 1. Setup
        run { }

        // 2. Test
        run {
            result = layOutGraph(listOf(Node("c", "b"), Node("b", "a"), Node("a")))
        }

        // 3. Assert
        run {
            assertEquals(1, result.laneCount)
            assertEquals(listOf(0, 0, 0), result.rows.map { it.lane })
            assertEquals(1, result.rows.map { it.line }.distinct().size)
            assertEquals(listOf(1, 2, 1), result.rows.map { it.segments.size })
        }
    }

    @Test
    fun mergeOpensLaneAndClosesIt() {
        val result: GraphLayout

        // 1. Setup
        run { }

        // 2. Test
        run {
            result = layOutGraph(listOf(Node("m", "b", "x"), Node("x", "a"), Node("b", "a"), Node("a")))
        }

        // 3. Assert
        run {
            assertEquals(listOf(0, 1, 0, 1), result.rows.map { it.lane })
            assertEquals(2, result.laneCount)
            assertTrue(result.rows[0].colour != result.rows[1].colour)
            // The main line joined the branch's lane, as that was already waiting for the same commit.
            assertEquals(1, result.rows[3].segments.size)
        }
    }

    @Test
    fun tracesABranchToWhereItStarted() {
        // main: m, b, a. The branch: x, which started from a.
        val nodes = listOf(Node("m", "b", "x"), Node("x", "a"), Node("b", "a"), Node("a", "z"), Node("z"))
        val branch: List<Int>
        val main: List<Int>
        val commits: List<Int>

        // 1. Setup
        run { }

        // 2. Test
        run {
            val layout = layOutGraph(nodes)

            fun count(trace: Trace) = layout.rows.mapIndexed { index, row -> row.segments.count { trace.contains(it, index) } }

            branch = count(layout.trace(layout.rows[1].line))
            main = count(layout.trace(layout.rows[0].line))
            commits = layout.rows.indices.filter { layout.rows[it] in layout.trace(layout.rows[1].line) }
        }

        // 3. Assert
        run {
            // The branch keeps its lane down to a, which main joined, so main shares its last row.
            assertEquals(listOf(1, 2, 1, 2, 1), branch)
            assertEquals(listOf(1, 1, 2, 1, 0), main)
            assertEquals(listOf(1, 3, 4), commits)
        }
    }

    @Test
    fun uncommittedChangesAreDashedDownToTheirCommit() {
        val result: GraphLayout

        // 1. Setup
        run { }

        // 2. Test
        run {
            result = layOutGraph(listOf(Node("wip", "a", isLoose = true), Node("b", "a"), Node("a")))
        }

        // 3. Assert
        run {
            assertTrue(result.rows[0].segments.single().isDashed)
            assertEquals(1, result.rows[1].lane)
            // A real commit has joined the line by the last row, so it's no longer dashed.
            assertEquals(false, result.rows[2].segments.single().isDashed)
        }
    }

    @Test
    fun everyLineIsUnbroken() {
        val nodes: List<Node>
        val result: GraphLayout

        // 1. Setup
        run {
            val random = kotlin.random.Random(7)

            nodes = List(2_000) { index ->
                val parents = List(if (random.nextInt(4) == 0) 2 else 1) { index + 1 + random.nextInt(12) }
                    .filter { it < 2_000 }.distinct().map { "$it" }

                Node("$index", *parents.toTypedArray())
            }
        }

        // 2. Test
        run {
            result = layOutGraph(nodes)
        }

        // 3. Assert
        run {
            result.rows.zipWithNext().forEach { (upper, lower) ->
                val leaving = upper.segments.filter { it.to == Level.Bottom }.map { it.toLane }.toSet()
                val arriving = lower.segments.filter { it.from == Level.Top }.map { it.fromLane }.toSet()

                assertEquals(leaving, arriving)
            }

            nodes.zip(result.rows).forEach { (node, row) ->
                assertEquals(node.parents.size, row.segments.count { it.from == Level.Dot })
                assertTrue(row.segments.filter { it.to == Level.Dot }.all { it.toLane == row.lane })
            }
        }
    }
}
