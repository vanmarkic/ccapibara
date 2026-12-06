package com.ccapibara.rpsync.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flux direct appareil → kDrive (aucune copie sur le téléphone) : DISCOVERED → UPLOADING → UPLOADED → VERIFIED. */
class PhotoStateMachineTest {
    private fun s(st: PhotoState) = StateSnapshot(st)

    @Test fun happy_path_streams_from_camera() {
        var x = s(PhotoState.DISCOVERED)
        for (e in listOf(StateEvent.StartUpload, StateEvent.UploadOk, StateEvent.Verified)) x = PhotoStateMachine.next(x, e)
        assertEquals(PhotoState.VERIFIED, x.state)
    }

    @Test fun already_on_kdrive_is_adopted_without_transfer() {
        assertEquals(PhotoState.VERIFIED, PhotoStateMachine.next(s(PhotoState.DISCOVERED), StateEvent.FoundRemote).state)
        assertEquals(PhotoState.VERIFIED, PhotoStateMachine.next(s(PhotoState.DOWNLOADED), StateEvent.FoundRemote).state)   // ligne d'avant 0.4
    }

    @Test fun legacy_downloaded_rows_can_still_upload() {
        assertEquals(PhotoState.UPLOADING, PhotoStateMachine.next(s(PhotoState.DOWNLOADED), StateEvent.StartUpload).state)
    }

    @Test fun failure_counts_and_retry_resumes_from_camera() {
        val f = PhotoStateMachine.next(s(PhotoState.UPLOADING), StateEvent.Failure("507"))
        assertEquals(PhotoState.FAILED, f.state); assertEquals(1, f.attempts); assertEquals(PhotoState.DISCOVERED, f.failedFrom)
        val r = PhotoStateMachine.next(f, StateEvent.Retry)
        assertEquals(PhotoState.DISCOVERED, r.state); assertEquals(1, r.attempts)
        val f2 = PhotoStateMachine.next(PhotoStateMachine.next(r, StateEvent.StartUpload), StateEvent.Failure("x"))
        assertEquals(2, f2.attempts)
    }

    @Test fun interrupted_transient_states_go_back() {
        assertEquals(PhotoState.DISCOVERED, PhotoStateMachine.next(s(PhotoState.DOWNLOADING), StateEvent.Interrupted).state)
        assertEquals(PhotoState.DISCOVERED, PhotoStateMachine.next(s(PhotoState.UPLOADING), StateEvent.Interrupted).state)
    }

    @Test fun verify_mismatch_sends_again_from_camera() {
        assertEquals(PhotoState.DISCOVERED, PhotoStateMachine.next(s(PhotoState.UPLOADED), StateEvent.VerifyMismatch).state)
    }

    @Test(expected = IllegalTransition::class) fun no_failure_after_verified() {
        PhotoStateMachine.next(s(PhotoState.VERIFIED), StateEvent.Failure("x"))
    }
}

class PhotoKeyTest {
    @Test fun same_name_after_counter_reset_is_a_different_photo() {
        val a = PhotoKey.final("/sd/100CANON/IMG_0001.JPG", 6_000_000, "2026-11-01T10:00:00")
        val b = PhotoKey.final("/sd/100CANON/IMG_0001.JPG", 6_100_000, "2026-12-02T09:00:00")
        assertNotEquals(a, b)
        assertEquals(a, PhotoKey.final("/sd/100CANON/IMG_0001.JPG", 6_000_000, "2026-11-01T10:00:00"))
    }
    @Test fun provisional_flag() {
        assertTrue(PhotoKey.isProvisional(PhotoKey.provisional("/x")))
    }
    @Test fun day_key_accepts_several_formats() {
        assertEquals("2026-11-01", PhotoKey.dayKey("2026:11:01 10:00:00"))
        assertEquals("2026-11-01", PhotoKey.dayKey("2026-11-01T10:00:00"))
        assertEquals("2026-11-01", PhotoKey.dayKey("Sun, 01 Nov 2026"))
        assertEquals("2026-12-05", PhotoKey.dayKey("Sat, 05 Dec 2026 00:25:38 GMT"))   // format CCAPI réel
        assertEquals(null, PhotoKey.dayKey("Sat, 05 Foo 2026 00:25:38 GMT"))
        assertEquals(null, PhotoKey.dayKey("n/a"))
    }

    @Test fun sortable_date_orders_chronologically_not_by_weekday() {
        val sat = PhotoKey.sortableDate("Sat, 05 Dec 2026 00:25:38 GMT")!!
        val fri = PhotoKey.sortableDate("Fri, 04 Dec 2026 23:59:00 GMT")!!
        assertEquals("2026-12-05T00:25:38", sat)
        assertTrue(fri < sat)
        assertEquals("2026-11-01T10:00:00", PhotoKey.sortableDate("2026:11:01 10:00:00"))
        assertEquals("2026-12-04T10:10:00", PhotoKey.sortableDate("2026-12-04T10:10:00"))   // ISO : « T » collé à l'heure
    }
}

class RemotePathPlannerTest {
    @Test fun tree() {
        assertEquals("/Photos/Backup/EOS RP/2026/2026-11-01",
            RemotePathPlanner.join(RemotePathPlanner.dir("/Photos/Backup/", "2026-11-01")))
    }
    @Test fun collision_suffix() {
        assertEquals("IMG_0001.CR3", RemotePathPlanner.candidate("IMG_0001.CR3", 0))
        assertEquals("IMG_0001_2.CR3", RemotePathPlanner.candidate("IMG_0001.CR3", 2))
        assertEquals("README_1", RemotePathPlanner.candidate("README", 1))
    }
}

class MediaTypesTest {
    @Test fun global_type() {
        assertEquals("image/jpeg", MediaTypes.globalType(listOf("image/jpeg", "image/jpeg")))
        assertEquals("image/*", MediaTypes.globalType(listOf("image/jpeg", MediaTypes.CR3_MIME)))
        assertEquals("*/*", MediaTypes.globalType(listOf("image/jpeg", "video/mp4")))
    }
}

class ResizeMathTest {
    @Test fun presets() {
        assertEquals(1600 to 1067, ResizeMath.target(6240, 4160, SharePreset.MESSAGING))
        assertEquals(1365 to 2048, ResizeMath.target(4160, 6240, SharePreset.SOCIAL))
        assertEquals(1080 to 720, ResizeMath.target(6240, 4160, SharePreset.INSTAGRAM))
        assertEquals(800 to 600, ResizeMath.target(800, 600, SharePreset.MESSAGING)) // pas d'agrandissement
    }
    @Test fun sample_size_keeps_quality_margin() {
        val s = ResizeMath.inSampleSize(6240, 4160, 1600, 1067)
        assertEquals(2, s)
        assertTrue(6240 / s >= 1600 && 4160 / s >= 1067)
        assertEquals(1, ResizeMath.inSampleSize(1000, 800, 1000, 800))
    }
}
