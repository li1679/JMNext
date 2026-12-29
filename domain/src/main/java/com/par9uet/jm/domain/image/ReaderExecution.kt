package com.par9uet.jm.domain.image

import android.content.Context
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.storage.LocalSettingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The chapter metadata is already in order. Create Android state only when
 * Compose or the native scheduler first touches a page. Retain the envelope
 * for reverse scroll; the scheduler releases its pixels independently.
 */
class ChapterPages(
    override val size: Int,
    private val create: (Int) -> ComicPicImageState,
) : AbstractList<ComicPicImageState>(), RandomAccess {
    private val entries = arrayOfNulls<ComicPicImageState>(size)

    override fun get(index: Int): ComicPicImageState =
        entries[index] ?: create(index).also { entries[index] = it }
}

/**
 * Main-thread owner of platform jobs and displayed pixels. Rust decides the
 * queue, retention, preemption and parallelism. No chapter-sized scan on scroll.
 */
class ReaderExecution(
    private val scope: CoroutineScope,
    private val settings: LocalSettingManager,
) {
    private val viewer = NativeCore.nextReaderId()
    private var context: Context? = null
    private var pages: List<ComicPicImageState> = emptyList()
    private var visible = IntRange.EMPTY
    private var forward = true
    private var moving = false
    private var peakBytes = 0L
    private var applying = false
    private var invalidated = false
    private var active = true
    private var constrained = false
    // A null job is a retained result (including a failure awaiting explicit retry).
    private val slots = linkedMapOf<Int, Job?>()
    private val decoding = mutableSetOf<Job>()

    fun viewport(
        context: Context, pages: List<ComicPicImageState>, first: Int, last: Int, moving: Boolean,
    ) {
        if (first !in pages.indices || last < first) return
        val next = first..minOf(last, pages.lastIndex)
        if (visible == next && this.moving == moving) return
        if (next != visible) constrained = false
        if (!visible.isEmpty() && first != visible.first) forward = first > visible.first
        this.context = context.applicationContext
        this.pages = pages
        this.visible = next
        this.moving = moving
        applyPlan()
    }

    fun retry(index: Int) {
        if (index !in visible || pages[index].imageResultState !is ImageResultState.Failure) return
        release(index)
        applyPlan()
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        if (value) {
            constrained = false
            applyPlan()
        } else {
            if (context != null) NativeCore.closeReader(viewer)
            // Keep only displayed results for a quick return. Cancel work
            // waiting on network/decoding; already published files can commit.
            slots.keys.toList().forEach { index ->
                if (index !in visible || slots[index]?.let(decoding::contains) == true) release(index)
            }
        }
    }

    fun trim() {
        constrained = true
        if (active) applyPlan() else slots.keys.toList().forEach(::release)
    }

    fun close() {
        if (context != null) NativeCore.closeReader(viewer)
        context = null
        visible = IntRange.EMPTY
        slots.keys.toList().forEach(::release)
        pages = emptyList()
        forward = true
        moving = false
        peakBytes = 0L
        constrained = false
        // A previous chapter's blocking decoder still owns its slot until finally.
    }

    private fun release(index: Int) {
        val old = slots.remove(index)
        pages[index].release()
        old?.cancel()
    }

    private fun applyPlan() {
        // A cancellation can complete on Main.immediate. Finish applying the
        // current delta before accepting a callback from a released slot.
        if (applying) {
            invalidated = true
            return
        }
        applying = true
        try {
            do {
                invalidated = false
                dispatch()
            } while (invalidated)
        } finally {
            applying = false
        }
    }

    private fun dispatch() {
        if (!active) return
        val app = context ?: return
        val options = settings.localSettingState.value
        val resident = IntArray(slots.size)
        var cursor = 0
        for ((index, task) in slots) {
            resident[cursor++] = if (task != null && task in decoding) index.inv() else index
        }
        val actions = NativeCore.readerWindow(
            viewer, pages[visible.first].comicId,
            pages.size, visible, forward, moving,
            if (constrained) 0 else options.prefetchCount,
            if (constrained) 1 else options.readDecodeConcurrency,
            peakBytes, decoding.size, resident,
        )
        val released = actions[0]
        for (i in 1..released) release(actions[i])
        for (i in released + 1 until actions.size) {
            val code = actions[i]
            launchPage(app, if (code < 0) code.inv() else code, background = code < 0)
        }
    }

    private fun launchPage(app: Context, index: Int, background: Boolean) {
        val page = pages[index]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val active = coroutineContext.job
            try {
                page.decode(app, background = background) {
                    withContext(Dispatchers.Main.immediate) {
                        if (slots[index] === active) {
                            decoding.remove(active)
                            peakBytes = maxOf(peakBytes, page.residentBytes)
                            applyPlan()
                        }
                    }
                }
            } finally {
                if (slots[index] === active) slots[index] = null
                if (decoding.remove(active)) applyPlan()
            }
        }
        slots[index] = job
        decoding.add(job)
        job.start()
    }
}
