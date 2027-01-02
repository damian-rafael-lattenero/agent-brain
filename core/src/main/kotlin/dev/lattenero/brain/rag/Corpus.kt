package dev.lattenero.brain.rag

import dev.lattenero.brain.io.FileIO
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.Paths
import java.security.MessageDigest

private const val NOT_UTF8_SUFFIX = ": not UTF-8"

/**
 * The corpus is a list of absolute globs (the cv repo's markdown tree, the
 * course folder, a transcripts directory), one per line in the corpus file
 * (`#` comments allowed) or given on the command line. Only text-like
 * extensions are indexed, noise directories are pruned, and files above
 * [maxBytes] are skipped and reported.
 *
 * The store is English (the owner's order of 26/11): a document whose prose
 * reads as another language ([English.foreignDocument]) is stopped at this
 * door and reported with its count, like an oversized or non-UTF-8 file —
 * nothing that is not English reaches the index, whichever caller scans.
 */
class Corpus(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val extensions: Set<String> = TEXT_EXTENSIONS,
    private val prunedDirs: Set<String> = PRUNED_DIRS,
    private val prunedPathParts: List<String> = emptyList(),
) {
    data class Source(val glob: String, val root: Path, val matchers: List<PathMatcher>) {
        fun matches(path: Path): Boolean = matchers.any { it.matches(path) }
    }

    data class Document(val source: String, val uri: String, val title: String, val content: String, val sha: String)

    data class Scan(val documents: List<Document>, val skipped: List<String>)

    fun parseGlobs(text: String): List<String> =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

    /** The longest glob-free prefix is the walk root; the rest is the matcher. */
    fun source(glob: String): Source {
        require(glob.startsWith("/")) { "corpus globs must be absolute: $glob" }
        val parts = glob.split("/")
        val firstWild = parts.indexOfFirst { it.any { ch -> ch in GLOB_CHARS } }
        val root = if (firstWild < 0) Paths.get(glob).parent else Paths.get(parts.take(firstWild).joinToString("/").ifEmpty { "/" })
        // Java's "**/" needs a directory in between; people mean "any depth, including none".
        val patterns = listOf(glob, glob.replace("/**/", "/")).distinct()
        val matchers = patterns.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
        return Source(glob, root, matchers)
    }

    fun scan(globs: List<String>, extraPrunedPathParts: List<String> = emptyList()): Scan {
        val prunedParts = prunedPathParts + extraPrunedPathParts
        val documents = LinkedHashMap<String, Document>()
        val skipped = ArrayList<String>()
        for (glob in globs) {
            val source = source(glob)
            if (!Files.isDirectory(source.root)) {
                skipped += "${source.glob}: root ${source.root} is not a directory"
                continue
            }
            Files.walk(source.root).use { stream ->
                stream.filter { Files.isRegularFile(it) }
                    .filter { path -> path.none { it.toString() in prunedDirs } }
                    .filter { path ->
                        val p = path.toString().replace('\\', '/')
                        prunedParts.none { p.contains(it) }
                    }
                    .filter { source.matches(it) }
                    .filter { it.fileName.toString().substringAfterLast('.', "").lowercase() in extensions }
                    // Go test sources are verdict fixtures, not knowledge: the same
                    // rule the repo indexer applies to test source sets.
                    .filter { path -> !path.fileName.toString().endsWith(GO_TEST_SUFFIX) }
                    .sorted()
                    .forEach { path ->
                        val uri = path.toAbsolutePath().toString()
                        if (uri in documents) return@forEach
                        val size = Files.size(path)
                        if (size > maxBytes) {
                            skipped += "$uri: $size bytes > $maxBytes"
                            return@forEach
                        }
                        val content = FileIO.readUtf8(path).fold(
                            read = { it },
                            invalidUtf8 = { null },
                            failed = { error -> throw error },
                        )
                        if (content == null) {
                            skipped += uri + NOT_UTF8_SUFFIX
                            return@forEach
                        }
                        val counted = English.count(content)
                        val isProse = path.fileName.toString().lowercase()
                            .substringAfterLast('.', "") in PROSE_EXTENSIONS
                        val foreign = English.foreignDocument(content) ||
                            (isProse && counted.spanish >= English.DOCUMENT_FLOOR)
                        if (foreign) {
                            skipped += "$uri: not English " +
                                "(${counted.spanish} Spanish and ${counted.english} English stopwords)"
                            return@forEach
                        }
                        documents[uri] = Document(
                            source = source.glob,
                            uri = uri,
                            title = declaredTitle(content) ?: title(source.root, path),
                            content = content,
                            sha = sha256(content),
                        )
                    }
            }
        }
        return Scan(documents.values.toList(), skipped)
    }

    /**
     * The optional descriptive title in a leading frontmatter block. A file
     * without a closed block, or without a non-blank `title:`, keeps its path.
     * Parsing is deliberately single-field: source docs declare identity, not
     * an arbitrary YAML surface the corpus would have to trust.
     */
    private fun declaredTitle(content: String): String? {
        val lines = content.lineSequence().take(MAX_FRONTMATTER_LINES).toList()
        if (lines.firstOrNull()?.trim() != FRONTMATTER_FENCE) return null
        val close = lines.drop(1).indexOfFirst { it.trim() == FRONTMATTER_FENCE }
        return if (close < 0) {
            null
        } else {
            lines.subList(1, close + 1)
                .firstOrNull { it.trimStart().startsWith(TITLE_FIELD) }
                ?.trimStart()
                ?.removePrefix(TITLE_FIELD)
                ?.trim()
                ?.trim('"', '\'')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }

    private fun title(root: Path, path: Path): String = root.relativize(path).toString()

    companion object {
        const val DEFAULT_MAX_BYTES = 1_000_000L
        private const val GLOB_CHARS = "*?[{"
        private const val FRONTMATTER_FENCE = "---"
        private const val TITLE_FIELD = "title:"
        private const val MAX_FRONTMATTER_LINES = 64
        private const val GO_SOURCE_EXTENSION = "go"
        private const val GO_TEST_SUFFIX = "_test.go"
        val TEXT_EXTENSIONS = setOf(
            "md", "txt", "rst", "adoc", "kt", "kts", "java", "py", "sql", "yml", "yaml", "toml", "json",
            "sh", "mjs", "js", "ts", "tex", "cfg", "ini", "properties", "gradle",
            // Nushell scripts are first-class corpus content: nushell-fp mods, the
            // fleet's hooks and one-shot .nu scripts under a corpus glob.
            "nu",
            // Go sources sit under Go corpus globs (lessons, stdlib excerpts,
            // exemplars); Go test files are pruned in scan by GO_TEST_SUFFIX.
            GO_SOURCE_EXTENSION,
        )
        val PRUNED_DIRS = setOf(
            ".git", "node_modules", "build", ".gradle", ".venv", "venv", "__pycache__",
            ".idea", "dist", "target", ".kotlin", "artifacts",
        )

        /**
         * Path segments never indexed by the REPO indexer, wherever they
         * appear. The consumer repos' own RAG eval fixtures (distractor-*.md,
         * eval/corpus/) and their test resources surfaced as top hits on
         * real queries — measured 21/11: the bot's distractor-trip.md
         * outranked the real content on a Spanish question. Test trees are
         * for tests, not for the corpus. Opt-in: only index-repos passes
         * this — the KB globs and the recall-gate fixtures index unpruned.
         *
         * Test SOURCE sets joined on 01/12 after the production traces:
         * `src/test/kotlin`, `src/jvmTest`, `src/commonTest` and fixtures were
         * returning exact-token hits that outranked the docs. The test's words
         * are not production knowledge; a test that pins a constant must not
         * become the corpus's answer to it.
         *
         * The agent's working files and the eval's own data joined on 26/11
         * (the English-corpus inventory): session plans are not knowledge, and
         * a suite file holds the very questions an eval asks.
         */
        val REPO_PRUNED_PATH_PARTS = listOf(
            "/src/test/", "/src/jvmTest/", "/src/commonTest/", "/src/testFixtures/",
            "/src/integrationTest/", "/src/androidTest/", "/src/nativeTest/", "/src/jsTest/",
            "/src/wasmJsTest/", "/src/iosTest/", "/src/macosTest/", "/src/linuxTest/",
            "/src/mingwTest/", "/src/appleTest/",
            "/eval/corpus/", "/distractor", "/.zcode/", "/evals/", "/tests/",
            "/.worktrees/", "/.nu-orphans-archive/",
        )

        /**
         * The prose extensions the door judges by its document floor (ADR-009):
         * a prose file carrying the floor's Spanish stopwords leaves the corpus
         * however much English it also holds, while a code file is judged only
         * by the Spanish-dominant rule (the fleet's bilingual UI code stays).
         * The hub's `rag-english-check --check` enforces the same set — a rule
         * added here is added there.
         */
        val PROSE_EXTENSIONS = setOf("md", "txt", "adoc", "rst")

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
