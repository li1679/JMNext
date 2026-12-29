package com.par9uet.jm.ui.feature.reader

import android.content.Context
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.data.database.dao.DownloadComicDao
import com.par9uet.jm.core.model.ComicImagePage
import com.par9uet.jm.core.model.ReaderChapter
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.ReadHistoryManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.verify

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ComicReadViewModelTest {
    @Test
    fun transientProgressReadFailureCannotOverwriteTheStoredPageWithZero() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = mockk<ComicRepository>()
            val history = mockk<ReadHistoryManager>(relaxed = true)
            coEvery { history.resumePage(7, 17, 2) } returns null
            coEvery { repository.openChapter(17) } returns NetWorkResult.Success(
                ReaderChapter(ComicImagePage(listOf("a.webp", "b.webp"), 17, 0, "1"), 7, null, null)
            )
            val model = ComicReadViewModel(repository, mockk(), mockk(), ToastManager(), history)
            model.loadChapter(17, false, mockk()) {}
            runCurrent()
            assertEquals(17, model.loadedComicId.intValue)
            model.saveReadProgress()
            model.leaveReader()
            verify(exactly = 0) { history.saveReadProgress(any(), any(), any(), any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun leavingCancelsParallelLookupAndRejectsLateDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = mockk<ComicRepository>()
            val cancelled = CompletableDeferred<Unit>()
            coEvery { repository.openChapter(1) } coAnswers {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val model = ComicReadViewModel(
                repository, mockk(), mockk(), ToastManager(), mockk<ReadHistoryManager>(relaxed = true)
            )
            var callbacks = 0
            model.loadChapter(1, false, mockk()) { callbacks++ }
            runCurrent()
            model.leaveReader()
            runCurrent()
            assertEquals(0, callbacks)
            assertEquals(-1, model.loadedComicId.intValue)
            assertEquals(false, model.comicDetailState.value.isError)
            assertEquals(true, cancelled.isCompleted)
            io.mockk.coVerify(exactly = 1) { repository.openChapter(1) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun replacedChapterCannotPublishImagesOrSuccess() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repository = mockk<ComicRepository>()
            val first = CompletableDeferred<NetWorkResult<ReaderChapter>>()
            val second = CompletableDeferred<NetWorkResult<ReaderChapter>>()
            coEvery { repository.openChapter(1) } coAnswers { withContext(NonCancellable) { first.await() } }
            coEvery { repository.openChapter(2) } coAnswers { second.await() }
            val model = ComicReadViewModel(
                repository, mockk<LocalSettingManager>(),
                mockk<DownloadComicDao>(), ToastManager(), mockk<ReadHistoryManager>(relaxed = true)
            )
            val callbacks = mutableListOf<Int>()
            val context = mockk<Context>()
            model.loadChapter(1, false, context) { callbacks += 1 }
            runCurrent()
            model.loadChapter(2, false, context) { callbacks += 2 }
            runCurrent()
            fun loaded(name: String, id: Int) = NetWorkResult.Success(ReaderChapter(
                ComicImagePage(listOf(name), id, 0, "1"), id, null, "detail unavailable",
            ))
            second.complete(loaded("second.webp", 2))
            runCurrent()
            first.complete(loaded("first.webp", 1))
            runCurrent()
            assertEquals(model.comicPicState.value.errorMsg, listOf(2), callbacks)
            assertEquals(2, model.loadedComicId.intValue)
            assertEquals("second.webp", model.comicPicState.value.data!!.single().originSrc)
            model.leaveReader()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
