package legit.app.state

import legit.core.git.Head
import legit.core.git.Ref
import legit.core.git.RefKind

/** The branches and tags left out of a repository's graph. */
data class Hidden(
    /** Whole lists that are hidden, including anything added to them later: every local branch, one remote's, or every tag. */
    val groups: Set<String> = emptySet(),
    /** Full names that are the opposite of the rest of their list. */
    val exceptions: Set<String> = emptySet(),
) {
    operator fun contains(ref: Ref): Boolean = (ref.group in groups) != (ref.fullName in exceptions)

    private fun with(refs: List<Ref>, isHidden: Boolean): Hidden {
        val names = refs.map { it.fullName }.toSet()
        val exceptional = refs.filter { (it.group in groups) != isHidden }.map { it.fullName }

        return copy(exceptions = exceptions - names + exceptional)
    }

    /** Hides or shows one. A branch takes its copies on remotes with it, as they'd keep its commits in the graph. */
    fun with(ref: Ref, all: List<Ref>, isHidden: Boolean): Hidden =
        with(if (ref.kind == RefKind.Local) ref.copies(all) else listOf(ref), isHidden)

    /** Hides or shows a whole list, apart from the current branch, which always shows. */
    fun withGroup(refs: List<Ref>, head: Head, isHidden: Boolean): Hidden {
        val group = refs.firstOrNull()?.group ?: return this
        val kept = refs.filter { isHidden && it.isCurrent(head) }.map { it.fullName }

        return Hidden(
            groups = if (isHidden) groups + group else groups - group,
            exceptions = exceptions.filter { !it.startsWith(group) }.toSet() + kept,
        )
    }

    /** Forgets anything that's gone, so a new branch with its name isn't hidden, and brings back the current branch. */
    fun tidy(all: List<Ref>, head: Head): Hidden {
        if (groups.isEmpty() && exceptions.isEmpty()) return this

        val left = copy(exceptions = exceptions intersect all.map { it.fullName }.toSet())
        val current = all.find { it.isCurrent(head) }

        return if (current != null && current in left) left.with(current, all, isHidden = false) else left
    }

    /** One name to a line. Only a list's name ends with a slash. */
    fun save(): String = (groups + exceptions).sorted().joinToString("\n")

    companion object {
        fun parse(saved: String): Hidden {
            val (groups, exceptions) = saved.split('\n').filter { it.isNotEmpty() }.partition { it.endsWith('/') }

            return Hidden(groups.toSet(), exceptions.toSet())
        }

        /** Hides everything but [ref], the branch the others are merged into, and the current one. */
        fun allBut(ref: Ref, all: List<Ref>, head: Head): Hidden {
            // Git doesn't always know which that is.
            val main = all.filter { it.isDefault }.map { it.name }.ifEmpty { listOf("main", "master") }
            val names = main + ref.name + listOfNotNull(head.branch)

            return Hidden(all.map { it.group }.toSet()).with(all.filter { it.isBranch && it.name in names }, isHidden = false)
        }

        private val Ref.group: String get() = fullName.removeSuffix(name)

        private fun Ref.isCurrent(head: Head) = kind == RefKind.Local && name == head.branch

        /** This branch and every copy of it. */
        private fun Ref.copies(all: List<Ref>): List<Ref> = all.filter { it.isBranch && it.name == name }
    }
}
