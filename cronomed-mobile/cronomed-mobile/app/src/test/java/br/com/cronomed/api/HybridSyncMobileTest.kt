package br.com.cronomed.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class HybridSyncMobileTest {

    @Test
    fun computeElapsedMsReturnsDeltaWithinSameBootAndNullAfterReboot() {
        assertEquals(15_000L, SyncEngine.computeElapsedMs(100_000L, 4, 115_000L, 4))
        assertEquals(0L, SyncEngine.computeElapsedMs(120_000L, 4, 115_000L, 4))
        assertNull(SyncEngine.computeElapsedMs(100_000L, 4, 115_000L, 5))
        assertNull(SyncEngine.computeElapsedMs(100_000L, -1, 115_000L, -1))
    }

    @Test
    fun latestMedicationChangesKeepsMostRecentEditPerMedicationUuid() {
        val medId = UUID.randomUUID().toString()
        val patientId = UUID.randomUUID().toString()
        val first = PendingChange(
            id = UUID.randomUUID().toString(),
            kind = "medication",
            patientId = patientId,
            json = JSONObject().put("id", medId).put("deleted", false).put("seq", 1).toString(),
            createdAt = 1000L,
            elapsedAt = 1000L,
            bootCount = 1
        )
        val second = PendingChange(
            id = UUID.randomUUID().toString(),
            kind = "medication",
            patientId = patientId,
            json = JSONObject().put("id", medId).put("deleted", false).put("seq", 2).toString(),
            createdAt = 2000L,
            elapsedAt = 2000L,
            bootCount = 1
        )
        val selected = SyncEngine.latestMedicationChanges(listOf(first, second))
        assertEquals(1, selected.size)
        assertEquals(second.id, selected.first().id)
    }

    @Test
    fun firestoreDocumentAlwaysIncludesCanonicalMetadata() {
        val id = UUID.randomUUID().toString()
        val pid = UUID.randomUUID().toString()
        val doc = FirestoreMirror.buildSyncDocument(
            id = id,
            patientId = pid,
            payloadJson = JSONObject().put("id", id).toString(),
            updatedAt = "2026-11-23T21:00:00Z",
            deleted = false,
            syncStatus = FirestoreMirror.STATUS_PENDING_PUSH,
            lastModifiedSource = "MOBILE"
        )
        assertEquals(id, doc["id"])
        assertEquals(pid, doc["patientId"])
        assertEquals("2026-11-23T21:00:00Z", doc["updatedAt"])
        assertEquals(false, doc["deleted"])
        assertEquals("PENDING_PUSH", doc["syncStatus"])
        assertEquals("MOBILE", doc["lastModifiedSource"])
        assertTrue((doc["payload"] as String).contains(id))
    }
}
