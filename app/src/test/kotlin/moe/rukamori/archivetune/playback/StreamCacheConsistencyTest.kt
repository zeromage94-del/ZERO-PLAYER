package moe.rukamori.archivetune.playback

import moe.rukamori.archivetune.playback.engine.preferRecordedContentLength
import moe.rukamori.archivetune.playback.engine.shouldEvictPartialStreamBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Áudio corrompido do Mix diário: bytes de codificações diferentes não podem ser emendados. */
class StreamCacheConsistencyTest {
    @Test
    fun `partial stream with a different recorded length is evicted`() {
        assertTrue(shouldEvictPartialStreamBytes(4_000_000, true, 3_100_000, false, null))
    }

    @Test
    fun `partial stream matching the saved format is kept`() {
        assertFalse(shouldEvictPartialStreamBytes(4_000_000, true, 4_000_000, true, 9_000_000))
    }

    @Test
    fun `unknown partial length is evicted when the saved format belongs to the download`() {
        assertTrue(shouldEvictPartialStreamBytes(9_000_000, true, null, true, 9_000_000))
    }

    @Test
    fun `unknown partial length is kept when there is nothing to contradict it`() {
        assertFalse(shouldEvictPartialStreamBytes(4_000_000, true, null, false, null))
        assertFalse(shouldEvictPartialStreamBytes(4_000_000, true, null, true, null))
    }

    @Test
    fun `no partial bytes or unknown format length never evicts`() {
        assertFalse(shouldEvictPartialStreamBytes(4_000_000, false, 1, true, 4_000_000))
        assertFalse(shouldEvictPartialStreamBytes(0, true, 123, true, 456))
    }

    @Test
    fun `recorded length wins over a stale saved format`() {
        assertEquals(9_000_000L, preferRecordedContentLength(4_000_000, 9_000_000))
        assertEquals(4_000_000L, preferRecordedContentLength(4_000_000, null))
        assertEquals(4_000_000L, preferRecordedContentLength(4_000_000, -1))
        assertEquals(null, preferRecordedContentLength(0, null))
    }
}
