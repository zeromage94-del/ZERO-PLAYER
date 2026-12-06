package moe.rukamori.archivetune.playlistcopy

import moe.rukamori.archivetune.playlistcopy.DownloadCopyPlanner.Action
import moe.rukamori.archivetune.playlistcopy.DownloadCopyPlanner.Item
import moe.rukamori.archivetune.playlistcopy.DownloadCopyPlanner.RecordState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCopyPlannerTest {
    private val items = listOf(
        Item("a", "A"), Item("b", "B"), Item("c", "C"), Item("a", "A dup"),
        Item("d", "D"), Item("e", "E"), Item("local", "L", isLocalFile = true), Item("f", "F"),
    )
    private val states = mapOf(
        "b" to RecordState.COMPLETED_INTACT,
        "c" to RecordState.COMPLETED_BROKEN,
        "d" to RecordState.IN_PROGRESS,
        "e" to RecordState.PAUSED_OR_FAILED,
    )

    @Test
    fun `plan keeps order, removes duplicates and never redownloads intact files`() {
        val plan = DownloadCopyPlanner.plan(items, null) { states[it] ?: RecordState.NONE }
        assertEquals(listOf("a", "b", "c", "d", "e", "local", "f"), plan.steps.map { it.item.songId })
        assertEquals(1, plan.duplicatesRemoved)
        assertEquals(
            listOf(Action.QUEUE, Action.SKIP_STORED, Action.REDOWNLOAD, Action.TRACK, Action.RESUME, Action.SKIP_LOCAL, Action.QUEUE),
            plan.steps.map { it.action },
        )
        assertEquals(listOf("a", "c", "e", "f"), plan.toTransfer.map { it.item.songId })
        assertEquals(listOf("a", "c", "d", "e", "f"), plan.trackedIds)
        assertEquals(1, plan.skippedStored)
        assertEquals(1, plan.skippedLocal)
        assertEquals(1, plan.redownloads)
    }

    @Test
    fun `only selected songs are planned`() {
        val plan = DownloadCopyPlanner.plan(items, setOf("f", "b")) { states[it] ?: RecordState.NONE }
        assertEquals(listOf("b", "f"), plan.steps.map { it.item.songId })
    }

    @Test
    fun `a completed record is only intact when the bytes cover the whole file`() {
        val c = DownloadCopyPlanner.STATE_COMPLETED
        assertEquals(RecordState.COMPLETED_INTACT, DownloadCopyPlanner.classify(c, 5_000, 5_000))
        assertEquals(RecordState.COMPLETED_BROKEN, DownloadCopyPlanner.classify(c, 4_999, 5_000))
        assertEquals(RecordState.COMPLETED_BROKEN, DownloadCopyPlanner.classify(c, 0, 5_000))
        assertEquals(RecordState.COMPLETED_BROKEN, DownloadCopyPlanner.classify(c, 10, -1))
        assertEquals(RecordState.NONE, DownloadCopyPlanner.classify(null, 0, 0))
        assertEquals(RecordState.IN_PROGRESS, DownloadCopyPlanner.classify(DownloadCopyPlanner.STATE_DOWNLOADING, 0, 0))
        assertEquals(RecordState.PAUSED_OR_FAILED, DownloadCopyPlanner.classify(DownloadCopyPlanner.STATE_FAILED, 0, 0))
    }

    @Test
    fun `progress separates unavailable from errors and knows when it is finished`() {
        val st = mapOf(
            "a" to DownloadCopyPlanner.STATE_COMPLETED,
            "b" to DownloadCopyPlanner.STATE_FAILED,
            "c" to DownloadCopyPlanner.STATE_FAILED,
            "d" to DownloadCopyPlanner.STATE_DOWNLOADING,
        )
        val p = DownloadCopyPlanner.progress(listOf("a", "b", "c", "d"), { st[it] }, unavailableIds = setOf("c"))
        assertEquals(1, p.completed)
        assertEquals(1, p.failed)
        assertEquals(1, p.unavailable)
        assertEquals(1, p.downloading)
        assertFalse(p.finished)
        val done = DownloadCopyPlanner.progress(listOf("a", "b"), { st[it] })
        assertTrue(done.finished)
        assertEquals(1f, done.fraction)
    }
}
