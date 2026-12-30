package com.nexo.presentation.notification

import com.nexo.domain.event.UiEvent
import com.nexo.domain.notification.ToastRequest
import com.nexo.domain.notification.ToastType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiEventToastSinkTest {
    @Test
    fun `drops raw technical exceptions and stack traces before emitting toasts`() {
        val emitted = mutableListOf<UiEvent>()
        val sink =
            UiEventToastSink(
                emit = { emitted += it },
                resolveMessage = { it.i18nParams?.get("p1").orEmpty() },
            )

        sink.push(
            ToastRequest(
                type = ToastType.ERROR,
                i18nKey = "notifications.event.sync.error",
                i18nParams = mapOf("p1" to "IllegalStateException: closed"),
            ),
        )
        sink.push(
            ToastRequest(
                type = ToastType.ERROR,
                i18nKey = "notifications.event.sync.error",
                i18nParams = mapOf("p1" to "Exception: socket reset\n\tat com.nexo.Net.read(Net.kt:12)"),
            ),
        )

        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `deduplicates identical toasts within 30s window and allows after window expires`() {
        val emitted = mutableListOf<UiEvent>()
        var clock = 1_000L
        val sink =
            UiEventToastSink(
                emit = { emitted += it },
                resolveMessage = { "Error de sincronización" },
                now = { clock },
            )
        val request = ToastRequest(type = ToastType.ERROR, i18nKey = "notifications.event.sync.error")

        sink.push(request)
        assertEquals(1, emitted.size)

        clock = 15_000L
        sink.push(request)
        assertEquals(1, emitted.size)

        clock = 46_000L
        sink.push(request)
        assertEquals(2, emitted.size)
    }
}
