package legit.core.git

import java.time.Instant

private const val FIELD = '\u001f'
private const val NUL = '\u0000'

/** `git log` format read by [parseCommits]. The body comes last, as it's the only part that can hold anything. */
internal const val COMMIT_FORMAT = "%H%x1f%P%x1f%an%x1f%ae%x1f%ct%x1f%s%x1f%b"

internal fun parseCommits(output: String): List<Commit> = output
    .split(NUL)
    .filter { it.isNotBlank() }
    .map { record ->
        val fields = record.trimStart('\n').split(FIELD, limit = 7)

        Commit(
            hash = fields[0],
            parents = fields[1].split(' ').filter { it.isNotEmpty() },
            author = fields[2],
            email = fields[3],
            time = Instant.ofEpochSecond(fields[4].toLong()),
            subject = fields[5],
            body = fields[6].trim(),
        )
    }

/**
 * Stashes are merge commits of Git's own making, whose subject names the branch: `WIP on main: 1a2b3c Subject` or
 * `On main: message`. Only the commit they were made on is kept as a parent.
 */
internal fun parseStashes(output: String): List<Commit> = parseCommits(output).map { commit ->
    val branch = Regex("^(?:WIP on|On) (.+?): ").find(commit.subject)?.groupValues?.get(1)

    commit.copy(parents = commit.parents.take(1), stashedOn = branch ?: "unknown branch")
}

/** `git for-each-ref` format read by [parseRefs]. */
internal const val REF_FORMAT = "%(refname)%00%(objectname)%00%(*objectname)%00%(symref)%00%(creatordate:unix)%00" +
    "%(upstream)%00%(upstream:remotename)%00%(upstream:track,nobracket)" +
    "%00%(upstream:remoteref)%00%(push:remotename)"

/** [pushesToUpstream] is whether a branch is pushed to the one it follows even when that has another name. */
internal fun parseRefs(output: String, remotes: List<String>, pushesToUpstream: Boolean): List<Ref> {
    val lines = output.lines().filter { it.isNotEmpty() }
    // What each origin/HEAD stands for.
    val defaults = lines.map { it.split(NUL) }.filter { (ref) -> ref.endsWith("/HEAD") }.map { it[3] }.toSet()

    return lines.mapNotNull { line ->
        val (ref, hash, target, symref, time) = line.split(NUL)
        val (upstream, upstreamRemote, track, upstreamRef, pushRemote) = line.split(NUL).drop(5)
        val at = Instant.ofEpochSecond(time.toLongOrNull() ?: 0)

        when {
            // origin/HEAD only repeats another branch.
            symref.isNotEmpty() -> null

            ref.startsWith("refs/heads/") -> {
                val tracking = if (upstream.isEmpty()) null else parseTracking(upstream, upstreamRemote, track, upstreamRef)
                val remote = pushRemote.ifEmpty { "origin".takeIf { it in remotes } ?: remotes.firstOrNull() }

                Ref(
                    kind = RefKind.Local,
                    name = ref.removePrefix("refs/heads/"),
                    hash = hash,
                    time = at,
                    tracking = tracking,
                    push = remote?.let { pushTarget(ref, tracking, it, pushesToUpstream) },
                )
            }

            ref.startsWith("refs/remotes/") -> {
                val path = ref.removePrefix("refs/remotes/")
                // A remote's name can itself hold a slash, so the longest one that fits wins.
                val remote = remotes.filter { path.startsWith("$it/") }.maxByOrNull { it.length }
                    ?: path.substringBefore('/')

                Ref(RefKind.Remote, path.removePrefix("$remote/"), hash, at, remote = remote, isDefault = ref in defaults)
            }

            // An annotated tag is an object of its own; target is the commit behind it.
            ref.startsWith("refs/tags/") -> Ref(RefKind.Tag, ref.removePrefix("refs/tags/"), target.ifEmpty { hash }, at)

            else -> null
        }
    }
}

private fun pushTarget(ref: String, tracking: Tracking?, remote: String, pushesToUpstream: Boolean): PushTarget? = when {
    // It follows another branch in this repository.
    remote == "." -> null
    tracking == null || tracking.isGone -> PushTarget(remote, ref, isNew = true)
    // Changes are pulled from one place and pushed to another, such as a fork.
    tracking.remote != remote -> PushTarget(remote, ref, isNew = false)
    tracking.ref == ref || pushesToUpstream -> PushTarget(remote, tracking.ref, isNew = false)
    // A branch started from origin/main follows that at first, but pushing it mustn't change main.
    else -> PushTarget(remote, ref, isNew = true)
}

private fun parseTracking(upstream: String, remote: String, track: String, ref: String): Tracking {
    fun count(word: String) = Regex("$word (\\d+)").find(track)?.groupValues?.get(1)?.toInt() ?: 0

    return Tracking(
        remote = remote,
        branch = upstream.removePrefix("refs/remotes/").removePrefix("$remote/"),
        ahead = count("ahead"),
        behind = count("behind"),
        isGone = track == "gone",
        ref = ref,
    )
}

/** What the name of a stash ends with when it holds the changes left on a branch. */
internal const val LEFT_ON = "Unfinished changes left on "

/** The line before the commit message that was being written, which is kept with the changes. */
internal const val LEFT_MESSAGE = "Message:\n"

/** Reads `git diff --raw --numstat -z`: every file's status first, then every file's line counts. */
internal fun parseChanges(output: String): List<FileChange> {
    val tokens = output.split(NUL).iterator()
    val statuses = LinkedHashMap<String, Pair<FileStatus, String?>>()
    val counts = HashMap<String, Pair<Int?, Int?>>()

    while (tokens.hasNext()) {
        val token = tokens.next()

        if (token.isEmpty()) continue

        if (token.startsWith(":")) {
            val letter = token.substringAfterLast(' ').first()

            if (letter == 'R' || letter == 'C') {
                val old = tokens.next()
                val new = tokens.next()
                statuses[new] = (if (letter == 'R') FileStatus.Renamed else FileStatus.Added) to old
            } else {
                val path = tokens.next()

                // A conflicted file is listed twice, and the second time only as changed.
                if (statuses[path]?.first != FileStatus.Conflicted) statuses[path] = statusOf(letter) to null
            }
        } else {
            val (added, removed, path) = token.split('\t', limit = 3)
            // A renamed file leaves the path empty and gives the old and new ones next.
            val name = path.ifEmpty {
                tokens.next()
                tokens.next()
            }

            counts[name] = added.toIntOrNull() to removed.toIntOrNull()
        }
    }

    return statuses.map { (path, status) ->
        val (added, removed) = counts[path] ?: (0 to 0)

        FileChange(path, status.first, added, removed, oldPath = status.second)
    }
}

private fun statusOf(letter: Char): FileStatus = when (letter) {
    'A' -> FileStatus.Added
    'D' -> FileStatus.Deleted
    'U' -> FileStatus.Conflicted
    else -> FileStatus.Changed
}
