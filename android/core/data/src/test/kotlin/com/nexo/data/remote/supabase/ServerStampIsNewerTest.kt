package com.nexo.data.remote.supabase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerStampIsNewerTest {
    private val push = "2026-12-10T10:00:00.000Z"

    @Test fun serverStampIsNewer_newerServer_isTrue() {
        assertTrue(serverStampIsNewer("2026-12-10T10:00:01+00:00", push))
    }

    @Test fun serverStampIsNewer_sameInstant_isTrue() {
        assertTrue(serverStampIsNewer("2026-12-10T10:00:00+00:00", push))
    }

    @Test fun serverStampIsNewer_olderServer_isFalse() {
        assertFalse(serverStampIsNewer("2026-12-10T09:59:59+00:00", push))
    }

    @Test fun serverStampIsNewer_missingServerStamp_isFalse() {
        assertFalse(serverStampIsNewer(null, push))
    }
}
