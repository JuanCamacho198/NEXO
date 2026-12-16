package com.nexo.presentation.navigation

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenBookRequestsTest {
    @After
    fun tearDown() {
        OpenBookRequests.consume()
    }

    @Test
    fun consume_afterRequest_returnsTheBookOnce() {
        OpenBookRequests.request("book-1")

        assertEquals("book-1", OpenBookRequests.pending.value)
        assertEquals("book-1", OpenBookRequests.consume())
        assertNull(OpenBookRequests.pending.value)
        assertNull(OpenBookRequests.consume())
    }

    @Test
    fun request_withoutABookId_leavesNothingPending() {
        OpenBookRequests.request(null)
        OpenBookRequests.request("  ")

        assertNull(OpenBookRequests.consume())
    }

    @Test
    fun request_twiceBeforeConsume_keepsTheLatestTap() {
        OpenBookRequests.request("book-1")
        OpenBookRequests.request("book-2")

        assertEquals("book-2", OpenBookRequests.consume())
    }
}
