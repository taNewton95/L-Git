package legit.core.graph

/** Something with a place in the graph: a commit, a stash or the uncommitted changes. Parents come later in the list. */
interface GraphNode {
    val id: String
    val parents: List<String>
    /** Joined to its parent with a dashed line, as it isn't part of the history. */
    val isLoose: Boolean
}

/** Where a line crosses the edge of a row, or meets its dot. */
enum class Level { Top, Dot, Bottom }

/** One piece of a line, within one row. */
data class Segment(
    val fromLane: Int,
    val from: Level,
    val toLane: Int,
    val to: Level,
    val colour: Int,
    /** Shared by every piece of the same branch line, so the whole of it can be picked out. */
    val line: Int,
    val isDashed: Boolean,
)

data class GraphRow(val lane: Int, val colour: Int, val line: Int, val segments: List<Segment>)

/** Where a line ends by joining [line], just under [row]. */
data class Join(val line: Int, val row: Int)

data class GraphLayout(val rows: List<GraphRow>, val laneCount: Int, val joins: Map<Int, Join>) {

    /** Picks out one line, down to the commit it started from even though it shares the last of the way. */
    fun trace(line: Int): Trace {
        val join = joins[line] ?: return Trace(line, -1, IntRange.EMPTY)
        val start = (join.row + 1..rows.lastIndex).firstOrNull { rows[it].line == join.line } ?: rows.lastIndex

        return Trace(line, join.line, join.row + 1..start)
    }
}

/** One line picked out of the graph, along with the part of another one that it shares. */
data class Trace(val line: Int, private val sharedLine: Int, private val sharedRows: IntRange) {

    /** Whether a row's commit is on the line. */
    operator fun contains(row: GraphRow) = row.line == line

    fun contains(segment: Segment, row: Int) =
        segment.line == line || (segment.line == sharedLine && row in sharedRows && segment.from == Level.Top)
}

/** Colours are numbered from 0 up to this, and used in turn. */
const val GRAPH_COLOURS = 8

/**
 * Gives every row a lane and the pieces of line that pass through it.
 *
 * Each lane waits for the next commit on its line. A commit takes the lane waiting for it and hands that lane to its
 * first parent, so a branch keeps its lane and colour. When a parent already has a lane waiting for it, the line joins
 * that one straight away, which keeps the graph narrow.
 */
fun layOutGraph(nodes: List<GraphNode>): GraphLayout {
    val lanes = ArrayList<Lane?>()
    val rows = ArrayList<GraphRow>(nodes.size)
    val joins = HashMap<Int, Join>()
    var colours = 0
    var lines = 0
    var laneCount = 0

    for (node in nodes) {
        val segments = ArrayList<Segment>()
        val waiting = lanes.indexOfFirst { it?.next == node.id }
        val lane: Int
        val colour: Int
        val line: Int

        if (waiting >= 0) {
            lane = waiting
            colour = lanes[waiting]!!.colour
            line = lanes[waiting]!!.line
        } else {
            lane = lanes.firstFree()
            colour = colours++ % GRAPH_COLOURS
            line = lines++
        }

        lanes.forEachIndexed { index, it ->
            if (it == null) return@forEachIndexed

            segments += if (it.next == node.id) {
                Segment(index, Level.Top, lane, Level.Dot, it.colour, it.line, it.isDashed)
            } else {
                Segment(index, Level.Top, index, Level.Bottom, it.colour, it.line, it.isDashed)
            }
        }

        for (index in lanes.indices) if (lanes[index]?.next == node.id) lanes[index] = null

        node.parents.forEachIndexed { index, parent ->
            val isFirst = index == 0
            var to = lanes.indexOfFirst { it?.next == parent }

            if (to < 0) {
                to = if (isFirst) lane else lanes.firstFree(except = lane)
                lanes.setOrGrow(
                    to,
                    Lane(
                        next = parent,
                        colour = if (isFirst) colour else colours++ % GRAPH_COLOURS,
                        line = if (isFirst) line else lines++,
                        isDashed = node.isLoose,
                    ),
                )
            } else if (!node.isLoose) {
                lanes[to] = lanes[to]!!.copy(isDashed = false)
            }

            val joined = lanes[to]!!

            if (isFirst && joined.line != line) joins[line] = Join(joined.line, rows.size)

            segments += Segment(
                fromLane = lane,
                from = Level.Dot,
                toLane = to,
                to = Level.Bottom,
                colour = if (isFirst && to == lane) colour else joined.colour,
                line = if (isFirst) line else joined.line,
                isDashed = node.isLoose,
            )
        }

        while (lanes.isNotEmpty() && lanes.last() == null) lanes.removeAt(lanes.lastIndex)

        rows += GraphRow(lane, colour, line, segments)
        laneCount = maxOf(laneCount, lanes.size, lane + 1)
    }

    return GraphLayout(rows, laneCount, joins)
}

private data class Lane(val next: String, val colour: Int, val line: Int, val isDashed: Boolean)

private fun List<Lane?>.firstFree(except: Int = -1): Int {
    var index = 0
    while (index == except || getOrNull(index) != null) index++
    return index
}

private fun MutableList<Lane?>.setOrGrow(index: Int, lane: Lane) {
    while (size <= index) add(null)
    set(index, lane)
}
