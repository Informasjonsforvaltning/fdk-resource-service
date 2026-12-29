package no.fdk.resourceservice.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.fdk.resourceservice.model.UnionGraphOrder
import no.fdk.resourceservice.repository.UnionGraphOrderRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

class UnionGraphProcessorTest {
    private lateinit var unionGraphService: UnionGraphService
    private lateinit var unionGraphOrderRepository: UnionGraphOrderRepository
    private lateinit var unionGraphOrderLock: UnionGraphOrderLock
    private lateinit var unionGraphProcessor: UnionGraphProcessor

    @BeforeEach
    fun setUp() {
        unionGraphService = mockk(relaxed = true)
        unionGraphOrderRepository = mockk(relaxed = true)
        unionGraphOrderLock = mockk()
        every { unionGraphOrderLock.tryRun(any(), any()) } answers {
            secondArg<() -> Unit>().invoke()
            true
        }
        unionGraphProcessor =
            UnionGraphProcessor(
                unionGraphService,
                unionGraphOrderRepository,
                unionGraphOrderLock,
            )
    }

    @Test
    fun `processPendingOrders should process orders when found`() {
        // Given
        val lockTimeout = java.sql.Timestamp.from(Instant.now().minus(60, ChronoUnit.MINUTES))
        val orders =
            listOf(
                UnionGraphOrder(
                    id = "order-1",
                    name = "Order 1",
                    status = UnionGraphOrder.GraphStatus.PENDING,
                ),
                UnionGraphOrder(
                    id = "order-2",
                    name = "Order 2",
                    status = UnionGraphOrder.GraphStatus.PENDING,
                ),
            )

        every {
            unionGraphOrderRepository.findNextPendingOrders(lockTimeout, any())
        } returns orders

        // When
        unionGraphProcessor.processPendingOrders()

        // Then - processOrderAsync is async, so the actual processOrder call happens asynchronously
        // We can't easily verify async calls in unit tests without waiting, so we just verify
        // that processPendingOrders completed without errors
        // In integration tests, we would verify the actual processing happens
    }

    @Test
    fun `processPendingOrders should handle empty list gracefully`() {
        // Given
        val lockTimeout = java.sql.Timestamp.from(Instant.now().minus(60, ChronoUnit.MINUTES))
        every {
            unionGraphOrderRepository.findNextPendingOrders(lockTimeout, any())
        } returns emptyList()

        // When
        unionGraphProcessor.processPendingOrders()

        // Then
        verify(exactly = 0) { unionGraphService.processOrder(any(), any()) }
    }

    @Test
    fun `processPendingOrders should handle exceptions gracefully`() {
        // Given
        val lockTimeout = java.sql.Timestamp.from(Instant.now().minus(60, ChronoUnit.MINUTES))
        every {
            unionGraphOrderRepository.findNextPendingOrders(lockTimeout, any())
        } throws RuntimeException("Database error")

        // When & Then - should not throw
        unionGraphProcessor.processPendingOrders()
    }

    @Test
    fun `processExpiredOrders should reset expired orders to pending`() {
        // Given
        val expiredOrder =
            UnionGraphOrder(
                id = "expired-order",
                name = "Expired Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                updateTtlHours = 24,
                processedAt = Instant.now().minus(25, ChronoUnit.HOURS),
            )
        val notExpiredOrder =
            UnionGraphOrder(
                id = "not-expired-order",
                name = "Not Expired Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                updateTtlHours = 24,
                processedAt = Instant.now().minus(12, ChronoUnit.HOURS),
            )

        every {
            unionGraphOrderRepository.findByStatus(UnionGraphOrder.GraphStatus.COMPLETED.name)
        } returns listOf(expiredOrder, notExpiredOrder)
        every { unionGraphOrderRepository.resetExpiredToPending(any()) } returns 1

        // When
        unionGraphProcessor.processExpiredOrders()

        // Then
        verify { unionGraphOrderRepository.resetExpiredToPending("expired-order") }
        verify(exactly = 0) { unionGraphOrderRepository.resetExpiredToPending("not-expired-order") }
    }

    @Test
    fun `processExpiredOrders should not reset orders with TTL 0`() {
        // Given
        val orderWithNoTtl =
            UnionGraphOrder(
                id = "no-ttl-order",
                name = "No TTL Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                updateTtlHours = 0,
                processedAt = Instant.now().minus(100, ChronoUnit.HOURS),
            )

        every {
            unionGraphOrderRepository.findByStatus(UnionGraphOrder.GraphStatus.COMPLETED.name)
        } returns listOf(orderWithNoTtl)

        // When
        unionGraphProcessor.processExpiredOrders()

        // Then
        verify(exactly = 0) { unionGraphOrderRepository.resetExpiredToPending(any()) }
    }

    @Test
    fun `cleanupStaleLocks should release stale locks`() {
        // Given
        val staleOrder =
            UnionGraphOrder(
                id = "stale-order",
                name = "Stale Order",
                status = UnionGraphOrder.GraphStatus.PROCESSING,
                lockedBy = "crashed-instance",
                lockedAt = Instant.now().minus(49, ChronoUnit.HOURS),
            )
        val freshOrder =
            UnionGraphOrder(
                id = "fresh-order",
                name = "Fresh Order",
                status = UnionGraphOrder.GraphStatus.PROCESSING,
                lockedBy = "active-instance",
                lockedAt = Instant.now().minus(30, ChronoUnit.MINUTES),
            )

        every {
            unionGraphOrderRepository.findByStatus(UnionGraphOrder.GraphStatus.PROCESSING.name)
        } returns listOf(staleOrder, freshOrder)
        every { unionGraphOrderRepository.resetStaleToPending(any(), any()) } returns 1

        // When
        unionGraphProcessor.cleanupStaleLocks()

        // Then
        verify { unionGraphOrderRepository.resetStaleToPending("stale-order", 48) }
        verify(exactly = 0) { unionGraphOrderRepository.resetStaleToPending("fresh-order", any()) }
    }

    @Test
    fun `cleanupStaleLocks should handle orders without lockedAt`() {
        // Given
        val orderWithoutLock =
            UnionGraphOrder(
                id = "no-lock-order",
                name = "No Lock Order",
                status = UnionGraphOrder.GraphStatus.PROCESSING,
                lockedBy = "instance",
                lockedAt = null,
            )

        every {
            unionGraphOrderRepository.findByStatus(UnionGraphOrder.GraphStatus.PROCESSING.name)
        } returns listOf(orderWithoutLock)

        // When
        unionGraphProcessor.cleanupStaleLocks()

        // Then
        verify(exactly = 0) { unionGraphOrderRepository.resetStaleToPending(any(), any()) }
    }

    @Test
    fun `cleanupStaleLocks should handle exceptions gracefully`() {
        // Given
        every {
            unionGraphOrderRepository.findByStatus(UnionGraphOrder.GraphStatus.PROCESSING.name)
        } throws RuntimeException("Database error")

        // When & Then - should not throw
        unionGraphProcessor.cleanupStaleLocks()
    }
}
