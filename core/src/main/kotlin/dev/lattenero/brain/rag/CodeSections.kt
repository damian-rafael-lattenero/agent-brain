package dev.lattenero.brain.rag

/** Languages whose declaration boundaries the code chunker can preserve. */
internal enum class CodeLanguage {
    KOTLIN,
    PYTHON,
    NUSHELL,
    PLAIN,
    ;

    companion object {
        private const val EXTENSION_SEPARATOR = '.'
        private const val EMPTY = ""
        private const val KOTLIN = "kt"
        private const val KOTLIN_SCRIPT = "kts"
        private const val PYTHON = "py"
        private const val NUSHELL = "nu"

        fun of(name: String): CodeLanguage {
            val extension = name.substringAfterLast(EXTENSION_SEPARATOR, EMPTY).lowercase()
            return when (extension) {
                KOTLIN, KOTLIN_SCRIPT -> CodeLanguage.KOTLIN
                PYTHON -> CodeLanguage.PYTHON
                NUSHELL -> CodeLanguage.NUSHELL
                else -> CodeLanguage.PLAIN
            }
        }
    }
}

/**
 * Splits non-Markdown source files at declaration boundaries so a chunk keeps a
 * whole function, method or script command instead of landing mid-body. Pure
 * and deterministic: same file, same pieces; unrecognized files keep the
 * paragraph/window fallback of [Chunker.sections].
 */
internal object CodeSections {
    private const val NO_INDENT = 0
    private const val NEWLINE = "\n"
    private const val LINE_COMMENT = "//"
    private const val BLOCK_COMMENT_START = "/*"
    private const val STAR = "*"
    private const val HASH_COMMENT = "#"
    private const val ANNOTATION_START = "@"
    private const val KOTLIN_CLASS_PATTERN = """(?x)
        ^(?:
           (?:@[\w.]+(?:\([^)]*\))?\s+)
           |(?:(?:public|private|internal|protected|override|open|abstract|sealed|data|
                 enum|inner|companion|suspend|inline|operator|infix|tailrec|external|
                 const|lateinit|final|static|annotation|value|expect|actual)\s+)
        )*
        (?:class|interface|object)\b
    """
    private const val KOTLIN_TOP_PATTERN = """(?x)
        ^(?:
           (?:@[\w.]+(?:\([^)]*\))?\s+)
           |(?:(?:public|private|internal|protected|override|open|abstract|sealed|data|
                 enum|inner|companion|suspend|inline|operator|infix|tailrec|external|
                 const|lateinit|final|static|annotation|value|expect|actual)\s+)
        )*
        (?:fun\s+interface|fun|class|object|interface|typealias|constructor|init|val|var)\b
    """
    private const val KOTLIN_MEMBER_PATTERN = """(?x)
        ^(?:
           (?:@[\w.]+(?:\([^)]*\))?\s+)
           |(?:(?:public|private|internal|protected|override|open|abstract|sealed|data|
                 enum|inner|companion|suspend|inline|operator|infix|tailrec|external|
                 const|lateinit|final|static|annotation|value|expect|actual)\s+)
        )*
        (?:fun\s+interface|fun|class|object|interface|typealias|constructor|init)\b
    """
    private const val PYTHON_PATTERN = """(?x) ^(?:async\s+)?(?:def|class)\b """
    private const val PYTHON_CLASS_PATTERN = """(?x) ^class\b """
    private const val NUSHELL_PATTERN = """(?x) ^(?:export\s+)?(?:def|const|alias|module|extern)\b """

    private val KOTLIN_CLASS = Regex(KOTLIN_CLASS_PATTERN)
    private val KOTLIN_TOP = Regex(KOTLIN_TOP_PATTERN)
    private val KOTLIN_MEMBER = Regex(KOTLIN_MEMBER_PATTERN)
    private val PYTHON = Regex(PYTHON_PATTERN)
    private val PYTHON_CLASS_LINE = Regex(PYTHON_CLASS_PATTERN)
    private val NUSHELL = Regex(NUSHELL_PATTERN)
    private val ATTACHMENT_PREFIXES = listOf(
        LINE_COMMENT,
        BLOCK_COMMENT_START,
        STAR,
        HASH_COMMENT,
        ANNOTATION_START,
    )

    /**
     * Declaration-aware pieces for a code file. When no declaration is
     * recognized the whole trimmed body is one piece, exactly like the old
     * non-Markdown section path.
     */
    fun of(title: String, text: String): List<Chunker.Piece> {
        val language = CodeLanguage.of(title)
        val lines = text.lines()
        val boundaries = boundaries(lines, language)
        return if (boundaries.isEmpty()) fallback(title, text) else segments(title, lines, boundaries)
    }

    private fun fallback(title: String, text: String): List<Chunker.Piece> {
        val body = text.trim()
        return if (body.isEmpty()) emptyList() else listOf(Chunker.Piece(title, body))
    }

    private fun boundaries(lines: List<String>, language: CodeLanguage): List<Int> {
        if (language == CodeLanguage.PLAIN) return emptyList()
        val classLike = if (language == CodeLanguage.NUSHELL) {
            false
        } else {
            lines.any { line -> indent(line) == NO_INDENT && isClassLine(line.trim(), language) }
        }
        val memberIndent = if (classLike) {
            lines.filter { it.isNotBlank() && indent(it) > NO_INDENT }.map(::indent).minOrNull()
        } else {
            null
        }
        val raw = lines.indices.filter { index ->
            val trimmed = lines[index].trim()
            if (trimmed.isEmpty()) {
                false
            } else {
                val level = indent(lines[index])
                val top = level == NO_INDENT && isTopDeclaration(trimmed, language)
                val member = memberIndent != null && level == memberIndent &&
                    isMemberDeclaration(trimmed, language)
                top || member
            }
        }
        return adjustedStarts(lines, raw)
    }

    private fun adjustedStarts(lines: List<String>, raw: List<Int>): List<Int> =
        raw.fold(emptyList<Int>()) { starts, boundary ->
            val floor = starts.lastOrNull() ?: NO_INDENT
            val start = retreat(lines, boundary, floor)
            when {
                starts.isNotEmpty() -> if (start > floor) starts + start else starts
                start > NO_INDENT -> starts + NO_INDENT + start
                else -> starts + NO_INDENT
            }
        }.distinct().sorted()

    /** Pulls leading comments and annotations into the declaration they describe. */
    private fun retreat(lines: List<String>, from: Int, floor: Int): Int =
        generateSequence(from) { index ->
            if (index > floor && isAttachment(lines[index - 1])) index - 1 else null
        }.last()

    private fun isAttachment(line: String): Boolean {
        val trimmed = line.trim()
        return trimmed.isEmpty() || ATTACHMENT_PREFIXES.any(trimmed::startsWith)
    }

    private fun segments(title: String, lines: List<String>, starts: List<Int>): List<Chunker.Piece> {
        val bounds = starts + lines.size
        return bounds.zipWithNext().mapNotNull { (start, end) ->
            val segment = lines.subList(start, end).joinToString(NEWLINE).trim()
            if (segment.isEmpty()) null else Chunker.Piece(title, segment)
        }
    }

    private fun isClassLine(trimmed: String, language: CodeLanguage): Boolean =
        when (language) {
            CodeLanguage.KOTLIN -> KOTLIN_CLASS.containsMatchIn(trimmed)
            CodeLanguage.PYTHON -> PYTHON_CLASS_LINE.containsMatchIn(trimmed)
            CodeLanguage.NUSHELL, CodeLanguage.PLAIN -> false
        }

    private fun isTopDeclaration(trimmed: String, language: CodeLanguage): Boolean =
        when (language) {
            CodeLanguage.KOTLIN -> KOTLIN_TOP.containsMatchIn(trimmed)
            CodeLanguage.PYTHON -> PYTHON.containsMatchIn(trimmed)
            CodeLanguage.NUSHELL -> NUSHELL.containsMatchIn(trimmed)
            CodeLanguage.PLAIN -> false
        }

    private fun isMemberDeclaration(trimmed: String, language: CodeLanguage): Boolean =
        when (language) {
            CodeLanguage.KOTLIN -> KOTLIN_MEMBER.containsMatchIn(trimmed)
            CodeLanguage.PYTHON -> PYTHON.containsMatchIn(trimmed)
            CodeLanguage.NUSHELL, CodeLanguage.PLAIN -> false
        }

    private fun indent(line: String): Int = line.length - line.trimStart().length
}
