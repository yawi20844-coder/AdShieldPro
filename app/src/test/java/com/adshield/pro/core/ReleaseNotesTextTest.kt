package com.adshield.pro.core

import com.adshield.pro.core.release.ReleaseNotesText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R23-F01. The defect being prevented: a remote string rendered as markup inside a
 * privacy app, and entity-encoded markup surviving a naive strip.
 */
class ReleaseNotesTextTest {

    private val tagLike = Regex("<[a-zA-Z!/]")

    private fun render(raw: String?, title: String? = "v3.3.0") = ReleaseNotesText.render(raw, title)

    @Test
    fun plainTextPassesThrough() {
        val notes = render("Fixed a crash.\nAdded a setting.")
        assertEquals(listOf("Fixed a crash.", "Added a setting."), notes.lines)
        assertFalse(notes.truncated)
        assertEquals("v3.3.0", notes.title)
    }

    @Test
    fun tagsAreStrippedAndTextKept() {
        val notes = render("<p>Fixed <b>a</b> crash</p>")
        assertEquals(listOf("Fixed a crash"), notes.lines)
    }

    @Test
    fun scriptContentIsRemovedWithTheTag() {
        val notes = render("Before <script>alert('x')</script> after")
        val body = notes.lines.joinToString(" ")
        assertFalse(body.contains("alert"))
        assertFalse(body.contains("script"))
        assertTrue(body.contains("Before"))
        assertTrue("the removed element must be counted", notes.removedElements >= 1)
    }

    @Test
    fun styleContentIsRemovedWithTheTag() {
        val notes = render("<style>body{color:red}</style>Done")
        assertFalse(notes.lines.joinToString(" ").contains("color"))
        assertTrue(notes.lines.joinToString(" ").contains("Done"))
    }

    @Test
    fun commentsAreRemoved() {
        val notes = render("Kept <!-- hidden --> also kept")
        val body = notes.lines.joinToString(" ")
        assertFalse(body.contains("hidden"))
        assertTrue(body.contains("Kept"))
    }

    @Test
    fun encodedMarkupDoesNotSurvive() {
        val notes = render("&lt;script&gt;alert(1)&lt;/script&gt;Safe text")
        val body = notes.lines.joinToString(" ")
        assertFalse("entity-encoded markup must not reappear as a tag", tagLike.containsMatchIn(body))
        assertFalse(body.contains("alert"))
        assertTrue(body.contains("Safe text"))
    }

    @Test
    fun entitiesDecodeToCharacters() {
        val notes = render("a &amp; b &lt; c &quot;q&quot;")
        assertEquals(listOf("a & b < c \"q\""), notes.lines)
    }

    @Test
    fun unknownEntitiesStayLiteral() {
        val notes = render("price &euro; 5")
        assertTrue(notes.lines.single().contains("&euro;"))
    }

    @Test
    fun numericEntitiesDecodeAndControlsAreRefused() {
        assertTrue(render("&#65;").lines.single().contains("A"))
        assertTrue(render("&#x41;").lines.single().contains("A"))
        val nul = render("a&#0;b").lines.single()
        assertFalse("a control code must not be injected", nul.contains('\u0000'))
    }

    @Test
    fun breaksBecomeNewlinesAndListItemsBecomeBullets() {
        val notes = render("<ul><li>one</li><li>two</li></ul><br>after")
        assertTrue(notes.lines.any { it == "- one" })
        assertTrue(notes.lines.any { it == "- two" })
        assertTrue(notes.lines.contains("after"))
    }

    @Test
    fun headingHashesAreRemoved() {
        assertEquals(listOf("Fixes"), render("## Fixes").lines)
        assertEquals(listOf("Fixes"), render("# Fixes").lines)
    }

    @Test
    fun linksKeepTheirTextAndLoseTheirTarget() {
        val notes = render("<a href=\"https://evil.example/x\">Read this</a>")
        val body = notes.lines.joinToString(" ")
        assertEquals("Read this", body)
        assertFalse(body.contains("evil"))
        assertFalse(body.contains("href"))
    }

    @Test
    fun imagesAreDropped() {
        val notes = render("Text <img src=\"x\" alt=\"tracker\"> more")
        val body = notes.lines.joinToString(" ")
        assertFalse(body.contains("tracker"))
        assertTrue(body.contains("Text"))
    }

    @Test
    fun anUnterminatedTagIsRemovedButProseSurvives() {
        val notes = render("keep this <span class=broken")
        val body = notes.lines.joinToString(" ")
        assertTrue(body.contains("keep this"))
        assertFalse(tagLike.containsMatchIn(body))
    }

    @Test
    fun bareAngleBracketsInProseSurvive() {
        val notes = render("if a < b then stop")
        assertTrue(notes.lines.single().contains("<"))
    }

    @Test
    fun tabsBecomeSpacesAndControlCharactersGo() {
        val notes = render("a\tb\u0007c")
        val line = notes.lines.single()
        assertFalse(line.contains('\t'))
        assertFalse(line.contains('\u0007'))
        assertTrue(line.contains("a"))
    }

    @Test
    fun blankRunsCollapse() {
        val notes = render("one\n\n\n\n\ntwo")
        assertEquals(listOf("one", "", "two"), notes.lines)
    }

    @Test
    fun longLinesAreWrappedNotCut() {
        val long = "word ".repeat(60).trim()
        val notes = render(long)
        assertTrue(notes.lines.size > 1)
        assertTrue(notes.lines.all { it.length <= ReleaseNotesText.MAX_LINE_CHARS })
        assertTrue(notes.lines.joinToString(" ").contains("word"))
    }

    @Test
    fun theLengthCapIsAppliedAndAnnounced() {
        val notes = render("line\n".repeat(400))
        assertTrue(notes.truncated)
        assertEquals(ReleaseNotesText.TRUNCATED_MARK, notes.lines.last())
        assertTrue("lines stay within the cap plus the mark", notes.lines.size <= ReleaseNotesText.MAX_LINES + 1)
    }

    @Test
    fun anEmptyOrWhitespaceNoteHasTheStatedFallback() {
        listOf(null, "", "   \n  ", "<script>x</script>").forEach { raw ->
            val notes = render(raw)
            assertEquals(ReleaseNotesText.FALLBACK, notes.lines.single())
            assertFalse(notes.truncated)
        }
    }

    @Test
    fun theTitleIsSanitisedAndLabelledForPrereleases() {
        val notes = ReleaseNotesText.render("body", "<b>v3.3.0</b> bad", prerelease = true)
        assertEquals("v3.3.0 bad (pre-release)", notes.title)
        assertFalse(notes.title.contains("<"))
        assertTrue(ReleaseNotesText.render("body", "x".repeat(400)).title.length <= ReleaseNotesText.MAX_TITLE_CHARS)
    }

    @Test
    fun nonLatinTextEmojiAndRightToLeftMarksSurvive() {
        val source = "修正しました 🙂 \u200Fעברית"
        val notes = render(source)
        assertTrue(notes.lines.single().contains("修正"))
        assertTrue(notes.lines.single().contains("🙂"))
        assertTrue(notes.lines.single().contains("\u200F"))
    }

    @Test
    fun noMarkupSurvivesAcrossAHostileSample() {
        val hostile = listOf(
            "<div><script>a</script><style>b</style>ok</div>",
            "&lt;img src=x onerror=alert(1)&gt;",
            "<a href='j' onclick='k'>t</a>",
            "<<script>>",
            "<svg/onload=alert(1)>x",
            "&#60;script&#62;y&#60;/script&#62;"
        )
        hostile.forEach { raw ->
            val body = render(raw).lines.joinToString("\n")
            assertFalse("markup survived: $raw -> $body", tagLike.containsMatchIn(body))
            assertFalse("handler survived: $raw -> $body", body.contains("onerror") || body.contains("onload"))
            assertFalse("code survived: $raw -> $body", Regex("alert\\(1\\)").containsMatchIn(body))
        }
    }

    @Test
    fun renderingIsDeterministic() {
        val raw = "<p>one</p><p>two</p>"
        assertEquals(render(raw), render(raw))
        assertEquals("v3.3.0: one", ReleaseNotesText.summary(render(raw)))
    }
}
