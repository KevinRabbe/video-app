package dev.kevinrabbe.videoapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueuePolicyTest {
    private fun record(id: Long, order: Long, systemId: Long? = null, failure: String? = null) =
        DownloadRecord(id, "https://example.test/$id.mp4", "video $id", "$id.part", failure, true, systemId, order)

    @Test fun startsOnlyAvailableSlotsInSavedQueueOrder() {
        val queue = listOf(record(-3, 2), record(-1, 0), record(-2, 1), record(-4, 3, 44), record(-5, 4, failure = "failed"))
        assertEquals(listOf(-1L, -2L), DownloadQueuePolicy.waitingKeys(queue, activeCount = 0, limit = 2))
        assertEquals(listOf(-1L), DownloadQueuePolicy.waitingKeys(queue, activeCount = 1, limit = 2))
        assertEquals(listOf(-1L, -2L, -3L), DownloadQueuePolicy.waitingKeys(queue, activeCount = 0, limit = 3))
        assertEquals(emptyList<Long>(), DownloadQueuePolicy.waitingKeys(queue, activeCount = 3, limit = 2))
    }

    @Test fun freeSpaceGateAllowsExactlySixteenMegabytes() {
        val threshold = 16L * 1024L * 1024L
        assertFalse(DownloadQueuePolicy.hasEnoughFreeSpace(threshold - 1))
        assertTrue(DownloadQueuePolicy.hasEnoughFreeSpace(threshold))
    }

    @Test fun explicitNullMeansWaitingButMissingFieldMigratesLegacyId() {
        assertEquals(-8L, DownloadQueueRecordMigration.systemId(false, true, -8L, 0L))
        assertEquals(null, DownloadQueueRecordMigration.systemId(true, true, -8L, 0L))
        assertEquals(42L, DownloadQueueRecordMigration.systemId(true, false, -8L, 42L))
    }
}
