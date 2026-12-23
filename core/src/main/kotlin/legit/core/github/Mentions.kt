package legit.core.github

/** An issue or pull request written in some text as `#12`, or `octocat/hello#12` for another repository's. */
data class Mention(val repository: GitHubName, val number: Int, val range: IntRange)

private val MENTION = Regex("(?<![\\w&/.-])(?:([\\w.-]+)/([\\w.-]+))?#(\\d{1,9})\\b")

fun findMentions(text: String, home: GitHubName): List<Mention> = MENTION.findAll(text).map {
    val (owner, name, number) = it.destructured

    Mention(if (name.isEmpty()) home else GitHubName(owner, name), number.toInt(), it.range)
}.toList()

/** A `#` that's being typed, and what's been typed after it. */
data class MentionStart(val repository: GitHubName, val query: String, val at: Int)

private val START = Regex("(?<![\\w&/.-])(?:([\\w.-]+)/([\\w.-]+))?#([\\w-]*)$")

/** Looks for one at the very end of [text]. */
fun findMentionStart(text: String, home: GitHubName): MentionStart? = START.find(text)?.let {
    val (owner, name, query) = it.destructured

    MentionStart(if (name.isEmpty()) home else GitHubName(owner, name), query, text.length - query.length - 1)
}

/** The issue a branch is for, going by a name such as `42-gift-cards`, which is how GitHub names them. */
fun issueOfBranch(branch: String): Int? = Regex("(?:^|/)(\\d{1,9})-").find(branch)?.groupValues?.get(1)?.toInt()
