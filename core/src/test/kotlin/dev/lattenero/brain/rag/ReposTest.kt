// lang-ok: quoted record — "héllo" is the non-ASCII path fixture.
package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ReposTest {
    @TempDir
    lateinit var tmp: Path

    private fun write(rel: String, text: String = "content of $rel"): Path {
        val path = tmp.resolve(rel)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
        return path
    }

    @Test
    fun `the default repositories resolve to one absolute glob each, rooted at the repository`() {
        val repos = Repos(tmp).resolve()
        assertThat(repos.map { it.name })
            .containsExactly("kap", "zcode-bot-kotlin", "agent-brain")
        assertThat(repos.map { it.root })
            .containsExactlyElementsOf(Repos.DEFAULT_NAMES.map { tmp.resolve(it) })
        val glob = repos.first { it.name == "kap" }.glob
        assertThat(glob).startsWith("${tmp.resolve("kap")}/**/*.{").endsWith("}")
        assertThat(glob).contains("md", "kt")
        // Corpus cuts the walk root at the first wildcard: the glob must land exactly on the repo root.
        assertThat(Corpus().source(glob).root).isEqualTo(tmp.resolve("kap"))
        // REPO_EXTENSIONS is frozen apart from Corpus.TEXT_EXTENSIONS: the glob is the
        // documents.source key pruning matches on, so `nu` stays out until a deliberate re-key.
        assertThat(glob).doesNotContain("nu")
    }

    @Test
    fun `an unknown repository name is refused with the known ones`() {
        assertThatThrownBy { Repos(tmp).resolve(listOf("kap", "nope")) }
            .hasMessageContaining("unknown repositories: nope")
            .hasMessageContaining("agent-brain")
    }

    @Test
    fun `docs and code at any depth are scanned, noise directories and other extensions are not`() {
        write("kap/README.md")
        write("kap/docs/guide.md")
        write("kap/src/main/kotlin/App.kt")
        write("kap/build/Generated.kt")
        write("kap/.git/HEAD.md")
        write("kap/node_modules/dep/index.js")
        write("kap/assets/logo.png")
        write("zcode-bot-kotlin/docs/extra.md")

        val plan = Repos(tmp).plan(listOf("kap", "zcode-bot-kotlin"))
        assertThat(plan.scan.documents.map { it.title })
            .containsExactly("README.md", "docs/guide.md", "src/main/kotlin/App.kt", "docs/extra.md")
        assertThat(plan.report.repos.single { it.name == "kap" }.documents).isEqualTo(3)
        assertThat(plan.report.repos.single { it.name == "zcode-bot-kotlin" }.documents).isEqualTo(1)
        assertThat(plan.report.skipped).isEmpty()
    }

    @Test
    fun `the repository filter keeps only the selected repositories`() {
        write("kap/a.md")
        write("zcode-bot-kotlin/b.md")
        val plan = Repos(tmp).plan(listOf("zcode-bot-kotlin"))
        assertThat(plan.report.repos.map { it.name }).containsExactly("zcode-bot-kotlin")
        assertThat(plan.scan.documents.map { it.uri })
            .containsExactly(tmp.resolve("zcode-bot-kotlin/b.md").toAbsolutePath().toString())
        assertThat(plan.pruneKept.keys).containsExactly(plan.repositories.single().glob)
    }

    @Test
    fun `the same tree always scans to the same documents in the same order`() {
        write("kap/zeta.md")
        write("kap/docs/mid.md")
        write("kap/alpha.md")
        write("zcode-bot-kotlin/z.md")

        val first = Repos(tmp).plan(listOf("kap", "zcode-bot-kotlin"))
        val second = Repos(tmp).plan(listOf("kap", "zcode-bot-kotlin"))
        val uris = first.scan.documents.map { it.uri }
        assertThat(uris).isEqualTo(second.scan.documents.map { it.uri })
        assertThat(first.scan.documents.map { it.sha }).isEqualTo(second.scan.documents.map { it.sha })
        // Repository order is the fixed default list, paths are sorted inside each walk.
        assertThat(uris.take(3)).isSorted
        assertThat(uris.first()).endsWith("kap/alpha.md")
        assertThat(uris.last()).endsWith("zcode-bot-kotlin/z.md")
    }

    @Test
    fun `a missing repository root is reported and never prunes its old documents`() {
        write("kap/a.md")
        val plan = Repos(tmp).plan(listOf("kap", "zcode-bot-kotlin"))
        assertThat(plan.report.repos.single { it.name == "zcode-bot-kotlin" }.present).isFalse()
        assertThat(plan.report.skipped.joinToString()).contains("zcode-bot-kotlin").contains("not a directory")
        assertThat(plan.pruneKept.keys).containsExactly(plan.repositories.first { it.name == "kap" }.glob)
    }

    @Test
    fun `per repository counters add up and bytes are the utf-8 length of the file`() {
        write("kap/a.md", "héllo")
        write("zcode-bot-kotlin/b.kt", "abc")
        val report = Repos(tmp).plan(listOf("kap", "zcode-bot-kotlin")).report
        assertThat(report.documents).isEqualTo(2)
        assertThat(report.bytes).isEqualTo(6L + 3L)
        assertThat(report.repos.map { it.bytes }).containsExactly(6L, 3L)
        assertThat(report.dryRun).isTrue()
        assertThat(report.projectsDir).isEqualTo(tmp.toString())
    }
}
