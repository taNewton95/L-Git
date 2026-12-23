package legit.core.diff

enum class TokenKind { Comment, Text, Number, Keyword }

data class Token(val range: IntRange, val kind: TokenKind)

/**
 * Picks out comments, strings, numbers and keywords, for colouring. It sees one line at a time, so it can't tell that a
 * line is in the middle of a long string, but that's rare enough to be worth how simple it is.
 */
class Syntax private constructor(private val pattern: Regex, private val isStarred: Boolean = false) {

    fun tokens(line: String): List<Token> {
        // A line inside a /* block comment */, which usually starts with a star.
        if (isStarred && StarredLine.containsMatchIn(line)) return listOf(Token(line.indices, TokenKind.Comment))

        return pattern.findAll(line).filter { it.value.isNotEmpty() }.mapNotNull { match ->
            val kind = TokenKind.entries.getOrNull((1..TokenKind.entries.size).indexOfFirst { match.groups[it] != null })

            kind?.let { Token(match.range, it) }
        }.toList()
    }

    companion object {
        private val StarredLine = Regex("^\\s*(?:/\\*|\\*(?:\\s|/|$))")

        private const val NUMBER = "\\b(\\d[\\d_]*(?:\\.\\d+)?)\\b"
        private const val DOUBLE = "\"(?:[^\"\\\\]++|\\\\.)*+\""
        private const val SINGLE = "'(?:[^'\\\\]++|\\\\.)*+'"
        private const val BACKTICK = "`(?:[^`\\\\]++|\\\\.)*+`"

        /** The groups are in the order of [TokenKind]. */
        private fun of(comment: String, text: String, keywords: String, isStarred: Boolean = false, anyCase: Boolean = false) =
            Syntax(
                Regex(
                    "($comment)|($text)|$NUMBER|\\b(${keywords.split(' ').joinToString("|")})\\b",
                    if (anyCase) setOf(RegexOption.IGNORE_CASE) else emptySet(),
                ),
                isStarred,
            )

        private val Code = of(
            comment = "//.*$|/\\*.*?\\*/",
            text = "$DOUBLE|$SINGLE|$BACKTICK",
            keywords = "abstract actual as async await base bool boolean break byte case catch char class companion const " +
                "constructor continue data default def defer do double else enum expect export extends false final " +
                "finally float fn for foreach from fun func function get go goto if impl implements import in init inline " +
                "inner int interface internal is lateinit let lock long match mod mut namespace new nil null object open " +
                "operator out override package params partial private protected pub public readonly record ref return " +
                "sealed select set short static string struct super suspend switch this throw throws trait true try type " +
                "typealias typeof undefined use using val var virtual void volatile when where while yield",
            isStarred = true,
        )

        private val Script = of(
            comment = "(?<![^\\s])#.*$",
            text = "$DOUBLE|$SINGLE",
            keywords = "and as async await break case class continue def do done elif else esac except export false fi " +
                "finally for from function global if import in is lambda local None not null or pass raise return self " +
                "then true True False try while with yield",
        )

        private val Markup = of(
            comment = "<!--.*?(?:-->|$)|@\\*.*?(?:\\*@|$)",
            text = "\"[^\"]*+\"",
            keywords = "(?<=<|</)[A-Za-z][\\w.:-]*",
        )

        private val Sql = of(
            comment = "--.*$|/\\*.*?\\*/",
            text = "'[^']*+'",
            keywords = "add alter and as asc begin between by case column commit constraint create default delete desc " +
                "distinct drop else end exists foreign from full group having if in index inner insert into is join key " +
                "left like limit not null on or order outer primary references returning right rollback select set " +
                "table then transaction union unique update using values view when where with",
            isStarred = true,
            anyCase = true,
        )

        private val Json = of(comment = "//.*$", text = DOUBLE, keywords = "true false null")

        /** The rules for a file, going by its name, or null to leave it plain. */
        fun of(path: String): Syntax? {
            val name = path.substringAfterLast('/').lowercase()

            return when (name.substringAfterLast('.', "")) {
                "c", "cc", "cpp", "cs", "css", "dart", "fs", "go", "gradle", "groovy", "h", "hpp", "java", "js", "jsx", "kt",
                "kts", "less", "m", "mjs", "php", "proto", "rs", "scala", "scss", "swift", "ts", "tsx",
                -> Code
                "bash", "conf", "ini", "properties", "ps1", "psm1", "py", "rb", "sh", "toml", "yaml", "yml", "zsh" -> Script
                "axaml", "config", "csproj", "cshtml", "fsproj", "htm", "html", "plist", "props", "razor", "resx", "slnx",
                "svg", "targets", "vbproj", "vue", "xaml", "xml", "xsd",
                -> Markup
                "sql" -> Sql
                "json", "jsonc" -> Json
                else -> if (name == "dockerfile" || name == "makefile" || name.startsWith(".git")) Script else null
            }
        }
    }
}
