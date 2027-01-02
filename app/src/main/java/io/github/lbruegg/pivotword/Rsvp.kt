package io.github.lbruegg.pivotword

import kotlin.math.sqrt

data class Word(val text: String, val endsParagraph: Boolean = false)

private const val CLOSERS = "\"'”’»)]*"

/** A piece of text with its position on the screen, as Android reports it. */
data class Fragment(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun continuesWith(next: Fragment): Boolean {
        val overlap = minOf(bottom, next.bottom) - maxOf(top, next.top)
        val sameLine = overlap > minOf(height, next.height) / 4
        // If the line breaks right at a link, only the space at the edge shows that the pieces belong together.
        val nextLine = next.top >= bottom && next.top - bottom < next.height &&
            (text.last().isWhitespace() || next.text.first().isWhitespace())
        return sameLine || nextLine
    }

    /** Browsers often leave out the space next to links. Then only the gap on the screen gives it away. */
    fun needsSpaceBefore(next: Fragment): Boolean {
        // The frame of wrapped text spans all its lines, so the gap can't be measured.
        val wrapped = maxOf(height, next.height) > minOf(height, next.height) * 3 / 2
        if (!wrapped) return next.left - right > height / 12
        return next.text.first().isLetterOrDigit() && (text.last().isLetterOrDigit() || text.last() in ".,;:!?")
    }

    private val height get() = bottom - top
}

fun toWords(fragments: List<Fragment>): List<Word> = toParagraphs(fragments).flatMap { paragraph ->
    // Split after dashes, otherwise two words become one long word.
    val parts = paragraph.replace(Regex("(?<=\\p{L})([—–])(?=\\p{L})"), "$1 ")
        .split(Regex("\\s+")).filter { it.isNotEmpty() }
    parts.mapIndexed { i, part -> Word(part, i == parts.lastIndex) }
}

/** Web pages split paragraphs at every link; this puts the pieces back together. */
private fun toParagraphs(fragments: List<Fragment>): List<String> {
    val paragraphs = mutableListOf<StringBuilder>()
    var previous: Fragment? = null
    for (fragment in fragments) {
        val before = previous
        if (before == null || !before.continuesWith(fragment)) paragraphs += StringBuilder()
        else if (before.needsSpaceBefore(fragment)) paragraphs.last().append(" ")
        paragraphs.last().append(fragment.text)
        previous = fragment
    }
    return paragraphs.map { it.toString() }
}

fun endsSentence(word: Word): Boolean =
    word.endsParagraph || word.text.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in ".!?…" } == true

/** Index of the letter the eye should rest on. */
fun pivotIndex(text: String): Int {
    val first = text.indexOfFirst { it.isLetterOrDigit() }
    if (first < 0) return text.length / 2
    val length = text.indexOfLast { it.isLetterOrDigit() } - first + 1
    return first + when {
        length <= 1 -> 0
        length <= 5 -> 1
        length <= 9 -> 2
        length <= 13 -> 3
        else -> 4
    }
}

fun delayMs(word: Word, wpm: Int): Long {
    val pause = when {
        word.endsParagraph -> 2.4
        endsSentence(word) -> 2.0
        word.text.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in ",;:—–" } == true -> 1.5
        else -> 1.0
    }
    val long = if (word.text.length > 9) 0.4 else 0.0
    return (60_000.0 / wpm * (pause + long)).toLong()
}

/** Start of the current sentence, or of the previous one if already there. */
fun previousSentence(words: List<Word>, index: Int): Int {
    var i = index - 1
    while (i > 0 && !endsSentence(words[i - 1])) i--
    return i.coerceAtLeast(0)
}

/** Index of the piece of text at a point on the screen; beside the text, the nearest one level with it or below. */
fun fragmentAt(fragments: List<Fragment>, x: Int, y: Int): Int =
    fragments.indices.filter { fragments[it].bottom > y }.minByOrNull {
        val down = maxOf(fragments[it].top - y, 0)
        val aside = maxOf(fragments[it].left - x, x - fragments[it].right, 0)
        down * 4 + aside // To the right of a short line, that line is more likely meant than the next one.
    } ?: fragments.indices.maxBy { fragments[it].bottom }

/** Frame of a letter on the screen. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

private const val LETTERS_PER_REQUEST = 1000
private const val LETTERS_PER_LINE = 300

/**
 * Position of the letter closest to the point, or null if no letter positions are known.
 * [boxes] returns the frames from a given position on. That is slow, so the line is found by bisection.
 */
fun letterAt(length: Int, x: Float, y: Float, boxes: (start: Int, count: Int) -> List<Box?>?): Int? {
    fun from(start: Int, count: Int) = boxes(start, minOf(count, length - start)).orEmpty()
    // Browsers know all letters, text fields only the visible ones.
    var low = if (from(0, 10).any { it != null }) 0 else (0 until length step LETTERS_PER_REQUEST).firstNotNullOfOrNull { start ->
        from(start, LETTERS_PER_REQUEST).indexOfFirst { it != null }.takeIf { it >= 0 }?.plus(start)
    } ?: return null
    val first = low
    var high = length
    while (low < high) {
        val middle = (low + high) / 2
        // Line breaks often have no frame, then the next letter counts. Without one, the screen ends here.
        val box = from(middle, 10).firstOrNull { it != null }
        if (box != null && box.bottom <= y) low = middle + 1 else high = middle
    }
    // Below the text, its last line counts.
    val start = if (from(low, 10).any { it != null }) low else (low - LETTERS_PER_LINE).coerceAtLeast(first)
    return from(start, LETTERS_PER_LINE).withIndex().filter { it.value != null }.minByOrNull { (_, box) ->
        val aside = maxOf(box!!.left - x, x - box.right, 0f)
        val away = maxOf(box.top - y, y - box.bottom, 0f)
        away * 10_000 + aside // First the line, then the position in it.
    }?.let { start + it.index }
}

/** Estimated position in the text if Android only reports the frame of the piece of text and not of its letters. */
fun estimatedOffset(fragment: Fragment, x: Int, y: Int): Int = with(fragment) {
    // Letters are about half as wide as they are high. If there is more room, the text is on one line.
    val length = text.length.toLong() // Int would overflow for very long text.
    val oneLine = right - left > length * (bottom - top) / 5
    (if (oneLine) length * (x - left) / (right - left) else length * (y - top) / (bottom - top)).toInt()
}

/** Index of the first word of the sentence at this position in the piece of text. */
fun sentenceAt(fragments: List<Fragment>, hit: Int, offset: Int): Int {
    val text = fragments[hit].text
    val end = offset.coerceIn(text.indexOfFirst { !it.isWhitespace() }, text.lastIndex) + 1
    val words = toWords(fragments.take(hit) + fragments[hit].copy(text = text.take(end)))
    return previousSentence(words, words.size)
}

/**
 * What is new compared to the previous screen. Text at the very top or bottom of both screens is fixed
 * (header, cookie notice) or already read; in between, the end of one overlaps the start of the other.
 */
fun unreadFragments(previous: List<Fragment>, visible: List<Fragment>): List<Fragment> {
    val before = previous.map { it.text }
    val now = visible.map { it.text }
    val shorter = minOf(before.size, now.size)
    val footer = (0 until shorter).takeWhile { before[before.lastIndex - it] == now[now.lastIndex - it] }.size
    val header = (0 until shorter - footer).takeWhile { before[it] == now[it] }.size
    val oldText = before.subList(header, before.size - footer)
    val newText = now.subList(header, now.size - footer)
    val overlap = (minOf(oldText.size, newText.size) downTo 1)
        .firstOrNull { oldText.takeLast(it) == newText.take(it) } ?: 0
    return visible.subList(header + overlap, visible.size - footer)
}

private const val CONTEXT_WORDS = 10
private const val MIN_CONTEXT = 4

/** First and last word of the paragraph that contains the word [at]. */
private fun paragraphAround(words: List<Word>, at: Int): Pair<Int, Int> {
    val start = (at - 1 downTo 0).firstOrNull { words[it].endsParagraph }?.plus(1) ?: 0
    val end = (at..words.lastIndex).firstOrNull { words[it].endsParagraph } ?: words.lastIndex
    return start to end
}

/**
 * Whether one is the rest of the other because a link in the middle of the word is off the screen ("link," and ",").
 * [more] is the number of words by which the spoken paragraph goes on beyond the visible one, negative the other way.
 * If it is 0, only punctuation counts as a rest; otherwise "1." would match "11.".
 */
private fun cutOff(spoken: String, visible: String, more: Int, atStart: Boolean): Boolean {
    val visibleIsRest = if (more == 0) visible.length < spoken.length else more > 0
    val (rest, whole) = if (visibleIsRest) visible to spoken else spoken to visible
    if (more == 0 && rest.any { it.isLetterOrDigit() }) return false
    return if (atStart) whole.endsWith(rest) else whole.startsWith(rest)
}

/**
 * Where the word [at] from [spoken] is in [visible]. Its whole paragraph has to match as far as it is visible;
 * if there are several matches, the words before and after decide.
 */
fun findWord(spoken: List<Word>, at: Int, visible: List<Word>): Int? {
    val (start, end) = paragraphAround(spoken, at)
    fun matches(j: Int): Boolean {
        // The start or the end of the visible paragraph may be missing.
        val (first, last) = paragraphAround(visible, j)
        val from = maxOf(start - at, first - j)
        val to = minOf(end - at, last - j)
        return (from..to).all {
            val a = spoken[at + it].text
            val b = visible[j + it].text
            a == b || it == from && cutOff(a, b, (first - j) - (start - at), atStart = true) ||
                it == to && cutOff(a, b, (end - at) - (last - j), atStart = false)
        }
    }
    fun same(j: Int, distances: IntProgression) = distances.takeWhile {
        val word = spoken.getOrNull(at + it)
        word != null && word.text == visible.getOrNull(j + it)?.text
    }.size
    val needed = minOf(MIN_CONTEXT, spoken.size - 1, visible.size - 1)
    return visible.indices.filter { visible[it].text == spoken[at].text && matches(it) }
        .map { it to same(it, 1..end - at + CONTEXT_WORDS) + same(it, -1 downTo start - at - CONTEXT_WORDS) }
        .filter { it.second >= needed }
        .maxByOrNull { it.second }?.first
}

/** One word by the same rules as in [toWords], also split at dashes. */
private val WORD = Regex("\\S+?(?:(?<=\\p{L}[—–])(?=\\p{L})|(?=\\s|$))")

/** Piece of text, and position in it, of the word [index] from toWords([fragments]). */
fun wordPlace(fragments: List<Fragment>, index: Int): Pair<Int, IntRange> {
    var hit = 0
    var high = fragments.lastIndex
    while (hit < high) {
        val middle = (hit + high) / 2
        if (toWords(fragments.take(middle + 1)).size > index) high = middle else hit = middle + 1
    }
    val before = toWords(fragments.take(hit)).size
    val inside = WORD.findAll(fragments[hit].text).toList()
    // If the piece of text starts in the middle of a word, the rest of that word belongs to the previous one.
    val shared = before + inside.size - toWords(fragments.take(hit + 1)).size
    return hit to inside[index - before + shared].range
}

/** Estimated line of a position if Android only reports the frame of the piece of text. */
fun estimatedLine(fragment: Fragment, offset: Int): Box = with(fragment) {
    val height = (bottom - top).toFloat()
    // As in estimatedOffset: letters are about half as wide as they are high.
    val line = minOf(height, sqrt(2 * height * (right - left) / text.length))
    val y = top + (height - line) * offset / text.length
    Box(left.toFloat(), y, right.toFloat(), y + line)
}
