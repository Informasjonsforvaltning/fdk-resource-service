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

    @Test
    fun `invalid from or until is rejected instead of ignored`() {
        assertTrue(builder.parseAndValidateFilters("2026-13-45", null, null) is OaiPmhResponseBuilder.FilterParseResult.Invalid)
        assertTrue(builder.parseAndValidateFilters(null, "yesterday", null) is OaiPmhResponseBuilder.FilterParseResult.Invalid)
    }

    @Test
    fun `no filters gives valid result without params`() {
        assertEquals(OaiPmhResponseBuilder.FilterParseResult.Valid(null), builder.parseAndValidateFilters(null, null, null))
    }

    @Test
    fun `date-only until covers the whole day while from starts at midnight`() {
        assertEquals(
            OaiPmhResponseBuilder.FilterParseResult.Valid(
                OaiPmhFilterParams(
                    Timestamp.from(Instant.parse("2024-06-15T00:00:00Z")),
                    Timestamp.from(Instant.parse("2024-06-15T23:59:59.999999Z")),
                    null,
                ),
            ),
            builder.parseAndValidateFilters("2024-06-15", "2024-06-15", null),
        )
    }

    @Test
    fun `date-only until survives the resumption token`() {
        val filters = (builder.parseAndValidateFilters(null, "2024-06-15", null) as OaiPmhResponseBuilder.FilterParseResult.Valid).params
        val token = builder.createResumptionToken("order-1", "rdfxml", 50, filters)

        assertEquals(Triple(50, "rdfxml", filters), builder.parseResumptionTokenWithFilters(token, "order-1"))
    }
}
