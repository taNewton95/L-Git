package legit.core.github

import legit.core.git.ProcessResult
import legit.core.git.runProcess
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

/** The owner and name of a repository on GitHub, such as `octocat/hello`. */
data class GitHubName(val owner: String, val name: String) {
    val address: String get() = "https://github.com/$this"

    override fun toString() = "$owner/$name"

    /** GitHub sends this on to the pull request when that's what the number is. */
    fun issueAddress(number: Int) = "https://github.com/$this/issues/$number"

    fun commitAddress(hash: String) = "https://github.com/$this/commit/$hash"

    /** The page for making a pull request of a branch, where GitHub fills in the rest. */
    fun pullRequestAddress(branch: String) =
        "https://github.com/$this/pull/new/" + branch.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8) }

    companion object {
        private val ADDRESS = Regex("(?:^|[/@.])github\\.com(?::\\d+)?[:/]+([\\w.-]+)/([\\w.-]+?)(?:\\.git)?/?$")

        /** Reads a remote's address, or returns null when it's somewhere else. */
        fun parse(address: String): GitHubName? =
            ADDRESS.find(address.trim())?.destructured?.let { (owner, name) -> GitHubName(owner, name) }
    }
}

data class GitHubRepository(val name: GitHubName, val description: String, val isPrivate: Boolean, val address: String)

data class Issue(val number: Int, val title: String)

enum class IssueState { Open, Closed, Merged, Draft }

data class IssueDetails(
    val number: Int,
    val title: String,
    val state: IssueState,
    val isPullRequest: Boolean,
    val author: String,
    val time: Instant,
)

/**
 * Asks the GitHub CLI for things, when it's installed and signed in. Everything here is an extra, so anything that goes
 * wrong is the same as there being nothing to say.
 */
class GitHub private constructor(private val program: List<String>) {

    /** Every repository the user can open. */
    suspend fun readRepositories(): List<GitHubRepository> {
        val address = if (run("config", "get", "git_protocol")?.trim() == "ssh") ".ssh_url" else ".clone_url"

        return rows(
            "api", "user/repos?per_page=100", "--paginate",
            "--jq", ".[] | [.owner.login, .name, .description // \"\", .private, $address] | @tsv",
        ).mapNotNull { row ->
            row.takeIf { it.size == 5 }?.let { (owner, name, description, isPrivate, url) ->
                GitHubRepository(GitHubName(owner, name), description, isPrivate == "true", url)
            }
        }
    }

    /** The newest open issues. */
    suspend fun readIssues(repository: GitHubName): List<Issue> = rows(
        "issue", "list", "--repo", "github.com/$repository", "--state", "open", "--limit", "200",
        "--json", "number,title", "--jq", ".[] | [.number, .title] | @tsv",
    ).mapNotNull { row -> row.firstOrNull()?.toIntOrNull()?.let { Issue(it, row.getOrElse(1) { "" }) } }

    /** An issue or pull request, as they share their numbers. */
    suspend fun readIssue(repository: GitHubName, number: Int): IssueDetails? {
        val row = rows(
            "api", "repos/$repository/issues/$number",
            "--jq", "[.title, .state, .pull_request != null, .pull_request.merged_at // \"\", .draft // false, " +
                ".user.login, .created_at] | @tsv",
        ).firstOrNull()?.takeIf { it.size == 7 } ?: return null

        return IssueDetails(
            number = number,
            title = row[0],
            state = when {
                row[3].isNotEmpty() -> IssueState.Merged
                row[1] != "open" -> IssueState.Closed
                row[4] == "true" -> IssueState.Draft
                else -> IssueState.Open
            },
            isPullRequest = row[2] == "true",
            author = row[5],
            time = Instant.parse(row[6]),
        )
    }

    private suspend fun rows(vararg args: String): List<List<String>> = run(*args).orEmpty().lines()
        .filter { it.isNotEmpty() }.map { line -> line.split('\t').map { it.unescape() } }

    private suspend fun run(vararg args: String): String? = execute(program, args.toList())?.takeIf { it.exitCode == 0 }?.output

    companion object {
        /** Looks for the GitHub CLI, and returns null when it isn't there or isn't signed in. */
        suspend fun find(program: List<String> = listOf("gh")): GitHub? =
            execute(program, listOf("auth", "status", "--hostname", "github.com"))?.takeIf { it.exitCode == 0 }
                ?.let { GitHub(program) }

        private suspend fun execute(program: List<String>, args: List<String>): ProcessResult? = try {
            runProcess(
                program + args,
                directory = null,
                environment = mapOf("GH_PROMPT_DISABLED" to "1", "GH_NO_UPDATE_NOTIFIER" to "1", "NO_COLOR" to "1"),
            )
        } catch (_: IOException) {
            null
        }

        /** Undoes what `@tsv` does to keep each row on one line. */
        private fun String.unescape() = Regex("\\\\([tnr\\\\])").replace(this) {
            when (it.groupValues[1]) {
                "t" -> "\t"
                "n" -> "\n"
                "r" -> "\r"
                else -> "\\"
            }
        }
    }
}
