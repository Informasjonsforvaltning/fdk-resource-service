package no.fdk.resourceservice.service

import no.fdk.resourceservice.config.UnionGraphConfig
import no.fdk.resourceservice.model.UnionGraphOrder
import no.fdk.resourceservice.repository.UnionGraphOrderRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.net.InetAddress
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Background processor for union graph orders.
 *
 * This service polls for pending orders and processes them asynchronously.
 * It uses database-level locking to ensure only one instance processes each order
 * in a distributed environment.
 */
@Service
class UnionGraphProcessor(
    private val unionGraphService: UnionGraphService,
    private val unionGraphOrderRepository: UnionGraphOrderRepository,
    private val unionGraphOrderLock: UnionGraphOrderLock,
) {
    private val logger = LoggerFactory.getLogger(UnionGraphProcessor::class.java)

    /**
     * Unique identifier for this instance (used for distributed locking).
     */
    private val instanceId: String =
        try {
            "${InetAddress.getLocalHost().hostName}-${System.getProperty("user.name")}-${Thread.currentThread().threadId()}"
        } catch (_: Exception) {
            "unknown-${System.currentTimeMillis()}"
        }

    init {
        logger.info("UnionGraphProcessor initialized with instance ID: {}", instanceId)
    }

    /**
     * Scheduled task that polls for pending orders and processes them.
     * Runs every 5 seconds.
     *
     * Handles memory-intensive graph operations by:
     * - Processing multiple orders per cycle (up to available thread capacity)
     * - Limiting concurrent processing via thread pool configuration
     * - Gracefully handling when no tasks are available (simply returns)
     *
     * Note: This method is NOT transactional because:
     * 1. The database query uses FOR UPDATE SKIP LOCKED which handles locking at the DB level
     * 2. The async processing runs in its own transaction context
     * 3. Wrapping this in a transaction can cause visibility issues where the async method
     *    doesn't see the committed state, preventing orders from being processed
     */
    @Scheduled(fixedDelay = 5000)
    fun processPendingOrders() {
        try {
            logger.debug("Scheduler running: checking for pending orders")

            // Lock timeout: release old locks (in case of crashed instances)
            val lockTimeout = Instant.now().minus(LOCK_TIMEOUT_HOURS, ChronoUnit.HOURS)

            // Calculate how many orders we can process based on thread pool capacity
            // Fetch up to maxPoolSize orders per cycle to match thread pool capacity
            // This ensures we keep the thread pool busy without overwhelming memory
            val maxOrdersPerCycle = UnionGraphConfig.UNION_GRAPH_MAX_POOL_SIZE

            // Find pending orders (with pessimistic locking)
            // The query uses FOR UPDATE SKIP LOCKED which locks rows at the database level
            // This happens in a read-only transaction managed by Spring Data JPA
            val orders =
                unionGraphOrderRepository.findNextPendingOrders(
                    java.sql.Timestamp.from(lockTimeout),
                    maxOrdersPerCycle,
                )

            if (orders.isEmpty()) {
                // No tasks available - this is normal, scheduler will retry in 5 seconds
                // Log at debug level to avoid spam, but visible when debug logging is enabled
                logger.debug("No pending orders found (scheduler will retry in 5 seconds)")
                return
            }

            logger.info("Found {} pending order(s) to process", orders.size)

            // Process each order asynchronously
            // The thread pool will handle queuing if all threads are busy
            // Pass only the order ID to avoid detached entity issues
            // The async method runs in its own transaction context, so it can see
            // the committed state and properly lock the order for processing
            for (order in orders) {
                processOrderAsync(order.id)
            }
        } catch (e: Exception) {
            logger.error("Error in processPendingOrders scheduler", e)
        }
    }

    /**
     * Processes a union graph order asynchronously.
     *
     * Fetches the order fresh from the database to avoid detached entity issues
     * when called from a transactional context.
     *
     * @param orderId The ID of the order to process.
     */
    @Async("unionGraphTaskExecutor")
    fun processOrderAsync(orderId: String) {
        try {
            logger.info("Processing order {} asynchronously", orderId)
            // Fetch the order fresh from the database to ensure it's managed
            val order = unionGraphOrderRepository.findById(orderId).orElse(null)
            if (order == null) {
                logger.warn("Order {} not found when trying to process asynchronously", orderId)
                return
            }
            // Don't start a new build while a batch from the previous build is still running
            val processed = unionGraphOrderLock.tryRun(orderId) { unionGraphService.processOrder(order, instanceId) }
            if (!processed) {
                logger.info("Order {} is locked by another instance or a running batch, not starting a build now", orderId)
            }
        } catch (e: Exception) {
            logger.error("Error processing order {} asynchronously", orderId, e)
            try {
                unionGraphOrderRepository.markAsFailed(
                    orderId,
                    "Error during async processing: ${e.message}",
                )
            } catch (updateException: Exception) {
                logger.error("Failed to mark order {} as failed", orderId, updateException)
            }
        }
    }

    /**
     * Scheduled task that processes union graph orders incrementally, one batch at a time.
     * Runs every 10 seconds to process batches incrementally, reducing memory consumption.
     *
     * This processes the oldest PROCESSING order (by created_at) that has a processing_state,
     * allowing resumable batch processing that prevents OutOfMemoryError.
     * Only one batch is processed per scheduler run to minimize memory usage.
     *
     * The order is locked while the batch runs. If another instance has the lock, this run is skipped.
     */
    @Scheduled(fixedDelay = 10000) // 10 seconds
    fun processIncrementalBatches() {
        try {
            logger.debug("Scheduler running: checking for PROCESSING orders to process incrementally")

            // Log scheduler activity at info level to help diagnose issues
            logger.debug("processIncrementalBatches scheduler triggered")

            // Find the oldest PROCESSING order (first created should be handled first)
            val processingOrders =
                unionGraphOrderRepository
                    .findByStatus(UnionGraphOrder.GraphStatus.PROCESSING.name)
                    .sortedBy { it.createdAt }

            if (processingOrders.isEmpty()) {
                logger.debug("No PROCESSING orders found for incremental processing")
                return
            }

            logger.debug("Found {} PROCESSING order(s) for incremental processing", processingOrders.size)

            // Process only the oldest order (first created)
            val oldestOrder = processingOrders.first()
            logger.info(
                "Processing one batch for oldest PROCESSING order {} (created at {}, processing state: {})",
                oldestOrder.id,
                oldestOrder.createdAt,
                if (oldestOrder.processingState != null) "present" else "null",
            )

            try {
                var shouldContinue = true
                val processed =
                    unionGraphOrderLock.tryRun(oldestOrder.id) {
                        shouldContinue = unionGraphService.processNextBatch(oldestOrder.id)
                    }
                if (!processed) {
                    logger.debug("Order {} is being processed by another instance, skipping", oldestOrder.id)
                    return
                }
                logger.info("processNextBatch returned shouldContinue={} for order {}", shouldContinue, oldestOrder.id)
                if (!shouldContinue) {
                    // Order is complete or failed, call webhook if configured
                    val updatedOrder = unionGraphOrderRepository.findById(oldestOrder.id).orElse(null)
                    if (updatedOrder != null && updatedOrder.status == UnionGraphOrder.GraphStatus.COMPLETED) {
                        // Order completed successfully
                        logger.info("Order {} completed via incremental processing", oldestOrder.id)
                    } else if (updatedOrder != null && updatedOrder.status == UnionGraphOrder.GraphStatus.FAILED) {
                        logger.warn("Order {} failed during incremental processing", oldestOrder.id)
                    }
                }
            } catch (e: Exception) {
                logger.error("Error processing incremental batch for order {}", oldestOrder.id, e)
            }
        } catch (e: Exception) {
            logger.error("Error in processIncrementalBatches scheduler", e)
        }
    }

    /**
     * Scheduled task that checks for completed orders that need to be updated based on TTL.
     * Runs every hour.
     *
     * Finds completed orders where the TTL has expired (processed_at + update_ttl_hours < now)
     * and resets them to PENDING so they get rebuilt.
     *
     * Note: Only COMPLETED orders with processedAt set are checked. PENDING orders are not
     * affected by TTL expiration.
     *
     * Note: This method is NOT transactional because:
     * 1. The repository method (resetExpiredToPending) is already @Transactional
     * 2. We want each order reset to be independent (if one fails, others should still succeed)
     * 3. Avoids long-running transactions that could cause issues
     */
    @Scheduled(fixedDelay = 3600000) // 1 hour
    fun processExpiredOrders() {
        try {
            logger.debug("Checking for expired orders that need updating")

            // Find all completed orders with TTL > 0 and processedAt set
            // Only COMPLETED orders can expire - PENDING orders don't have processedAt set
            val completedOrders =
                unionGraphOrderRepository
                    .findByStatus(UnionGraphOrder.GraphStatus.COMPLETED.name)
                    .filter { it.updateTtlHours > 0 && it.processedAt != null }

            val now = Instant.now()
            var expiredCount = 0

            for (order in completedOrders) {
                // Calculate when the order should be updated
                val nextUpdateTime = order.processedAt!!.plus(order.updateTtlHours.toLong(), ChronoUnit.HOURS)

                // If the TTL has expired, reset to PENDING.
                // The update checks this again, in case another instance has reset the order since we read it.
                if (!now.isBefore(nextUpdateTime) && unionGraphOrderRepository.resetExpiredToPending(order.id) > 0) {
                    logger.info(
                        "Order {} TTL expired (processed at {}, TTL {} hours, next update was {}), reset to PENDING",
                        order.id,
                        order.processedAt,
                        order.updateTtlHours,
                        nextUpdateTime,
                    )
                    expiredCount++
                }
            }

            if (expiredCount > 0) {
                logger.info("Reset {} expired order(s) to PENDING for automatic update", expiredCount)
            } else {
                logger.debug("No expired orders found")
            }
        } catch (e: Exception) {
            logger.error("Error in processExpiredOrders", e)
        }
    }

    /**
     * Cleanup task that releases stale locks (from crashed instances).
     * Runs every 10 minutes.
     *
     * Only resets orders to PENDING if they've been locked for more than 48 hours
     * (the lock timeout), to avoid interfering with long-running graph building operations.
     *
     * Note: This method is NOT transactional because:
     * 1. The repository method (resetStaleToPending) is already @Transactional
     * 2. We want each order cleanup to be independent (if one fails, others should still succeed)
     * 3. Avoids long-running transactions that could cause issues
     */
    @Scheduled(fixedDelay = 600000) // 10 minutes
    fun cleanupStaleLocks() {
        try {
            val lockTimeout = Instant.now().minus(LOCK_TIMEOUT_HOURS, ChronoUnit.HOURS)
            logger.debug("Cleaning up stale locks older than {} ({} hours)", lockTimeout, LOCK_TIMEOUT_HOURS)

            // Find orders that have been locked for longer than the timeout
            val staleOrders =
                unionGraphOrderRepository
                    .findByStatus(UnionGraphOrder.GraphStatus.PROCESSING.name)
                    .filter { it.lockedAt?.isBefore(lockTimeout) == true }

            var releasedCount = 0
            for (order in staleOrders) {
                // The update checks the lock again, in case another instance has reset the order since we read it
                if (unionGraphOrderRepository.resetStaleToPending(order.id, LOCK_TIMEOUT_HOURS) > 0) {
                    logger.warn(
                        "Released stale lock on order {} and reset it to PENDING (locked by {} at {}, more than {} hours ago)",
                        order.id,
                        order.lockedBy,
                        order.lockedAt,
                        LOCK_TIMEOUT_HOURS,
                    )
                    releasedCount++
                }
            }

            if (releasedCount > 0) {
                logger.info("Released {} stale locks", releasedCount)
            }
        } catch (e: Exception) {
            logger.error("Error in cleanupStaleLocks", e)
        }
    }

    private companion object {
        /**
         * Locks older than this are considered abandoned by a crashed instance.
         */
        const val LOCK_TIMEOUT_HOURS = 48L
    }
}
