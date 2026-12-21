package no.fdk.resourceservice.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import no.fdk.resourceservice.controller.OaiPmhController
import no.fdk.resourceservice.controller.OaiPmhResponseBuilder
import no.fdk.resourceservice.controller.UnionGraphController
import no.fdk.resourceservice.controller.UnionGraphRequestHandler
import no.fdk.resourceservice.model.UnionGraphOrder
import no.fdk.resourceservice.repository.UnionGraphResourceSnapshotRepository
import no.fdk.resourceservice.service.RdfService
import no.fdk.resourceservice.service.UnionGraphService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@WebMvcTest(UnionGraphController::class, OaiPmhController::class)
@ActiveProfiles("test")
@Import(
    SecurityConfig::class,
    UnionGraphRequestHandler::class,
    OaiPmhResponseBuilder::class,
    SecurityConfigTest.TestConfig::class,
)
@TestPropertySource(properties = ["app.union-graphs.api-key=test-api-key"])
class SecurityConfigTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockkBean
    private lateinit var unionGraphService: UnionGraphService

    @MockkBean
    private lateinit var rdfService: RdfService

    @MockkBean
    private lateinit var unionGraphResourceSnapshotRepository: UnionGraphResourceSnapshotRepository

    @TestConfiguration
    class TestConfig {
        @Bean
        fun objectMapper(): ObjectMapper = jacksonObjectMapper()

        @Bean
        fun unionGraphFeatureConfig(): UnionGraphFeatureConfig = UnionGraphFeatureConfig(deleteEnabled = false, resetEnabled = false)
    }

    private val orderId = "public-order"

    private fun stubCompletedOrder() {
        val order =
            UnionGraphOrder(
                id = orderId,
                name = "Public Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("DATASET"),
                processedAt = Instant.parse("2024-01-01T12:00:00Z"),
            )
        every { unionGraphService.getAvailableOrders() } returns listOf(order)
        every { unionGraphService.getOrder(orderId) } returns order
        every { unionGraphService.getResourceCount(orderId) } returns 0L
    }

    @Test
    fun `HEAD available should return 200 without API key`() {
        stubCompletedOrder()

        mockMvc.perform(head("/v1/union-graphs/available")).andExpect(status().isOk)
    }

    @Test
    fun `HEAD info should return 200 without API key`() {
        stubCompletedOrder()

        mockMvc.perform(head("/v1/union-graphs/$orderId/info")).andExpect(status().isOk)
    }

    @Test
    fun `HEAD oai-pmh should return 200 without API key`() {
        stubCompletedOrder()

        mockMvc
            .perform(head("/v1/union-graphs/$orderId/oai-pmh").param("verb", "Identify"))
            .andExpect(status().isOk)
    }

    @Test
    fun `HEAD graph should not be rejected without API key`() {
        stubCompletedOrder()

        val status =
            mockMvc
                .perform(head("/v1/union-graphs/$orderId/graph"))
                .andReturn()
                .response.status

        assert(status != 401 && status != 403) { "Expected HEAD graph to be public, got $status" }
    }

    @Test
    fun `protected endpoint should still require API key`() {
        mockMvc.perform(get("/v1/union-graphs")).andExpect(status().isForbidden)
        mockMvc.perform(head("/v1/union-graphs")).andExpect(status().isForbidden)
    }
}
