// lang-ok: detector input — the Spanish doc is the fixture the index door must skip.
package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class CorpusTest {
    @TempDir
    lateinit var tmp: Path

    private fun write(rel: String, text: String = "content of $rel"): Path {
        val path = tmp.resolve(rel)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return path
    }

    @Test
    fun `globs are parsed from a file with comments and blanks`() {
        val globs = Corpus().parseGlobs("# corpus\n\n/a/**/*.md\n  /b/*.txt  \n")
        assertThat(globs).containsExactly("/a/**/*.md", "/b/*.txt")
    }

    @Test
    fun `the walk root is the longest glob-free prefix`() {
        val corpus = Corpus()
        assertThat(corpus.source("/Users/x/Projects/cv/**/*.md").root.toString()).isEqualTo("/Users/x/Projects/cv")
        assertThat(corpus.source("/Users/x/notes.md").root.toString()).isEqualTo("/Users/x")
        assertThatThrownBy { corpus.source("relative/*.md") }
            .hasMessage("corpus globs must be absolute: relative/*.md")
    }

    @Test
    fun `scan matches the glob, prunes noise directories and keeps text extensions only`() {
        write("docs/a.md")
        write("docs/deep/b.md")
        write("docs/c.txt")
        write("docs/image.png")
        write("docs/node_modules/x.md")
        write("docs/.git/HEAD.md")
        write("docs/artifacts/eval-report.json.md")
        write("other/d.md")
        val scan = Corpus().scan(listOf("$tmp/docs/**/*.md", "$tmp/docs/*.txt"))
        assertThat(scan.documents.map { it.title }).containsExactly("a.md", "deep/b.md", "c.txt")
        assertThat(scan.documents.map { it.source }).containsExactly("$tmp/docs/**/*.md", "$tmp/docs/**/*.md", "$tmp/docs/*.txt")
        assertThat(scan.skipped).isEmpty()
        val a = scan.documents.first()
        assertThat(a.uri).isEqualTo(tmp.resolve("docs/a.md").toAbsolutePath().toString())
        assertThat(a.sha).isEqualTo(Corpus.sha256("content of docs/a.md"))
    }

    @Test
    fun `oversized and non UTF-8 files are skipped with a reason, a missing root too`() {
        write("docs/big.md", "x".repeat(2_000))
        Files.write(tmp.resolve("docs/bin.md"), byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xC0.toByte()))
        write("docs/ok.md")
        val scan = Corpus(maxBytes = 1_000).scan(listOf("$tmp/docs/*.md", "$tmp/nowhere/*.md"))
        assertThat(scan.documents.map { it.title }).containsExactly("ok.md")
        assertThat(scan.skipped).hasSize(3)
        assertThat(scan.skipped.joinToString()).contains("bytes > 1000").contains("not UTF-8").contains("not a directory")
    }

    @Test
    fun `nushell scripts are indexed under a nu glob`() {
        write("mods/list.nu", "def replicate [] { [] }")
        write("mods/logo.png")
        val scan = Corpus().scan(listOf("$tmp/mods/*.nu"))
        assertThat(scan.documents.map { it.title }).containsExactly("list.nu")
    }

    @Test
    fun `go sources are indexed under a go glob while go test files stay out`() {
        write("lessons/28_timers.go", "package main")
        write("lessons/28_timers_test.go", "package main")
        write("lessons/README.md")
        val scan = Corpus().scan(listOf("$tmp/lessons/*.go", "$tmp/lessons/*.md"))
        assertThat(scan.documents.map { it.title }).containsExactly("28_timers.go", "README.md")
    }

    @Test
    fun `eval fixtures, test resources, the agent's plans and the eval's data are never corpus content`() {
        write("bot/core/src/main/resources/eval/corpus/distractor-trip.md")
        write("bot/core/src/test/resources/corpus/distractor-bariloche.md")
        write("bot/docs/adr/ADR-013.md")
        write("bot/.zcode/plans/plan-session_0c15be53.md")
        write("bot/evals/suites/questions.md")
        val scan = Corpus(prunedPathParts = Corpus.REPO_PRUNED_PATH_PARTS).scan(listOf("$tmp/bot/**/*.md"))
        assertThat(scan.documents.map { it.title }).containsExactly("docs/adr/ADR-013.md")
    }

    @Test
    fun `a document that is not English stays out of the corpus with a reason`() {
        write("docs/spanish.md", "El owner quiere que todo el código se escriba de una sola forma y sin errores, " +
            "desde el inicio hasta el final, para que nadie tenga que adivinar nada.")
        write("docs/quoted.kt", "// The bot answers the owner in Spanish: the words are data, the code is not.\nval ready = \"listo para continuar\"")
        write("docs/english.md")
        val scan = Corpus().scan(listOf("$tmp/docs/*"))
        assertThat(scan.documents.map { it.title }).containsExactly("english.md", "quoted.kt")
        assertThat(scan.skipped).singleElement().asString()
            .contains("spanish.md: not English (9 Spanish and 0 English stopwords)")
    }

    @Test
    fun `a bilingual prose file leaves the corpus - a code file stays`() {
        // Balanced: enough Spanish AND more English stopwords, so the
        // Spanish-dominant rule alone would keep BOTH files. Prose (md) is
        // refused at the document floor; the same words in code (kt) stay
        // (ADR-009 rule 5: code is code).
        val bilingual = "Este documento mezcla los dos idiomas del store que con una como " +
            "más pero muy sin sobre también, while the and for with that this from are " +
            "not you have has was were will which their would about there when what."
        write("docs/mixed.md", bilingual)
        write("docs/Mixed.kt", bilingual)
        write("docs/english.md")
        val scan = Corpus().scan(listOf("$tmp/docs/*"))
        assertThat(scan.documents.map { it.title }).containsExactly("Mixed.kt", "english.md")
        assertThat(scan.skipped).singleElement().asString()
            .contains("mixed.md: not English (")
    }

    @Test
    fun `every repo test source set is pruned like the other working files`() {
        write("bot/tests/helpers.py")
        write("bot/app/src/test/kotlin/LockTest.kt")
        write("bot/app/src/jvmTest/kotlin/MultiplatformTest.kt")
        write("bot/app/src/commonTest/kotlin/SharedTest.kt")
        write("bot/app/src/nativeTest/kotlin/NativeTest.kt")
        write("bot/app/src/testFixtures/kotlin/Fixture.kt")
        write("bot/.worktrees/agent-x/src/Feature.kt")
        write("bot/.nu-orphans-archive/old.nu")
        write("bot/docs/keep.md")
        val scan = Corpus(prunedPathParts = Corpus.REPO_PRUNED_PATH_PARTS).scan(listOf("$tmp/bot/**/*"))
        assertThat(scan.documents.map { it.title }).containsExactly("docs/keep.md")
    }

    @Test
    fun `a caller can add prune parts without changing the corpus defaults`() {
        write("docs/keep.md")
        write("docs/scratch/skip.md")
        val scan = Corpus().scan(listOf("$tmp/docs/**/*.md"), extraPrunedPathParts = listOf("/scratch/"))
        assertThat(scan.documents.map { it.title }).containsExactly("keep.md")
    }

    @Test
    fun `the same file reached by two globs is indexed once`() {
        write("docs/a.md")
        val scan = Corpus().scan(listOf("$tmp/docs/*.md", "$tmp/**/*.md"))
        assertThat(scan.documents).hasSize(1)
    }

    @Test
    fun `a closed frontmatter title replaces the path while an invalid block does not`() {
        write("docs/ambiguous.md", "---\ntitle: \"Rerank winner guard and candidate window\"\n---\n# Body")
        write("docs/unclosed.md", "---\ntitle: Never trusted\n# Body")
        write("docs/blank.md", "---\ntitle: \"  \"\n---\n# Body")
        val scan = Corpus().scan(listOf("$tmp/docs/*.md"))
        assertThat(scan.documents.map { it.title })
            .containsExactly("Rerank winner guard and candidate window", "blank.md", "unclosed.md")
        assertThat(scan.documents.first().uri).isEqualTo(tmp.resolve("docs/ambiguous.md").toAbsolutePath().toString())
    }
}
