package no.fdk.resourceservice.service

import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/**
 * Lock that ensures only one instance works on a union graph order at a time.
 *
 * Uses a Postgres advisory lock held by a separate transaction, which stays open while the work is done.
 * Postgres releases the lock when that transaction ends, also if the instance crashes.
 *
 * A row lock (FOR UPDATE) can't be used, since the work updates the order in transactions of its own
 * and would wait for the row lock forever.
 */
@Component
class UnionGraphOrderLock(private val entityManager: EntityManager, transactionManager: PlatformTransactionManager) {
    private val transactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    /**
     * Runs the action while holding the lock for the order, or skips it if the lock is already taken.
     *
     * The action must handle its own transactions. Otherwise its changes become part of the lock's
     * transaction, and are not visible to others until the lock is released.
     *
     * @param orderId The order to lock
     * @param action The work to do while holding the lock
     * @return true if the action was run, false if the lock was already taken
     */
    fun tryRun(orderId: String, action: () -> Unit): Boolean = transactionTemplate.execute {
        val locked = tryLock(orderId)
        if (locked) {
            action()
        }
        locked
    } == true

    private fun tryLock(orderId: String): Boolean = entityManager
        .createNativeQuery("SELECT pg_try_advisory_xact_lock(hashtextextended(:key, 0))")
        .setParameter("key", "union-graph-order:$orderId")
        .singleResult as Boolean
}
