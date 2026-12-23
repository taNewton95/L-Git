package legit.app.state

import legit.core.git.Commit
import legit.core.git.FileStatus
import legit.core.git.Ref
import legit.core.git.RefKind
import legit.core.git.Snapshot
import legit.core.graph.GraphLayout
import legit.core.graph.GraphNode
import legit.core.graph.layOutGraph

/** A line of the graph: a commit or stash, or the uncommitted changes when [commit] is null. */
class HistoryRow(val commit: Commit?, override val parents: List<String>) : GraphNode {
    override val id: String get() = commit?.hash ?: UNCOMMITTED
    override val isLoose: Boolean get() = commit == null || commit.isStash

    companion object {
        const val UNCOMMITTED = "uncommitted"
    }
}

/** A name shown beside a commit. A branch and its copy on the remote share one label when they're at the same commit. */
data class Label(
    val name: String,
    val isLocal: Boolean = false,
    val isRemote: Boolean = false,
    val isTag: Boolean = false,
    /** The current branch. */
    val isCurrent: Boolean = false,
)

/** A [Snapshot] worked out ready for the screen, without what's only on [hidden] branches and tags. */
class RepositoryView(val snapshot: Snapshot, val hidden: Hidden = Hidden()) {
    private val parents: Map<String, List<String>> = snapshot.commits.associate { it.hash to it.parents }
    private val shownRefs: List<Ref> = snapshot.refs.filter { it !in hidden }

    /** How many branches and tags are hidden. */
    val hiddenCount: Int = snapshot.refs.size - shownRefs.size

    private val shownCommits: List<Commit> = if (hiddenCount == 0) snapshot.commits else {
        val kept = reach(shownRefs.map { it.hash } + listOfNotNull(snapshot.head.hash))

        // A stash goes with the commit it was made on.
        snapshot.commits.filter { commit -> if (commit.isStash) commit.parents.all { it in kept } else commit.hash in kept }
    }

    /** The commits, under the uncommitted changes when there are any. */
    val rows: List<HistoryRow> = buildList {
        if (snapshot.workingTree.fileCount > 0) add(HistoryRow(null, listOfNotNull(snapshot.head.hash)))
        shownCommits.mapTo(this) { HistoryRow(it, it.parents) }
    }

    /** How many files have uncommitted changes of each kind. */
    val uncommitted: Map<FileStatus, Int> = snapshot.workingTree.statuses().values.groupingBy { it }.eachCount()

    val graph: GraphLayout = layOutGraph(rows)

    val labels: Map<String, List<Label>> = shownRefs.groupBy { it.hash }.mapValues { (_, refs) -> labelsFor(refs) }

    private val indexes: Map<String, Int> = rows.withIndex().associate { it.value.id to it.index }

    val locals: List<Ref> = snapshot.refs.filter { it.kind == RefKind.Local }.sortedBy { it.name.lowercase() }
    /** The current branch, or null when there isn't one or it has no commits yet. */
    val current: Ref? = locals.find { it.name == snapshot.head.branch }

    val remotes: Map<String, List<Ref>> = snapshot.refs.filter { it.kind == RefKind.Remote }
        .groupBy { it.remote.orEmpty() }.mapValues { (_, refs) -> refs.sortedBy { it.name.lowercase() } }
    val tags: List<Ref> = snapshot.refs.filter { it.kind == RefKind.Tag }.sortedByDescending { it.time }
    /** Leaves out changes waiting on a branch, as those are shown beside it. */
    val stashes: List<Commit> = run {
        val waiting = locals.mapNotNull { snapshot.left[it.name]?.hash }.toSet()

        snapshot.commits.filter { it.isStash && it.hash !in waiting }
    }

    /** What to select when nothing else is: the uncommitted changes, or else the current commit. */
    val start: String? = listOfNotNull(HistoryRow.UNCOMMITTED, snapshot.head.hash).find { it in indexes }
        ?: rows.firstOrNull()?.id

    /** The branch with a name, preferring the one on this computer. */
    fun branch(name: String): Ref? =
        locals.find { it.name == name } ?: remotes.values.firstNotNullOfOrNull { refs -> refs.find { it.name == name } }

    /** The branch or tag that a label beside [commit] stands for, preferring the one on this computer. */
    fun ref(label: Label, commit: String): Ref? {
        val kinds = listOfNotNull(
            RefKind.Local.takeIf { label.isLocal }, RefKind.Remote.takeIf { label.isRemote }, RefKind.Tag.takeIf { label.isTag },
        )

        return snapshot.refs.filter { it.hash == commit && it.name == label.name && it.kind in kinds }
            .minByOrNull { kinds.indexOf(it.kind) }
    }

    /** Every loaded commit the current one builds on, itself included. */
    val history: Set<String> by lazy { reach(listOfNotNull(snapshot.head.hash)) }

    /** Every loaded commit that's on a remote. */
    val pushed: Set<String> by lazy { reach(remotes.values.flatten().map { it.hash }) }

    private fun reach(from: List<String>): Set<String> {
        val found = HashSet<String>()
        val next = ArrayDeque(from)

        while (next.isNotEmpty()) {
            val hash = next.removeLast()

            if (found.add(hash)) parents[hash]?.let { next += it }
        }

        return found
    }

    fun indexOf(id: String): Int? = indexes[id]

    /** Whether a commit has been read, but is only on hidden branches. */
    fun isHidden(id: String): Boolean = id in parents && id !in indexes

    /**
     * Every commit from one row to another, newest first, or null when neither leads to the other. At a merge it stays on
     * the branch that was merged into.
     */
    fun run(one: String, other: String): List<Commit>? {
        val (first, last) = listOf(one, other).map { indexes[it] ?: return null }.sorted()
        val found = mutableListOf<Commit>()
        var index: Int? = first

        // A commit is always above its parents.
        while (index != null && index <= last) {
            found += rows[index].commit?.takeIf { !it.isStash } ?: return null

            if (index == last) return found
            index = rows[index].parents.firstOrNull()?.let { indexes[it] }
        }

        return null
    }

    /** Why the commits in a [run] can't be made into one, or null when they can. */
    fun squashProblem(run: List<Commit>): String? = when {
        current == null -> "Not on a branch"
        run.any { it.hash !in history } -> "Not on the current branch"
        run.any { it.isMerge } -> "Includes a merge"
        run.first().hash in pushed -> "Already pushed"
        run.last().hash in pushed -> "Some are already pushed"
        else -> null
    }

    /**
     * Whether a remote's other branches look to be merged into this one. Git's note of which that is can be missing or out
     * of date, so the usual names count as well.
     */
    fun isDefault(remote: String, branch: String): Boolean = branch == "main" || branch == "master" ||
        snapshot.refs.any { it.isDefault && it.remote == remote && it.name == branch }

    /** The rows whose message, author, hash or labels contain [query]. */
    fun search(query: String): List<Int> = rows.indices.filter { index ->
        val commit = rows[index].commit ?: return@filter false

        commit.subject.contains(query, ignoreCase = true) ||
            commit.author.contains(query, ignoreCase = true) ||
            commit.hash.startsWith(query, ignoreCase = true) ||
            labels[commit.hash].orEmpty().any { it.name.contains(query, ignoreCase = true) }
    }

    private fun labelsFor(refs: List<Ref>): List<Label> {
        val branches = refs.filter { it.kind != RefKind.Tag }.groupBy { it.name }.map { (name, same) ->
            val local = same.any { it.kind == RefKind.Local }

            Label(
                name = name,
                isLocal = local,
                isRemote = same.any { it.kind == RefKind.Remote },
                isCurrent = local && name == snapshot.head.branch,
            )
        }
        val tags = refs.filter { it.kind == RefKind.Tag }.map { Label(it.name, isTag = true) }

        return branches.sortedWith(compareBy({ !it.isCurrent }, { !it.isLocal })) + tags
    }
}
