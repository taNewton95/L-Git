package legit.app.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import legit.core.git.GitException
import legit.core.git.Repository
import legit.core.github.GitHub
import legit.core.github.GitHubName
import legit.core.github.GitHubRepository
import legit.core.github.Issue
import legit.core.github.IssueDetails
import java.nio.file.Path

/** What a remote is called on GitHub, or null when it's somewhere else. Pushing can go to a fork instead. */
data class GitHubRemote(val fetch: GitHubName?, val push: GitHubName?)

/** Extras for repositories on GitHub. Without the GitHub CLI there are still links, but nothing to look up. */
class GitHubState(private val scope: CoroutineScope, private val find: suspend () -> GitHub?) {

    private var gitHub by mutableStateOf<GitHub?>(null)

    val isAvailable: Boolean get() = gitHub != null

    /** The open repository's name on GitHub, or null when it's somewhere else. */
    var name by mutableStateOf<GitHubName?>(null)
        private set

    var remotes by mutableStateOf(emptyMap<String, GitHubRemote>())
        private set

    /** Every repository the user can open there, once they've been asked for. */
    var repositories by mutableStateOf(emptyList<GitHubRepository>())
        private set

    /** The open issues of each repository that's been asked about. */
    private val issueLists = mutableStateMapOf<GitHubName, List<Issue>>()
    private val listing = HashSet<GitHubName>()

    /** Issues and pull requests that have been looked up. */
    private val details = mutableStateMapOf<Pair<GitHubName, Int>, IssueDetails>()
    private val lookingUp = HashSet<Pair<GitHubName, Int>>()

    private var isReading = false

    fun issuesOf(repository: GitHubName): List<Issue> = issueLists[repository].orEmpty()

    fun start() {
        scope.launch { gitHub = find() }
    }

    internal suspend fun update(repository: Repository, view: RepositoryView) {
        val found = readName(repository, view.snapshot.remotes, view.current?.tracking?.remote)

        if (found != name) name = found
        remotes = view.snapshot.remotes.associateWith { remote ->
            GitHubRemote(
                fetch = repository.readAddress(remote)?.let { GitHubName.parse(it) },
                push = repository.readPushAddress(remote)?.let { GitHubName.parse(it) },
            )
        }
    }

    /** The name on GitHub of a repository that needn't be open, or null when it's somewhere else. */
    suspend fun nameOf(folder: Path): GitHubName? = try {
        Repository.open(folder)?.let { readName(it, it.readRemotes()) }
    } catch (_: GitException) {
        null
    }

    private suspend fun readName(repository: Repository, remotes: List<String>, preferred: String? = null): GitHubName? {
        val remote = remotes.find { it == preferred } ?: remotes.find { it == "origin" } ?: remotes.firstOrNull()

        return remote?.let { repository.readAddress(it) }?.let { GitHubName.parse(it) }
    }

    /** Lists the repositories again, as they change now and then. */
    fun readRepositories() {
        val gitHub = gitHub ?: return

        if (isReading) return

        isReading = true
        scope.launch {
            try {
                gitHub.readRepositories().takeIf { it.isNotEmpty() }?.let { repositories = it }
            } finally {
                isReading = false
            }
        }
    }

    /** Lists a repository's issues again, unless that's already happening. */
    fun readIssues(repository: GitHubName) {
        val gitHub = gitHub ?: return

        if (!listing.add(repository)) return

        scope.launch {
            try {
                gitHub.readIssues(repository).takeIf { it.isNotEmpty() }?.let { issueLists[repository] = it }
            } finally {
                listing -= repository
            }
        }
    }

    fun find(repository: GitHubName, number: Int): IssueDetails? = details[repository to number]

    fun lookUp(repository: GitHubName, number: Int) {
        val gitHub = gitHub ?: return
        val key = repository to number

        if (key in details || !lookingUp.add(key)) return

        scope.launch {
            try {
                gitHub.readIssue(repository, number)?.let { details[key] = it }
            } finally {
                lookingUp -= key
            }
        }
    }

    /** Repositories that aren't on this computer and match [text]. */
    fun suggest(text: String, isListed: (String) -> Boolean): List<GitHubRepository> = repositories.filter {
        !isListed(it.name.name) && ("${it.name} ${it.description}").contains(text.trim(), ignoreCase = true)
    }
}
