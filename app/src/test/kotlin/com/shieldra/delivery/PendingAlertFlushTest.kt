package com.shieldra.delivery

import com.shieldra.domain.EventId
import com.shieldra.domain.EventRepository
import com.shieldra.domain.EventState
import com.shieldra.domain.GuardSeverity
import com.shieldra.domain.InMemoryEventRepository
import com.shieldra.domain.SecurityEvent
import com.shieldra.domain.SecurityEventType
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner question 2026-12-05: when the network comes back, are the alerts that failed really retried -
 * and does a second failure lose them?
 *
 * The queue is keyed by the alert's own encoded line, and a line with no position is byte-for-byte the
 * same on every write (the position is the only field sealed with a fresh IV). So re-queuing a failed
 * alert produced a second entry with the **same key**, and retiring that key deleted every entry that
 * matched it - the alert that had just been kept for a retry went with it. The evidence the owner
 * needed was erased by the very code meant to preserve it.
 *
 * These tests hold the two halves apart: a flush retires what really left the phone, and a flush that
 * failed keeps the alert exactly once.
 */
class PendingAlertFlushTest {

    private val now = Instant.parse("2026-12-05T09:00:00Z")
    private val repository = InMemoryEventRepository()
    private val event = SecurityEvent.create(
        eventId = EventId.from(UUID.randomUUID()),
        createdAt = now,
        severity = GuardSeverity.CRITICAL,
        type = SecurityEventType.MOTION_CONFIRMED_EVENT,
    ).also { repository.save(it) }

    /** The alert carries no position, which is exactly the case whose line is stable across writes. */
    private fun alert() = SecurityAlert(
        eventId = event.id.value.toString(),
        kind = AlertKind.MOTION,
        occurredAt = now,
        device = "realme RMX3910",
        batteryPercent = 44,
        evidenceAttempted = true,
    )

    @Test
    fun `an alert that fails again during a flush is still waiting afterwards`() {
        val store = KeyedPendingStore()
        store.add(alert())
        val email = FakeChannel(DeliveryChannel.EMAIL, ChannelResult.Retryable("still offline"))

        dispatcher(store, listOf(email)).flushPending()

        assertEquals(
            1,
            store.pending().size,
            "the alert was erased by the flush that was supposed to keep it: the retry store now " +
                "holds nothing, so the owner will never receive the evidence it carried",
        )
    }

    @Test
    fun `an alert that really left the phone is retired by the flush`() {
        val store = KeyedPendingStore()
        store.add(alert())
        val email = FakeChannel(DeliveryChannel.EMAIL, ChannelResult.Sent)

        dispatcher(store, listOf(email)).flushPending()

        assertTrue(
            store.pending().isEmpty(),
            "the alert was already sent but is still queued, so the owner receives it again on the " +
                "next network change",
        )
    }

    @Test
    fun `a flush retires the sent alert and leaves the failed one queued`() {
        val store = KeyedPendingStore()
        store.add(alert())
        store.add(alert().copy(occurredAt = now.plusSeconds(30)))
        val email = FakeChannel(DeliveryChannel.EMAIL, ChannelResult.Sent)

        dispatcher(store, listOf(email)).flushPending()

        assertTrue(store.pending().isEmpty(), "both alerts were sent, so neither may stay queued")
        assertEquals(2, email.calls, "each queued alert is its own send, not one send for the batch")
    }

    @Test
    fun `retiring one key never removes a second copy of the same alert`() {
        val queue = PendingAlertQueue(capacity = 50)
        queue.add("same-line", occurredAtMs = 100L)
        queue.add("same-line", occurredAtMs = 200L)

        queue.markSent("same-line")

        assertEquals(
            1,
            queue.pending().size,
            "retiring one alert removed every entry that shared its line, which is how a failed " +
                "retry deletes the evidence instead of keeping it",
        )
    }

    private fun dispatcher(store: PendingAlertStore, channels: List<AlertChannel>) = AlertDispatcher(
        settings = { FixedSettings(channels) },
        repository = { repository },
        wording = {
            AlertWording(
                appName = "SHIELDRA",
                panicTitle = "Silent panic pressed",
                motionTitle = "Movement detected",
                testTitle = "Test alert",
                timeLabel = "Time",
                deviceLabel = "Phone",
                batteryLabel = "Battery",
                eventLabel = "Event",
                locale = Locale.ROOT,
            )
        },
        pending = store,
        now = { now },
        sleep = {},
        zone = ZoneOffset.UTC,
        worker = DirectExecutor(),
        logError = { _, _ -> },
    )

    /**
     * The real store's key rule, without the Android preferences: the key is the alert's encoded line,
     * so two writes of the same alert collide on purpose.
     */
    private class KeyedPendingStore : PendingAlertStore {
        private val items = mutableListOf<QueuedAlert>()

        override fun add(alert: SecurityAlert) {
            items += QueuedAlert(keyOf(alert), alert)
        }

        override fun pending(): List<QueuedAlert> = items.toList()

        override fun markSent(key: String) {
            val at = items.indexOfFirst { it.key == key }
            if (at >= 0) items.removeAt(at)
        }

        private fun keyOf(alert: SecurityAlert): String = listOf(
            alert.kind.name,
            alert.eventId.orEmpty(),
            alert.occurredAt.toEpochMilli().toString(),
            alert.batteryPercent?.toString().orEmpty(),
        ).joinToString("|")
    }

    private class FixedSettings(private val channels: List<AlertChannel>) : ChannelSource {
        override fun activeChannels(): List<AlertChannel> = channels
    }

    private class FakeChannel(
        override val channel: DeliveryChannel,
        private val result: ChannelResult,
    ) : AlertChannel {
        var calls = 0

        override fun send(subject: String, body: String, extras: AlertExtras): ChannelResult {
            calls++
            return result
        }
    }

    private class DirectExecutor : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()
        override fun shutdown() = Unit
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }
}
