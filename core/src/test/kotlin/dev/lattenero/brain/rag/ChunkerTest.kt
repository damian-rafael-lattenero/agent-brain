package dev.lattenero.brain.rag

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ChunkerTest {
    private val chunker = Chunker(targetChars = 400, overlapChars = 60)

    @Test
    fun `empty and blank input give no chunks`() {
        assertThat(chunker.chunk("Doc", "")).isEmpty()
        assertThat(chunker.chunk("Doc", "  \n\n ")).isEmpty()
    }

    @Test
    fun `text without headings lives under the title`() {
        val chunks = chunker.chunk("Readme", "just a paragraph\n\nand another")
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0].heading).isEqualTo("Readme")
        assertThat(chunks[0].content).startsWith("Readme\n").contains("just a paragraph").contains("and another")
        assertThat(chunks[0].ordinal).isZero
    }

    @Test
    fun `headings build a chain and the intro keeps the title`() {
        val text = """
            intro line
            # Guide
            guide intro
            ## Quickstart
            run make up
            ### Details
            fine print
            ## Concepts
            phases and laws
            # Reference
            api table
        """.trimIndent()
        val sections = chunker.sections("KAP", text)
        assertThat(sections.map { it.heading }).containsExactly(
            "KAP", "KAP > Guide", "KAP > Guide > Quickstart", "KAP > Guide > Quickstart > Details",
            "KAP > Guide > Concepts", "KAP > Reference",
        )
        assertThat(sections.map { it.text }).containsExactly(
            "intro line", "guide intro", "run make up", "fine print", "phases and laws", "api table",
        )
    }

    @Test
    fun `a hash inside a fenced code block is not a heading`() {
        val text = "# Real\n```bash\n# not a heading\necho hi\n```\nafter the fence"
        val chunks = Chunker(targetChars = 200, overlapChars = 0).chunk("T", text)
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0].heading).isEqualTo("T > Real")
        assertThat(chunks[0].content).contains("# not a heading").contains("after the fence")
    }

    @Test
    fun `a python comment stays in the chunk body`() {
        val text = "def settled():\n    # 12:33 storm: keyed by position\n    key = stable()\n    return key"
        val chunks = chunker.chunk("reasoning.py", text, markdown = false)
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0].heading).isEqualTo("reasoning.py")
        assertThat(chunks[0].content)
            .contains("# 12:33 storm: keyed by position")
            .contains("key = stable()")
    }

    @Test
    fun `markdown classification is by extension, not by the presence of hashes`() {
        assertThat(Chunker.isMarkdown("docs/README.md")).isTrue()
        assertThat(Chunker.isMarkdown("README")).isTrue()
        assertThat(Chunker.isMarkdown("src/reasoning.py")).isFalse()
        assertThat(Chunker.isMarkdown("scripts/run.nu")).isFalse()
    }

    @Test
    fun `small sections are packed together up to the target`() {
        val text = (1..6).joinToString("\n") { "## S$it\nshort body $it" }
        val chunks = chunker.chunk("T", text)
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0].content).contains("short body 1").contains("short body 6")
        assertThat(chunks[0].heading).isEqualTo("T > S1")
    }

    @Test
    fun `an oversized paragraph is split into overlapping windows and nothing exceeds the bound`() {
        val words = (1..300).joinToString(" ") { "w$it" }
        val chunks = chunker.chunk("T", words)
        assertThat(chunks.size).isGreaterThan(1)
        chunks.forEach { assertThat(it.chars).isLessThanOrEqualTo(400 + 60 + "T\n".length + Chunker.SEPARATOR.length) }
        assertThat(chunks.map { it.ordinal }).isEqualTo(chunks.indices.toList())
        val joined = chunks.joinToString(" ") { it.content }
        assertThat(joined).contains("w1 ").contains("w300")
        // consecutive windows share text
        val tailOfFirst = chunks[0].content.takeLast(20)
        assertThat(chunks[1].content).contains(tailOfFirst.substringAfter(" "))
    }

    @Test
    fun `a new chunk starts with the tail of the previous one, cut at whitespace`() {
        val a = "## A\n" + (1..30).joinToString(" ") { "alpha$it" }
        val b = "## B\n" + (1..30).joinToString(" ") { "beta$it" }
        val chunks = chunker.chunk("T", "$a\n$b")
        assertThat(chunks).hasSize(2)
        val overlap = chunks[1].content.removePrefix(chunks[1].heading + "\n").substringBefore(Chunker.SEPARATOR)
        assertThat(overlap).startsWith("alpha").doesNotStartWith(" ")
        assertThat(chunks[0].content).endsWith(overlap)
    }

    /**
     * The window count law: a window that already reaches the end is the LAST
     * one. Counting by "the next start still falls inside the text" instead
     * emits a short tail window (measured 2026-12-08: a fold refactor did
     * exactly that and changed the corpus; seven top-5 misses in the first 63
     * frozen cases). A paragraph shorter than the target stays ONE piece.
     */
    @Test
    fun `a paragraph shorter than the target is one window, never a tail piece`() {
        val para = "x".repeat(85)
        val chunks = Chunker(targetChars = 200, overlapChars = 60).chunk("T", para)
        assertThat(chunks).hasSize(1)
        assertThat(chunks.single().content).endsWith(para)
    }

    @Test
    fun `windows stop at the one that reaches the end`() {
        // 450 chars, target 200, overlap 60 (step 140): windows at 0, 140, 280 —
        // the third reaches 450 and is the last. Counting by "next start is
        // still inside the text" (start + step < length) would start a fourth
        // at 420: a 30-char tail piece the corpus never had.
        val para = "x".repeat(450)
        val chunks = Chunker(targetChars = 200, overlapChars = 60).chunk("T", para)
        assertThat(chunks).hasSize(3)
        assertThat(chunks.last().content).endsWith(para.takeLast(20))
    }

    @Test
    fun `kotlin class chunks split at methods and keep kdoc with the method`() {
        val text = """
            package demo

            data class Example(val id: Int)

            class Worker {
                /** Does alpha work. */
                fun alpha(input: String): String {
                    val value = input.repeat(60)
                    return value
                }

                fun beta(input: String): String {
                    val other = input.uppercase()
                    return other
                }
            }
        """.trimIndent()
        val chunks = Chunker(targetChars = 200, overlapChars = 0)
            .chunk("demo/Worker.kt", text, markdown = false)
        assertThat(chunks.size).isGreaterThan(1)
        val alpha = chunks.first { "fun alpha" in it.content }
        assertThat(alpha.content).contains("Does alpha work.").contains("input.repeat(60)")
        val beta = chunks.first { "fun beta" in it.content }
        assertThat(beta.content).contains("input.uppercase()").doesNotContain("fun alpha")
        assertThat(chunks.joinToString("\n") { it.content })
            .contains("package demo")
            .contains("data class Example")
            .contains("class Worker")
        assertThat(chunks.map { it.ordinal }).isEqualTo(chunks.indices.toList())
    }

    @Test
    fun `nushell commands split at def while constants stay attached`() {
        val text = """
            # Fleet worker
            const MAX_ITEMS = 10

            def alpha []: nothing -> string {
                let one = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                let two = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                "alpha-output"
            }

            def beta []: nothing -> string {
                let three = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                "beta-output"
            }
        """.trimIndent()
        val chunks = Chunker(targetChars = 200, overlapChars = 0)
            .chunk("scripts/worker.nu", text, markdown = false)
        assertThat(chunks.size).isGreaterThan(1)
        assertThat(chunks.first().content).contains("const MAX_ITEMS")
        assertThat(chunks.any { "def alpha" in it.content }).isTrue()
        assertThat(chunks.any { "def beta" in it.content && "def alpha" !in it.content }).isTrue()
        assertThat(chunks.joinToString("\n") { it.content })
            .contains("# Fleet worker")
            .contains("def beta")
    }

    @Test
    fun `python functions split at top level and keep decorators attached`() {
        val text = """
            import os

            def alpha():
                one = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                two = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                return one + two

            @decorator
            def beta():
                three = "cccccccccccccccccccccccccccccccccccccccc"
                return three
        """.trimIndent()
        val chunks = Chunker(targetChars = 200, overlapChars = 0)
            .chunk("scripts/worker.py", text, markdown = false)
        assertThat(chunks.size).isGreaterThan(1)
        assertThat(chunks.any { "def alpha" in it.content }).isTrue()
        assertThat(chunks.any { "@decorator" in it.content && "def beta" in it.content }).isTrue()
        assertThat(chunks.joinToString("\n") { it.content }).contains("import os")
    }

    @Test
    fun `deterministic and parameter-checked`() {
        val text = "# A\n" + "x ".repeat(500) + "\n# B\ny"
        assertThat(chunker.chunk("T", text)).isEqualTo(chunker.chunk("T", text))
        assertThatThrownBy { Chunker(targetChars = 10) }
            .hasMessage("targetChars must be >= 200")
        assertThatThrownBy { Chunker(targetChars = 400, overlapChars = 300) }
            .hasMessage("overlapChars must be in [0, targetChars/2)")
    }
}
