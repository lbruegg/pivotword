package io.github.lbruegg.pivotword

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

private const val PREFETCH_WORDS = 25
private const val SCROLL_SETTLE_MS = 700L
private const val MAX_EMPTY_SCROLLS = 8
private const val MAX_MISSES = 6
private const val MAX_SEARCH_SCROLLS = 2
private const val UNDO_WORDS = 5
private const val UNDO_SEARCH_SCROLLS = 8
private const val LETTER_TRIES = 5
private const val LETTER_WAIT_MS = 100L
private const val MARK_AFTER_CLOSE_MS = 6000L
private const val SYSTEM_UI = "com.android.systemui"

/** Labels of controls and file names of images are not text to read. */
private val SKIPPED_CLASSES = setOf("android.widget.Button", "android.widget.Image")

class ReaderService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { readerPrefs(this) }
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }

    private var bubble: View? = null
    private var panel: View? = null
    private var hint: View? = null
    private var mark: MarkView? = null
    private var panelParams: LayoutParams? = null
    private lateinit var wordView: WordView
    private lateinit var playButton: TextView
    private lateinit var speedLabel: TextView
    private lateinit var undoButton: TextView

    private var lastVisible = emptyList<Fragment>()
    private val words = mutableListOf<Word>()
    private var index = 0
    private var playing = false
    private var atEnd = false
    private var emptyScrolls = 0
    private var misses = 0
    private var readingPackage: String? = null
    private var wpm = 250

    /** Reading position before the last restart in the reading window. */
    private class Position(val words: List<Word>, val index: Int, val visible: List<Fragment>)
    private var undo: Position? = null
    private var scrollsSinceRestart = 0
    private var search: Runnable? = null
    private var moved = 0 // Pages by which the running search has moved the text.
    private var marking = false
    private var markDue = false
    private var searched = false // Since the last pause, scrolling has been tried to find the word.
    private var undoing = false
    private var askedLetters = 0
    private var closedArea: AccessibilityNodeInfo? = null // Only this page may be searched after closing.
    private var marked: Marked? = null

    override fun onServiceConnected() {
        wpm = prefs.getInt("wpm", 250)
        prefs.registerOnSharedPreferenceChangeListener(appsChanged)
        listenToReadableApps()
        registerReceiver(screenLock, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) })
        showBubbleIfReadable()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (search == null) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) followContent() else followScroll()
        }
        showBubbleIfReadable()
    }

    private fun showBubbleIfReadable() {
        if (bubble == null && panel == null && targetRoot() != null) showBubble()
    }

    override fun onInterrupt() {
        if (playing || undoing) markPosition()
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(appsChanged)
        unregisterReceiver(screenLock)
        hideAll()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bubble?.let {
            remove(it)
            bubble = null
            if (panel == null) showBubble() else { unhidePanel(); markPosition() }
        }
        panel?.let { windowManager.updateViewLayout(it, panelParams?.also(::placePanel)) }
        followScroll()
    }

    /** Accessibility windows are shown above the lock screen; the text must not stay visible there. */
    private val screenLock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hideAll() else showBubbleIfReadable()
        }
    }

    // --- Text from the app being read ---

    // Kept as a field because SharedPreferences only holds weak references to listeners.
    private val appsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> listenToReadableApps() }

    /** After this, Android only sends the service events from the selected apps. */
    private fun listenToReadableApps() {
        // To Android, an empty list would mean "all apps", so use only our own in that case.
        val names = prefs.readableApps.ifEmpty { setOf(packageName) }.toTypedArray()
        val info = serviceInfo ?: return
        if (names.contentEquals(info.packageNames)) return
        info.packageNames = names
        serviceInfo = info
    }

    /** Window in the foreground if its app is selected; while reading, only the app being read. */
    private fun targetRoot(): AccessibilityNodeInfo? = rootInActiveWindow?.takeIf {
        val name = it.packageName?.toString()
        name in prefs.readableApps && (panel == null || name == readingPackage)
    }

    /**
     * The text area: the innermost scrollable element that is almost as large as the largest one.
     * That way a list wins over the pager that contains it. Without a scrollable area, the whole window.
     */
    private fun textArea(): AccessibilityNodeInfo? {
        val root = targetRoot() ?: return null
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Long>>()
        val bounds = Rect()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            if (node.isScrollable && !scrollsSideways(node)) {
                node.getBoundsInScreen(bounds)
                candidates += node to bounds.width().toLong() * bounds.height()
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        visit(root)
        root.getBoundsInScreen(bounds)
        val window = bounds.width().toLong() * bounds.height()
        val largest = candidates.maxOfOrNull { it.second } ?: 0
        // If the text fits on one page, often only a small bar is scrollable. That is not the one we want.
        if (largest < window / 4) return root
        return candidates.last { it.second >= largest * 0.7 }.first
    }

    /** Scrolling sideways would switch the tab, the chapter or the mail. */
    private fun scrollsSideways(node: AccessibilityNodeInfo): Boolean {
        val name = node.className?.toString().orEmpty()
        if (name.endsWith("ViewPager") || name.endsWith("HorizontalScrollView")) return true
        val actions = node.actionList
        return AccessibilityAction.ACTION_SCROLL_RIGHT in actions &&
            AccessibilityAction.ACTION_SCROLL_DOWN !in actions && AccessibilityAction.ACTION_SCROLL_UP !in actions
    }

    private fun visibleFragments(area: AccessibilityNodeInfo, nodes: MutableList<AccessibilityNodeInfo>): List<Fragment> {
        val found = mutableListOf<Fragment>()
        val areaBounds = Rect().also(area::getBoundsInScreen)
        val bounds = Rect()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser || node.isEditable || node.isPassword || node.className?.toString() in SKIPPED_CLASSES) return
            val before = found.size
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            // The text of a parent element often just repeats that of its children.
            val text = node.text?.toString()
            if (found.size > before || text.isNullOrBlank()) return
            node.getBoundsInScreen(bounds)
            // Browsers also report text outside the screen as visible, but at most as a thin strip.
            if (bounds.intersect(areaBounds) && bounds.height() > dp(2)) {
                found += Fragment(text, bounds.left, bounds.top, bounds.right, bounds.bottom)
                nodes += node
            }
        }
        visit(area)
        return found
    }

    /** Positions of the letters of an element, as far as the app reports them. */
    private inner class Letters(private val node: AccessibilityNodeInfo, private val length: Int, tries: Int = 10) {
        var failed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O
            private set
        var whole = Box(0f, 0f, 0f, 0f)
            private set
        var loading = false
            private set

        init {
            // While Chrome is still loading the positions, it reports the whole paragraph for every letter,
            // and for single spaces even afterwards.
            var left = tries
            while (true) {
                val first = ask(0, minOf(3, length)) ?: break
                whole = Rect().also(node::getBoundsInScreen).let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
                if (first.any { it != whole }) break
                if (length > 1 && left-- > 0) {
                    SystemClock.sleep(50)
                } else {
                    failed = true
                    loading = length > 1
                }
            }
        }

        // Chrome sometimes still answers the previous request. That only shows if it asked for a different count.
        private fun ask(start: Int, count: Int): List<Box?>? {
            if (failed || count == 0) return null
            askedLetters = if (count == askedLetters && count > 1) count - 1 else count
            repeat(5) {
                val boxes = letterBoxes(node, start, askedLetters)
                if (boxes == null) { failed = true; return null }
                if (boxes.size == askedLetters) return boxes
            }
            failed = true
            return null
        }

        /** At most [count] frames, sometimes one less; null for letters without a frame of their own. */
        fun boxes(start: Int, count: Int): List<Box?>? = ask(start, count)?.map { box -> box.takeIf { it != whole } }

        /** Exactly [count] frames: after an answer with one less, the full count can be asked for. */
        fun allBoxes(start: Int, count: Int): List<Box?>? =
            boxes(start, count)?.let { if (it.size < count) boxes(start, count) else it }
    }

    /** The frame of an element is cut off at the edge of the screen, but its letters still reveal the position. */
    private fun letterAt(node: AccessibilityNodeInfo, length: Int, at: Point): Int? {
        val letters = Letters(node, length)
        if (letters.failed) return null
        // Above the paragraph, its topmost visible line counts, not its start outside the screen.
        return letterAt(length, at.x.toFloat(), at.y.toFloat().coerceAtLeast(letters.whole.top + 1), letters::boxes)
            .takeUnless { letters.failed }
    }

    /** The frame including the part outside the screen, for estimates. Null if its position can't be determined. */
    private fun wholeFrame(area: AccessibilityNodeInfo, node: AccessibilityNodeInfo, visible: Fragment): Fragment? {
        val screen = Rect().also(node::getBoundsInScreen)
        val bounds = Rect().also(area::getBoundsInScreen)
        // Android cuts off this frame but reports the full height here. Browsers don't cut it off.
        @Suppress("DEPRECATION")
        val height = maxOf(Rect().also(node::getBoundsInParent).height(), screen.height())
        return when {
            screen.height() == height -> visible.copy(top = screen.top, bottom = screen.bottom)
            AccessibilityAction.ACTION_SCROLL_BACKWARD !in area.actionList || screen.top > bounds.top ->
                visible.copy(top = screen.top, bottom = screen.top + height)
            AccessibilityAction.ACTION_SCROLL_FORWARD !in area.actionList || screen.bottom < bounds.bottom ->
                visible.copy(top = screen.bottom - height, bottom = screen.bottom)
            else -> null
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private fun letterBoxes(node: AccessibilityNodeInfo, start: Int, count: Int): List<Box?>? {
        val request = Bundle()
        request.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, start)
        request.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, count)
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        if (!node.refreshWithExtraData(key, request)) return null
        @Suppress("DEPRECATION")
        return node.extras.getParcelableArray(key)?.map { box ->
            (box as? RectF)?.let { Box(it.left, it.top, it.right, it.bottom) }
        }
    }

    /** Adds what is new on the screen. False if there was nothing new. */
    private fun appendUnread(area: AccessibilityNodeInfo, nodes: MutableList<AccessibilityNodeInfo> = mutableListOf()): Boolean {
        val visible = visibleFragments(area, nodes)
        if (visible.isEmpty()) return false
        val new = unreadFragments(lastVisible, visible)
        lastVisible = visible
        words += toWords(new)
        return new.isNotEmpty()
    }

    // --- Reading ---

    /** Starts at the top of the screen or, if given, with the sentence at this point. */
    private fun startReading(at: Point? = null) {
        // A removed window still receives taps that were already on their way.
        if (panel != null || !load(at)) return
        bubble?.let(::remove)
        bubble = null
        showPanel()
        play()
    }

    /** Restarts at another place while the reading window is open; the previous place can be restored. */
    private fun restartAt(at: Point) {
        val before = Position(words.toList(), index, lastVisible)
        if (!load(at)) {
            words.clear()
            words += before.words
            index = before.index
            lastVisible = before.visible
            return markPosition()
        }
        undo = before
        scrollsSinceRestart = 0
        undoButton.visibility = View.VISIBLE
        play()
    }

    /** Only continues at the old place once it has been found. Until then, the current one stays valid. */
    private fun undoRestart() {
        val before = undo ?: return
        pause()
        clearMark()
        undoing = true
        playButton.text = "❚❚" // Until the place is found, a tap cancels the search.
        val start = (before.index - 1 - UNDO_WORDS).coerceAtLeast(0)
        val scrolls = scrollsSinceRestart + UNDO_SEARCH_SCROLLS
        searchAfter(settleTime()) {
            val missing = { markPosition(); showHint(R.string.undo_failed) }
            searchPosition(before.words, start, scrolls, thenDown = UNDO_SEARCH_SCROLLS, rebuild = true, missing = missing) {
                index = start
                undo = null
                undoButton.visibility = View.INVISIBLE
                play()
            }
        }
    }

    /** Reads the screen from scratch. False if there is no text. */
    private fun load(at: Point?): Boolean {
        hideHint()
        stopSearch()
        clearMark()
        lastVisible = emptyList()
        words.clear()
        index = 0
        atEnd = false
        emptyScrolls = 0
        moved = 0
        val area = textArea()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        if (area == null || !appendUnread(area, nodes)) {
            showHint(R.string.no_text)
            return false
        }
        if (at != null) {
            val hit = fragmentAt(lastVisible, at.x, at.y)
            val fragment = lastVisible[hit]
            val offset = letterAt(nodes[hit], fragment.text.length, at)
                ?: estimatedOffset(wholeFrame(area, nodes[hit], fragment) ?: fragment, at.x, at.y)
            index = sentenceAt(lastVisible, hit, offset)
        }
        readingPackage = area.packageName?.toString()
        return true
    }

    private fun play() {
        if (words.isEmpty()) return
        if (index >= words.size) {
            // Try again after "End", for example because the user swiped to the next chapter.
            atEnd = false
            emptyScrolls = 0
        }
        clearMark()
        playing = true
        searched = false
        playButton.text = "❚❚"
        panel?.keepScreenOn = true
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun pause() {
        playing = false
        handler.removeCallbacks(tick)
        if (panel == null) return
        playButton.text = "▶\uFE0E"
        panel?.keepScreenOn = false
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            val word = words.getOrNull(index)
            if (word != null) {
                index++
                wordView.word = word.text
                handler.postDelayed(this, delayMs(word, wpm))
            }
            // Reading the screen takes longer than a word, so it is done during a pause between sentences if possible.
            val left = words.size - index
            if (left <= PREFETCH_WORDS && (left <= PREFETCH_WORDS / 3 || word != null && endsSentence(word))) loadMore()
            if (word != null) return
            if (atEnd && index >= words.size) {
                wordView.word = getString(R.string.end)
                pause()
                searched = true // Closing leaves the page where it is.
            } else {
                handler.postDelayed(this, 100)
            }
        }
    }

    /** First read what is already there (loaded later or scrolled by hand), then scroll on. */
    private fun loadMore() {
        if (search != null || atEnd) return
        // Briefly having no window is not the end; the next call tries again, and watch cleans up if necessary.
        val area = textArea() ?: return
        if (appendUnread(area)) {
            emptyScrolls = 0
            return
        }
        // Images or very long paragraphs fill whole screens without any new text.
        if (emptyScrolls >= MAX_EMPTY_SCROLLS || !area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            atEnd = true
            return
        }
        emptyScrolls++
        scrollsSinceRestart++
        searchAfter(SCROLL_SETTLE_MS) {}
    }

    private fun back() {
        if (words.isEmpty()) return
        // index points to the next word; the one shown is index - 1.
        index = previousSentence(words, (index - 1).coerceAtLeast(0))
        if (playing) return play()
        wordView.word = words[index++].text
        markPosition()
    }

    private fun playOrPause() = if (playing || undoing) markPosition() else play()

    // --- Reading position in the text ---

    private fun markPosition() {
        val undone = undoing
        pause()
        clearMark()
        marking = true
        if (!undone) return markWord(MAX_SEARCH_SCROLLS)
        searchAfter(settleTime()) { scrollBack { if (marking) markWord(MAX_SEARCH_SCROLLS, undone = true) } }
    }

    private fun clearMark() {
        marking = false
        undoing = false
        markDue = false
        handler.removeCallbacks(markAgain)
        if (panel != null) hideBoxes() else removeMark()
    }

    private fun hideBoxes() {
        mark?.boxes = emptyList()
        marked = null
    }

    private val removeMark = Runnable { removeMark() }

    private fun removeMark() {
        handler.removeCallbacks(removeMark)
        mark?.let(::remove)
        mark = null
        marked = null
    }

    /** If the text moves, the highlight moves along; without the reading window it disappears. */
    private fun followScroll() {
        if (panel == null) return removeMark()
        if (!marking) return
        hideBoxes()
        markSoon(400)
    }

    /** The highlighted piece of text, to notice when it moves or disappears without scrolling. */
    private class Marked(private val node: AccessibilityNodeInfo) {
        private val text = node.text?.toString()
        private val frame = Rect().also(node::getBoundsInScreen)

        fun unchanged() = node.refresh() && node.isVisibleToUser && node.text?.toString() == text &&
            Rect().also(node::getBoundsInScreen) == frame
    }

    /** Some pages change all the time. So the highlight stays until it is checked, and that isn't put off again. */
    private fun followContent() {
        if (markDue || marked?.unchanged() == true) return
        if (panel == null) removeMark() else if (marking) markSoon(SCROLL_SETTLE_MS)
    }

    private fun markSoon(wait: Long) {
        markDue = true
        handler.removeCallbacks(markAgain)
        handler.postDelayed(markAgain, wait)
    }

    private val markAgain = Runnable {
        markDue = false
        if (search == null && marking) markWord(if (searched) 0 else MAX_SEARCH_SCROLLS)
    }

    private fun stopSearch() {
        search?.let(handler::removeCallbacks)
        search = null
    }

    /** index points to the next word. */
    private fun shownWord() = (index - 1).coerceIn(0, words.lastIndex)

    /** Right after scrolling, the text has to settle first. */
    private fun settleTime() = if (search != null) SCROLL_SETTLE_MS else 0

    /**
     * Highlights the word shown and scrolls at most [scrolls] times to find it. Scrolling back after an undo search
     * that was [undone] can end up to a page too high, because the last page at the edge is only a part of one.
     */
    private fun markWord(scrolls: Int, undone: Boolean = false) {
        if (scrolls > 0) searched = true
        val spoken = words.toList()
        val at = shownWord()
        // If a cancelled search has moved the page, the word is only visible again after scrolling back.
        val missing = { if (scrolls > 0) markWord(0) else hideBoxes() }
        searchAfter(settleTime()) {
            searchPosition(spoken, at, scrolls, thenDown = if (undone) 1 else 0, rebuild = undone, missing = missing) {
                if (!playing) mark?.boxes = it
            }
        }
    }

    /** While search is set, loadMore doesn't scroll, and scroll events count as our own. */
    private fun searchAfter(wait: Long, step: () -> Unit) {
        stopSearch()
        val next = Runnable { search = null; step() }
        search = next
        handler.postDelayed(next, wait)
    }

    private fun inReadingArea(step: (AccessibilityNodeInfo) -> Unit) {
        // After closing, no other selected app and no other page may be read or scrolled.
        val area = textArea()?.takeIf { it.packageName?.toString() == readingPackage && (panel != null || it == closedArea) }
        if (area != null) return step(area)
        // For example because of the notifications. If the app stays away, watch closes the reading window.
        if (panel != null) searchAfter(SCROLL_SETTLE_MS) { inReadingArea(step) }
    }

    /** Searches upwards, then [thenDown] pages downwards from where it started. */
    private fun searchPosition(
        spoken: List<Word>, at: Int, scrolls: Int, down: Boolean = false, thenDown: Int = 0, rebuild: Boolean = false,
        letterTries: Int = LETTER_TRIES, missing: () -> Unit = {}, found: (List<Box>) -> Unit,
    ): Unit = inReadingArea { area ->
        fun again(scrolls: Int, letterTries: Int = LETTER_TRIES) =
            searchPosition(spoken, at, scrolls, down, thenDown, rebuild, letterTries, missing, found)
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val visible = visibleFragments(area, nodes)
        val visibleWords = toWords(visible)
        val hit = findWord(spoken, at, visibleWords)
        var below = down
        if (hit != null) {
            val (number, letters) = wordPlace(visible, hit)
            val place = placeOnScreen(area, nodes[number], visible[number], letters, letterTries > 0)
            if (place.loading) return@inReadingArea searchAfter(LETTER_WAIT_MS) { again(scrolls, letterTries - 1) }
            below = place.below
            if (place.boxes.isNotEmpty() || place.unknown || scrolls == 0) {
                if ((moved != 0 || rebuild) && panel != null) {
                    // Continue with what is visible now, otherwise the page would be read twice.
                    val rebuilt = spoken.take(at + 1) + visibleWords.drop(hit + 1)
                    // Resumed in the meantime and already past this page: back to the one being read.
                    if (!undoing && index > rebuilt.size) return@inReadingArea scrollBack { markAgain.run() }
                    words.clear()
                    words += rebuilt
                    index = minOf(index, words.size)
                    lastVisible = visible
                    atEnd = false
                    emptyScrolls = 0
                }
                moved = 0
                found(place.boxes)
                if (!playing) marked = Marked(nodes[number])
                return@inReadingArea
            }
        }
        if (scrolls > 0 && scroll(area, below)) {
            moved += if (below) 1 else -1
            searchAfter(SCROLL_SETTLE_MS) { again(scrolls - 1) }
        } else if (hit != null && scrolls > 0) {
            again(0)
        } else {
            scrollBack {
                if (thenDown == 0) missing()
                else searchPosition(spoken, at, thenDown, down = true, rebuild = rebuild, missing = missing, found = found)
            }
        }
    }

    private fun scroll(area: AccessibilityNodeInfo, down: Boolean) = area.performAction(
        if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
    )

    /** After an unsuccessful search, back to the page where it started. */
    private fun scrollBack(done: () -> Unit): Unit = inReadingArea { area ->
        if (moved == 0 || !scroll(area, moved < 0)) return@inReadingArea done()
        moved += if (moved < 0) 1 else -1
        searchAfter(SCROLL_SETTLE_MS) { scrollBack(done) }
    }

    private class Place(
        val boxes: List<Box>, val below: Boolean = false, val unknown: Boolean = false, val loading: Boolean = false,
    )

    /** Frames of a word, one per line. Empty if it is not visible at the moment. */
    private fun placeOnScreen(
        area: AccessibilityNodeInfo, node: AccessibilityNodeInfo, fragment: Fragment, word: IntRange, mayWait: Boolean,
    ): Place {
        val letters = Letters(node, fragment.text.length, tries = 0)
        if (letters.loading && mayWait) return Place(emptyList(), loading = true)
        val boxes = letters.allBoxes(word.first, word.last - word.first + 1)
            ?: listOf(estimatedLine(wholeFrame(area, node, fragment) ?: return Place(emptyList(), unknown = true), word.first))
        val bounds = Rect().also(area::getBoundsInScreen)
        val known = boxes.filterNotNull()
        if (known.isEmpty()) {
            // Text fields only know the visible letters.
            val firstVisible = (0 until fragment.text.length step 1000).firstNotNullOfOrNull { start ->
                letters.boxes(start, minOf(1000, fragment.text.length - start))?.indexOfFirst { it != null }?.takeIf { it >= 0 }?.plus(start)
            }
            // Only the empty edge of the paragraph is on screen: its position tells the direction.
            return Place(emptyList(), if (firstVisible != null) word.first > firstVisible else fragment.top > bounds.centerY())
        }
        // Lines cut off at the edge only count if enough of them is visible.
        val visible = known.filter {
            val height = minOf(it.bottom, bounds.bottom.toFloat()) - maxOf(it.top, bounds.top.toFloat())
            height >= dp(12) || height > 0 && it.top > bounds.top && it.bottom < bounds.bottom
        }
        val lines = visible.groupBy { it.top }.values.map { line ->
            Box(line.minOf { it.left }, line.first().top, line.maxOf { it.right }, line.maxOf { it.bottom })
        }
        return Place(lines, known.first().top > bounds.centerY())
    }

    private fun changeSpeed(by: Int) {
        wpm = (wpm + by).coerceIn(100, 1000)
        prefs.edit().putInt("wpm", wpm).apply()
        speedLabel.text = "$wpm"
    }

    /** After leaving the app, no more events arrive, so check regularly. */
    private val watch = object : Runnable {
        override fun run() {
            val front = rootInActiveWindow?.packageName?.toString()
            val before = misses
            misses = when {
                targetRoot() != null -> 0
                front == null -> misses + 1 // Briefly having no window doesn't mean the app is gone.
                front == SYSTEM_UI -> misses + 1 // Looking at notifications: keep the reading position.
                else -> misses + MAX_MISSES / 2
            }
            if (misses > 0 && front != null && playing) {
                pause()
                marking = true
            }
            // The highlight has no business on top of another app; it comes back afterwards.
            if (misses >= 2 || misses == 0 && before > 0 || panel == null && front != null && front != readingPackage) followScroll()
            if (misses >= MAX_MISSES) closePanel() else handler.postDelayed(this, 1000)
        }
    }

    private fun startWatch() {
        misses = 0
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 1000)
    }

    // --- Windows ---

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun background(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    @Suppress("DEPRECATION")
    private fun screenBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return windowManager.currentWindowMetrics.bounds
        val size = Point().also(windowManager.defaultDisplay::getRealSize)
        return Rect(0, 0, size.x, size.y)
    }

    private fun overlayParams(width: Int, height: Int) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showBubble() {
        hideHint()
        val size = dp(56)
        val screen = screenBounds()
        val params = overlayParams(size, size).apply {
            x = (prefs.getFloat("bubbleX", 1f) * (screen.width() - size)).toInt()
            y = (prefs.getFloat("bubbleY", 0.4f) * (screen.height() - size)).toInt()
        }
        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_app)
            alpha = 0.85f
            contentDescription = getString(R.string.start_reading)
        }
        view.setOnLongClickListener { showStartPicker(); true }
        dragOrTap(view, view, params, { startReading() }) {
            prefs.edit()
                .putFloat("bubbleX", (params.x.toFloat() / (screen.width() - size)).coerceIn(0f, 1f))
                .putFloat("bubbleY", (params.y.toFloat() / (screen.height() - size)).coerceIn(0f, 1f))
                .apply()
        }
        windowManager.addView(view, params)
        bubble = view
        startWatch()
    }

    /** Covers the app in place of the bubble until the starting point has been tapped. */
    private fun showStartPicker() {
        val wasPlaying = playing
        pause()
        stopSearch()
        clearMark()
        panel?.visibility = View.GONE
        bubble?.let(::remove)
        val view = View(this).apply {
            setBackgroundColor(Color.argb(70, 0, 0, 0))
            contentDescription = getString(R.string.pick_start)
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = event.rawX; downY = event.rawY
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && bubble === view) {
                remove(view)
                bubble = null
                // Swiping cancels the selection.
                val tapped = abs(event.rawX - downX) <= slop && abs(event.rawY - downY) <= slop
                val at = Point(event.rawX.toInt(), event.rawY.toInt())
                if (panel == null) {
                    showBubble()
                    if (tapped) startReading(at)
                } else {
                    unhidePanel()
                    // If a cancelled search has moved the page, markPosition brings it back.
                    if (tapped) restartAt(at) else if (wasPlaying && moved == 0) play() else markPosition()
                }
            }
            true
        }
        windowManager.addView(view, overlayParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bubble = view
        showHint(R.string.pick_start)
    }

    private fun unhidePanel() {
        hideHint()
        panel?.visibility = View.VISIBLE
    }

    /** A toast would be invisible from Android 13 on, because the app may not send notifications. */
    private fun showHint(text: Int) {
        hideHint()
        val view = TextView(this).apply {
            setText(text)
            textSize = 16f
            setTextColor(Color.WHITE)
            background = background(Color.rgb(24, 27, 36), 20)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        windowManager.addView(view, overlayParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(64)
            flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
        })
        hint = view
        handler.postDelayed(hintTimeout, 3000)
    }

    private val hintTimeout = Runnable { hideHint() }

    private fun hideHint() {
        handler.removeCallbacks(hintTimeout)
        hint?.let(::remove)
        hint = null
    }

    private fun placePanel(params: LayoutParams) {
        val screen = screenBounds()
        params.width = minOf(screen.width() - dp(24), dp(640))
        params.x = (screen.width() - params.width) / 2
        params.y = screen.height() / 4
    }

    /** Lies below the reading window and lets all touches through. */
    private fun showMarkView() {
        removeMark()
        val view = MarkView(this)
        windowManager.addView(view, overlayParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
        })
        mark = view
    }

    private fun showPanel() {
        showMarkView()
        val params = overlayParams(0, LayoutParams.WRAP_CONTENT).also(::placePanel)
        // The text may come from a protected window, such as an incognito tab.
        params.flags = params.flags or LayoutParams.FLAG_SECURE
        wordView = WordView(this)
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = background(Color.rgb(24, 27, 36), 20)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(wordView, LinearLayout.LayoutParams(-1, dp(130)))
        }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun button(label: String, description: Int, action: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = getString(description)
            setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        button("⏮\uFE0E", R.string.sentence_back, ::back)
        playButton = button("❚❚", R.string.play_pause, ::playOrPause)
        button("−", R.string.slower) { changeSpeed(-25) }
        speedLabel = TextView(this).apply {
            text = "$wpm"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        button("+", R.string.faster) { changeSpeed(25) }
        button("⌖", R.string.pick_new_start) { if (panel != null && bubble == null) showStartPicker() }
        undoButton = button("↶", R.string.undo_restart, ::undoRestart).apply { visibility = View.INVISIBLE }
        button("✕", R.string.close, ::closeByHand)
        view.addView(row, LinearLayout.LayoutParams(-1, -2))
        dragOrTap(wordView, view, params, ::playOrPause) {}
        windowManager.addView(view, params)
        panel = view
        panelParams = params
        startWatch()
    }

    /** The reading position stays highlighted for a moment, to continue reading normally. */
    private fun closeByHand() {
        if (panel == null) return // Second tap on a window that is already gone.
        val spoken = words.toList()
        val at = shownWord()
        val wait = settleTime()
        // Pausing has already scrolled back. Whatever was moved after that should stay as it is.
        val scrolls = if (!searched || search != null) MAX_SEARCH_SCROLLS else 0
        val area = textArea()
        val undone = undoing
        val movedBefore = moved
        closePanel()
        closedArea = area
        moved = movedBefore
        fun show(scrolls: Int, thenDown: Int = 0): Unit =
            searchPosition(spoken, at, scrolls, thenDown = thenDown, missing = { if (scrolls > 0) show(0) }) {
                showMarkView()
                mark?.boxes = it
                handler.postDelayed(removeMark, MARK_AFTER_CLOSE_MS)
                searchAfter(400) { followContent() } // Wait for late events from our own scrolling.
            }
        searchAfter(wait) { if (undone) scrollBack { show(scrolls, thenDown = 1) } else show(scrolls) }
    }

    private fun closePanel() {
        hideAll()
        showBubbleIfReadable()
    }

    private fun hideAll() {
        pause()
        handler.removeCallbacksAndMessages(null)
        bubble?.let(::remove)
        panel?.let(::remove)
        bubble = null
        panel = null
        undo = null
        search = null
        moved = 0
        marking = false
        markDue = false
        undoing = false
        closedArea = null
        removeMark()
        hideHint()
        lastVisible = emptyList()
        words.clear()
    }

    private fun remove(view: View) = windowManager.removeView(view)

    private fun dragOrTap(handle: View, window: View, params: LayoutParams, onTap: () -> Unit, onMoved: () -> Unit) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        handle.setOnClickListener { onTap() }
        var held = false
        val longPress = Runnable {
            held = true
            handle.performLongClick()
        }
        handle.setOnTouchListener { view, event ->
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    held = false
                    if (handle.isLongClickable) handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val screen = screenBounds()
                        params.x = (startX + dx.toInt()).coerceIn(0, (screen.width() - window.width).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screen.height() - window.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(window, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    // If the app is busy, the release arrives before the longPress that is due.
                    val long = handle.isLongClickable && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
                    if (dragging) onMoved() else if (!held) { if (long) longPress.run() else view.performClick() }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
    }
}
