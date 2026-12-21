package no.fdk.resourceservice.controller

import no.fdk.resourceservice.controller.OaiPmhResponseBuilder.OaiPmhFilterParams
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Timestamp
import java.time.Instant

class OaiPmhResponseBuilderTest {
    private val builder = OaiPmhResponseBuilder()

    @Test
    fun `resumption token with only set filter is url safe and round trips`() {
        val filters = OaiPmhFilterParams(null, null, "123456789")

        val token = builder.createResumptionToken("order-1", "rdfxml", 50, filters)

        assertTrue(token.matches(Regex("^[A-Za-z0-9_-]+$")), token)
        assertEquals(Triple(50, "rdfxml", filters), builder.parseResumptionTokenWithFilters(token, "order-1"))
    }

    @Test
    fun `resumption token with all filters round trips`() {
        val filters =
            OaiPmhFilterParams(
                Timestamp.from(Instant.parse("2024-01-01T00:00:00Z")),
                Timestamp.from(Instant.parse("2024-12-31T23:59:59Z")),
                "123456789",
            )

        val token = builder.createResumptionToken("order-1", "rdfxml", 100, filters)

        assertEquals(Triple(100, "rdfxml", filters), builder.parseResumptionTokenWithFilters(token, "order-1"))
    }

    @Test
    fun `resumption token without filters round trips`() {
        val token = builder.createResumptionToken("order-1", "rdfxml", 50)

        assertEquals(Triple(50, "rdfxml", null), builder.parseResumptionTokenWithFilters(token, "order-1"))
    }

    @Test
    fun `legacy plain resumption token is still accepted`() {
        assertEquals(
            Triple(50, "rdfxml", OaiPmhFilterParams(null, null, "123456789")),
            builder.parseResumptionTokenWithFilters("order-1:rdfxml:50|||123456789", "order-1"),
        )
    }

    @Test
    fun `resumption token for another union graph is rejected`() {
        val token = builder.createResumptionToken("order-1", "rdfxml", 50)

        assertNull(builder.parseResumptionTokenWithFilters(token, "order-2"))
    }

    @Test
    fun `malformed resumption token is rejected`() {
        assertNull(builder.parseResumptionTokenWithFilters("not*base64", "order-1"))
    }
}
