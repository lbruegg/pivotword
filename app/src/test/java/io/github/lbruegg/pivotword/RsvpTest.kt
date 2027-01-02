package io.github.lbruegg.pivotword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RsvpTest {
    /** Paragraphs below each other. */
    private fun page(vararg texts: String) =
        texts.mapIndexed { i, text -> Fragment(text, 0, i * 100, 500, i * 100 + 50) }

    @Test fun splitsWordsAndMarksParagraphEnds() = assertEquals(
        listOf(Word("One"), Word("two.", true), Word("Three", true)),
        toWords(page("One  two.", " ", "Three")),
    )

    @Test fun splitsAtDashBetweenWords() =
        assertEquals(listOf("wait—", "what"), toWords(page("wait—what")).map { it.text })

    @Test fun joinsTextAroundLinks() = assertEquals(
        listOf(Word("to"), Word("read"), Word("fast."), Word("Next", true)),
        toWords(listOf(
            Fragment("to ", 0, 0, 50, 40), Fragment("read", 50, 0, 100, 40),
            Fragment(" fast", 100, 0, 150, 40), Fragment(".", 149, 0, 155, 40),
            Fragment(" Next", 0, 0, 500, 90),
        )),
    )

    @Test fun joinsLinkAtLineBreak() = assertEquals(
        listOf(Word("and"), Word("then"), Word("more", true), Word("Next", true)),
        toWords(listOf(
            Fragment("and then ", 0, 0, 500, 50), Fragment("more", 0, 68, 100, 118),
            Fragment("Next", 0, 136, 100, 186), // no space at the edge: separate paragraph
        )),
    )

    @Test fun keepsNarrowSpaceBesideLink() = assertEquals(
        listOf(Word("references"), Word("but", true)),
        toWords(listOf(Fragment("references", 655, 958, 925, 1000), Fragment("but", 930, 958, 1000, 1000))),
    )

    @Test fun keepsSpaceAfterWrappedText() = assertEquals(
        listOf("ends", "with", "reference", "next."),
        toWords(listOf(
            Fragment("ends with", 0, 0, 500, 200), Fragment("reference", 210, 150, 330, 200),
            Fragment("next", 340, 150, 400, 200), Fragment(".", 400, 150, 410, 200),
        )).map { it.text },
    )

    @Test fun keepsSpaceBeforeWrappedText() = assertEquals(
        listOf("docs", "for", "more"),
        toWords(listOf(Fragment("docs", 300, 0, 400, 50), Fragment("for more", 0, 0, 1000, 120))).map { it.text },
    )

    @Test fun ignoresOnePixelOverlapBetweenParagraphs() = assertEquals(
        listOf(Word("end.", true), Word("Next", true)),
        toWords(listOf(Fragment("end.", 0, 0, 500, 51), Fragment("Next", 0, 50, 500, 100))),
    )

    @Test fun separatesTabsAndColumns() = assertEquals(
        listOf(Word("Article"), Word("Talk", true), Word("Top", true)),
        toWords(listOf(
            Fragment("Article", 0, 500, 100, 540), Fragment("Talk", 133, 500, 200, 540),
            Fragment("Top", 0, 100, 100, 140), // further up: new paragraph
        )),
    )

    @Test fun pivotSkipsLeadingQuote() {
        assertEquals(1, pivotIndex("\"I"))
        assertEquals(2, pivotIndex("\"Who"))
        assertEquals(2, pivotIndex("reader"))
        assertTrue(pivotIndex("...") in 0..2)
    }

    @Test fun pausesAtPunctuation() {
        assertEquals(240, delayMs(Word("text"), 250))
        assertEquals(360, delayMs(Word("text,"), 250))
        assertEquals(480, delayMs(Word("text.\""), 250))
        assertEquals(336, delayMs(Word("incredible"), 250))
    }

    @Test fun jumpsToSentenceStartThenPrevious() {
        val words = toWords(page("A b. C d e."))
        assertEquals(2, previousSentence(words, 4))
        assertEquals(0, previousSentence(words, 2))
        assertEquals(0, previousSentence(words, 0))
    }

    private fun startAt(fragments: List<Fragment>, x: Int, y: Int): String {
        val hit = fragmentAt(fragments, x, y)
        return toWords(fragments).drop(sentenceAt(fragments, hit, estimatedOffset(fragments[hit], x, y)))
            .joinToString(" ") { it.text }
    }

    @Test fun startsAtTappedParagraph() {
        val page = page("One a.", "Two b.", "Three c.")
        assertEquals("One a. Two b. Three c.", startAt(page, 10, 0))
        assertEquals("Two b. Three c.", startAt(page, 10, 125))
        assertEquals("Three c.", startAt(page, 10, 170)) // gap: the next paragraph
        assertEquals("Three c.", startAt(page, 10, 900)) // below the text: the last one
    }

    @Test fun tapBesideTextIgnoresMenuListedFirst() {
        val page = listOf(Fragment("Menu", 0, 1800, 500, 1900), Fragment("Side.", 600, 0, 700, 1700)) + page("A.", "B.")
        assertEquals("B.", startAt(page, 10, 70))
        assertEquals("A. B.", startAt(page, 520, 20))
    }

    @Test fun startsAtTappedSentenceInLongParagraph() {
        val page = listOf(Fragment(" One two three. Four five six. Seven eight nine.", 0, 0, 100, 300))
        assertEquals("One two three. Four five six. Seven eight nine.", startAt(page, 10, 0))
        assertEquals("Four five six. Seven eight nine.", startAt(page, 10, 150))
        assertEquals("Seven eight nine.", startAt(page, 10, 299))
    }

    @Test fun startsAtTappedSentenceInOneLine() {
        val line = listOf(Fragment("No. Yes it is. Done.", 0, 0, 400, 50))
        assertEquals("No. Yes it is. Done.", startAt(line, 5, 45))
        assertEquals("Yes it is. Done.", startAt(line, 200, 5))
        assertEquals("Done.", startAt(line, 390, 5))
    }

    @Test fun estimatesThePositionInVeryLongText() =
        assertEquals(25_000, estimatedOffset(Fragment("x".repeat(50_000), 0, 0, 1000, 66_000), 100, 33_000))

    @Test fun startsAtSentenceAroundLetter() {
        val text = "One two. Three four."
        fun from(offset: Int) = sentenceAt(listOf(Fragment(text, 0, 0, 100, 100)), 0, offset)
        assertEquals(0, from(0))
        assertEquals(0, from(text.indexOf("two.")))
        assertEquals(2, from(text.indexOf("Three")))
        assertEquals(2, from(text.lastIndex))
    }

    /** 10 letters per line, each 10 wide and 20 high. */
    private fun letter(i: Int, scrolled: Int) =
        Box(i % 10 * 10f, i / 10 * 20f - scrolled, i % 10 * 10f + 10, i / 10 * 20f + 20 - scrolled)

    @Test fun findsLetterInLongScrolledText() {
        var asked = 0
        // Like Chrome: letters outside lie at the edge without any height.
        val found = letterAt(100_000, 35f, 110f) { start, count ->
            asked += count
            List(count) { i -> letter(start + i, 40_000).let { it.copy(top = it.top.coerceIn(0f, 500f), bottom = it.bottom.coerceIn(0f, 500f)) } }
        }
        assertEquals(20_053, found)
        assertTrue("$asked", asked < 1000)
    }

    @Test fun findsLetterWhenOnlyVisibleOnesAreKnown() {
        // Like TextView: nothing for letters outside and for line breaks.
        fun find(x: Float, y: Float) = letterAt(30_000, x, y) { start, count ->
            List(count) { i -> letter(start + i, 40_000).takeIf { it.top in 0f..480f && (start + i) % 10 != 9 } }
        }
        assertEquals(20_053, find(35f, 110f))
        assertEquals(20_000, find(-5f, -30f))
        assertEquals(20_248, find(500f, 900f))
    }

    @Test fun leadingSpaceWithoutPositionDoesNotSlowTheSearch() {
        var asked = 0
        val found = letterAt(100_000, 35f, 110f) { start, count ->
            asked += count
            List(count) { i -> letter(start + i, 40_000).takeIf { start + i > 0 } }
        }
        assertEquals(20_053, found)
        assertTrue("$asked", asked < 1000)
    }

    @Test fun reportsMissingLetterPositions() {
        assertEquals(null, letterAt(5000, 10f, 10f) { _, _ -> null })
        assertEquals(null, letterAt(5000, 10f, 10f) { _, count -> List(count) { null } })
    }

    @Test fun tappedLinkStartsAtItsSentence() = assertEquals(
        "Go to this link now.",
        startAt(listOf(
            Fragment("End. Go to ", 0, 0, 200, 40), Fragment("this link", 200, 0, 300, 40),
            Fragment(" now.", 300, 0, 400, 40),
        ), 250, 20),
    )

    private fun unread(previous: List<String>, visible: List<String>) =
        unreadFragments(page(*previous.toTypedArray()), page(*visible.toTypedArray())).map { it.text }

    @Test fun dropsOverlapAfterScroll() {
        assertEquals(listOf("d"), unread(listOf("a", "b", "c"), listOf("b", "c", "d")))
        assertEquals(emptyList<String>(), unread(listOf("a", "b"), listOf("a", "b")))
        assertEquals(emptyList<String>(), unread(listOf("a", "b", "c"), listOf("b", "c")))
        assertEquals(listOf("c"), unread(listOf("a", "b"), listOf("c")))
        assertEquals(listOf("x"), unread(listOf("a", "...", "..."), listOf("...", "...", "x")))
        assertEquals(listOf("c"), unread(listOf("a", "b"), listOf("a", "b", "c")))
        assertEquals(listOf("a"), unread(emptyList(), listOf("a")))
    }

    @Test fun ignoresFixedHeaderAndFooter() {
        assertEquals(listOf("p4"), unread(listOf("p1", "p2", "p3", "Cookies"), listOf("p3", "p4", "Cookies")))
        assertEquals(listOf("p3"), unread(listOf("Menu", "p1", "p2"), listOf("Menu", "p2", "p3")))
        assertEquals(listOf("p3"), unread(listOf("Menu", "p1", "p2", "OK"), listOf("Menu", "p2", "p3", "OK")))
    }

    @Test fun keepsTextBeforeAccidentalShortMatch() = assertEquals(
        listOf("a", "...", "b"),
        unread(listOf("x", "..."), listOf("a", "...", "b")),
    )

    private fun spoken(text: String) = text.split(" ").map { Word(it) }

    @Test fun findsTheWordByItsNeighbours() {
        val read = spoken("the cat saw the dog and the bird near the old house")
        assertEquals(4, findWord(read, 6, spoken("saw the dog and the bird near the old house")))
        assertEquals(null, findWord(read, 6, spoken("somewhere else the sun was shining on the hill")))
        assertEquals(0, findWord(spoken("End."), 0, spoken("End.")))
    }

    @Test fun similarParagraphIsNotMistakenForTheRightOne() {
        fun page(numbers: IntRange) = toWords(numbers.map {
            Fragment("M$it This is sentence number $it, written for a test. It has a comma, a few more words, and then it stops.", 0, it * 100, 900, it * 100 + 50)
        })
        val read = page(1..7)
        for (at in read.indices) {
            assertEquals(at, findWord(read, at, page(1..9)))
            assertEquals((at - 3 * 22).takeIf { it >= 0 }, findWord(read, at, page(4..11)))
        }
    }

    @Test fun findsTheWordInACutOffParagraphBelowAFixedHeader() {
        val header = listOf(Word("Menu"), Word("Login", endsParagraph = true))
        assertEquals(3, findWord(spoken("a b c d e f g h i"), 5, header + spoken("e f g h i")))
    }

    @Test fun findsTheWordWhenTheLinkBeforeItHasScrolledOff() {
        val link = Fragment("link", 210, 0, 300, 40)
        val rest = Fragment(", more text follows here now and wraps on.", 0, 0, 500, 120)
        val visible = toWords(listOf(rest))
        for (start in listOf(listOf(Fragment("See the", 0, 0, 200, 40), link), listOf(link))) {
            val read = toWords(start + rest)
            assertEquals(2, findWord(read, read.indexOfFirst { it.text == "text" }, visible))
            assertEquals(read.indexOfFirst { it.text == "text" }, findWord(visible, 2, read)) // scrolled the other way
        }
    }

    @Test fun findsTheWordWhenTheLinkAfterItIsBelowTheScreen() {
        val start = Fragment("Some more text comes before the (", 0, 0, 400, 40)
        val read = toWords(listOf(start, Fragment("link", 400, 0, 480, 40), Fragment(") and after it.", 480, 0, 700, 40)))
        assertEquals("(link)", read[6].text)
        assertEquals(2, findWord(read, 2, toWords(listOf(start))))
    }

    @Test fun numberedParagraphIsNotMistakenForAnother() {
        val other = spoken("11. all of this is the same text")
        assertEquals(null, findWord(spoken("1. all of this is the same text"), 3, other))
        assertEquals(null, findWord(spoken("Item 1. all of this is the same text"), 4, other))
    }

    @Test fun everyWordIsFoundInItsFragment() {
        val fragments = listOf(
            Fragment("One two—three ", 0, 0, 200, 40), Fragment("link", 200, 0, 300, 40),
            Fragment("ed, four – five.", 300, 0, 500, 40), Fragment("  Next\nparagraph a—1 end", 0, 100, 500, 140),
        )
        val words = toWords(fragments)
        assertEquals("linked,", words[3].text)
        val found = words.indices.map { i -> wordPlace(fragments, i).let { (hit, range) -> fragments[hit].text.substring(range) } }
        assertEquals(words.map { if (it.text == "linked,") "link" else it.text }, found)
    }

    @Test fun estimatesTheLineOfAWord() {
        val fragment = Fragment("x".repeat(100), 0, 100, 500, 300)
        assertEquals(100f, estimatedLine(fragment, 0).top, 0.1f)
        assertTrue(estimatedLine(fragment, 99).bottom in 295f..300f)
        assertEquals(40f, estimatedLine(Fragment("Title", 0, 0, 900, 40), 3).bottom, 0.1f)
    }
}
