package dev.lattenero.brain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name

/** One forbidden construct with its exact source location. */
private data class InspectionViolation(val file: String, val line: Int, val text: String)

/**
 * Deterministic enforcement of the owner's top law: no executable downcast or
 * runtime type inspection. Comments, string literals and import aliases are
 * stripped before the scan, so prose and external class-name configuration do
 * not count. The only file allowance is the JUnit return-type gate, whose
 * reflection is the safety check under test.
 */
class TypeInspectionGateTest {
    @Test
    fun `no executable cast or runtime type inspection survives in the brain`() {
        val root = repositoryRoot()
        val violations = sourceRoots(root)
            .flatMap { sourceRoot -> kotlinFiles(sourceRoot) }
            .flatMap { file -> violationsIn(root, file) }
            .sortedWith(compareBy({ it.file }, { it.line }))

        assertThat(violations)
            .describedAs("forbidden executable type operations: %s", violations)
            .isEmpty()
    }

    private fun repositoryRoot(): Path =
        generateSequence(Path.of(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
            .firstOrNull { Files.isDirectory(it.resolve("core/src/main")) }
            ?: error("cannot locate the repository root from ${System.getProperty("user.dir")}")

    private fun sourceRoots(root: Path): List<Path> = listOf(
        root.resolve("core/src/main"),
        root.resolve("core/src/test"),
        root.resolve("brain-mcp/src/main"),
        root.resolve("brain-mcp/src/test"),
    ).filter(Files::isDirectory)

    private fun kotlinFiles(sourceRoot: Path): List<Path> =
        Files.walk(sourceRoot).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.extension == "kt" }.toList()
        }

    private fun violationsIn(root: Path, file: Path): List<InspectionViolation> {
        val relative = root.relativize(file).toString()
        if (relative in ALLOWED_FILES) return emptyList()
        val code = executableText(Files.readString(file))
        return code.lineSequence().toList().flatMapIndexed { index, line ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("import ") || trimmed.startsWith("@OptIn")) {
                emptyList()
            } else {
                FORBIDDEN.filter { it.containsMatchIn(line) }.map { pattern ->
                    InspectionViolation(relative, index + 1, "$pattern -> ${line.trim()}")
                }
            }
        }
    }

    /**
     * Keeps executable characters and line boundaries; removes comments,
     * string/char literals, raw strings and backticked test names. The lexer
     * is a tail-recursive fold over the source: one state record and one step
     * per token, no mutable cursor.
     */
    private fun executableText(source: String): String {
        val out = StringBuilder(source.length)
        lex(source, LexState(), out)
        return out.toString()
    }

    private tailrec fun lex(source: String, state: LexState, out: StringBuilder) {
        if (state.i >= source.length) return
        val next = state.step(source, out)
        lex(source, next, out)
    }

    /** The lexer's position and open construct; the index advances by the token just consumed. */
    private data class LexState(
        val i: Int = 0,
        val blockDepth: Int = 0,
        val lineComment: Boolean = false,
        val string: Boolean = false,
        val rawString: Boolean = false,
        val character: Boolean = false,
        val backtick: Boolean = false,
    ) {
        fun step(source: String, out: StringBuilder): LexState {
            val c = source[i]
            val one = source.getOrNull(i + 1)
            val two = source.getOrNull(i + 2)
            return when {
                lineComment -> if (c == '\n') {
                    out.append('\n')
                    copy(i = i + 1, lineComment = false)
                } else {
                    copy(i = i + 1)
                }
                blockDepth > 0 -> when {
                    c == '/' && one == '*' -> copy(i = i + 2, blockDepth = blockDepth + 1)
                    c == '*' && one == '/' -> {
                        if (blockDepth == 1) out.append(' ')
                        copy(i = i + 2, blockDepth = blockDepth - 1)
                    }
                    else -> {
                        if (c == '\n') out.append('\n')
                        copy(i = i + 1)
                    }
                }
                rawString -> when {
                    c == '"' && one == '"' && two == '"' -> copy(i = i + 3, rawString = false)
                    else -> {
                        if (c == '\n') out.append('\n')
                        copy(i = i + 1)
                    }
                }
                string -> when {
                    c == '\\' -> copy(i = i + 2)
                    c == '"' -> copy(i = i + 1, string = false)
                    else -> {
                        if (c == '\n') out.append('\n')
                        copy(i = i + 1)
                    }
                }
                character -> when {
                    c == '\\' -> copy(i = i + 2)
                    c == '\'' -> copy(i = i + 1, character = false)
                    else -> copy(i = i + 1)
                }
                backtick -> when {
                    c == '`' -> copy(i = i + 1, backtick = false)
                    else -> {
                        if (c == '\n') out.append('\n')
                        copy(i = i + 1)
                    }
                }
                else -> when {
                    c == '/' && one == '/' -> copy(i = i + 2, lineComment = true)
                    c == '/' && one == '*' -> copy(i = i + 2, blockDepth = 1)
                    c == '"' && one == '"' && two == '"' -> copy(i = i + 3, rawString = true)
                    c == '"' -> copy(i = i + 1, string = true)
                    c == '\'' -> copy(i = i + 1, character = true)
                    c == '`' -> copy(i = i + 1, backtick = true)
                    else -> {
                        out.append(c)
                        copy(i = i + 1)
                    }
                }
            }
        }
    }

    private companion object {
        val FORBIDDEN = listOf(
            Regex("""\bas\??\s+[A-Z][A-Za-z0-9_.]*"""),
            Regex("""\bis\s+[A-Z][A-Za-z0-9_.]*"""),
            Regex("""::class\b"""),
            Regex("""\bjavaClass\b"""),
            Regex("""\bisInstanceOf\b"""),
            Regex("""\bfilterIsInstance\b"""),
            Regex("""\binstanceof\b"""),
            Regex("""\bKClass\b"""),
        )

        val ALLOWED_FILES = setOf(
            "core/src/test/kotlin/dev/lattenero/brain/TestMethodsReturnUnitGate.kt",
        )
    }
}
