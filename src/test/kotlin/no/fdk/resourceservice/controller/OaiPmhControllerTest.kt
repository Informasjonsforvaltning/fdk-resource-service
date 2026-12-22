package no.fdk.resourceservice.controller

import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import io.mockk.verify
import no.fdk.resourceservice.model.UnionGraphOrder
import no.fdk.resourceservice.model.UnionGraphResourceSnapshot
import no.fdk.resourceservice.repository.UnionGraphResourceSnapshotRepository
import no.fdk.resourceservice.service.UnionGraphService
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.xpath
import java.time.Instant

@WebMvcTest(OaiPmhController::class)
@Import(OaiPmhResponseBuilder::class)
class OaiPmhControllerTest : BaseControllerTest() {
    @MockkBean
    private lateinit var unionGraphService: UnionGraphService

    @MockkBean
    private lateinit var unionGraphResourceSnapshotRepository: UnionGraphResourceSnapshotRepository

    @Test
    fun `ListRecords should return resource records with pagination`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-6",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.parse("2024-01-01T12:00:00Z"),
            )

        val snapshots =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-6",
                    resourceId = "resource-1",
                    resourceType = "CONCEPT",
                    resourceGraphData =
                    "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" " +
                        "xmlns:ex=\"http://example.org/\"><rdf:Description rdf:about=\"http://example.org/resource1\">" +
                        "<rdf:type rdf:resource=\"http://example.org/Concept\"/></rdf:Description></rdf:RDF>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )

        every { unionGraphService.getOrder("test-order-6") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-6",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns
            snapshots
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-6",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 2L

        // When & Then - First page should return resource-1 with resumption token if there are more
        val result1 =
            mockMvc
                .perform(
                    get("/v1/union-graphs/test-order-6/oai-pmh")
                        .param("verb", "ListRecords")
                        .param("metadataPrefix", "rdfxml"),
                ).andExpect(status().isOk)
                .andExpect(content().contentType(MediaType.APPLICATION_XML))
                .andExpect(xpath("/OAI-PMH/ListRecords/record/header/identifier[contains(., '/records/resource-1')]").exists())
                .andExpect(xpath("/OAI-PMH/ListRecords/record/header/datestamp").exists())
                .andExpect(xpath("/OAI-PMH/ListRecords/record/metadata").exists())
                .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken/@cursor").string("0"))
                .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken/@completeListSize").string("2"))
                .andReturn()

        // Verify identifier format is a valid URI
        val response1 = result1.response.contentAsString
        assert(response1.contains("/records/resource-1")) {
            "Identifier should contain the expected path"
        }

        // Second page with resumption token should return resource-2 without resumption token
        val snapshotsPage2 =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-6",
                    resourceId = "resource-2",
                    resourceType = "CONCEPT",
                    resourceGraphData =
                    "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" " +
                        "xmlns:ex=\"http://example.org/\"><rdf:Description rdf:about=\"http://example.org/resource2\">" +
                        "<rdf:type rdf:resource=\"http://example.org/Concept\"/></rdf:Description></rdf:RDF>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-6",
                "CONCEPT",
                1,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns
            snapshotsPage2
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-6",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 2L

        val resumptionToken = "test-order-6:rdfxml:1"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-6/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("resumptionToken", resumptionToken),
            ).andExpect(status().isOk)
            .andExpect(content().contentType(MediaType.APPLICATION_XML))
            .andExpect(xpath("/OAI-PMH/ListRecords/record/header/identifier[contains(., '/records/resource-2')]").exists())
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken").exists())
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken").string(""))
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken/@completeListSize").string("2"))
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken/@cursor").string("1"))
    }

    @Test
    fun `ListRecords should omit resumptionToken when the complete list fits in one response`() {
        val order =
            UnionGraphOrder(
                id = "test-order-single",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        val snapshots =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-single",
                    resourceId = "resource-1",
                    resourceType = "CONCEPT",
                    resourceGraphData =
                    "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                        "<rdf:Description rdf:about=\"http://example.org/resource1\"/></rdf:RDF>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )

        every { unionGraphService.getOrder("test-order-single") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-single",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshots
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-single",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 1L

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-single/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/ListRecords/record/header/identifier[contains(., '/records/resource-1')]").exists())
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken").doesNotExist())
    }

    @Test
    fun `ListRecords should return badResumptionToken when token is out of range`() {
        val order =
            UnionGraphOrder(
                id = "test-order-range",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-range") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-range",
                "CONCEPT",
                1650,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns emptyList()

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-range/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("resumptionToken", "test-order-range:rdfxml:1650"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badResumptionToken"))
            .andExpect(xpath("/OAI-PMH/ListRecords").doesNotExist())
    }

    @Test
    fun `ListIdentifiers should return badResumptionToken when token is out of range`() {
        val order =
            UnionGraphOrder(
                id = "test-order-range-ids",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-range-ids") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-range-ids",
                "CONCEPT",
                1650,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns emptyList()

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-range-ids/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("resumptionToken", "test-order-range-ids:rdfxml:1650"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badResumptionToken"))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers").doesNotExist())
    }

    @Test
    fun `ListRecords should return badArgument when resumptionToken is combined with metadataPrefix`() {
        val order =
            UnionGraphOrder(
                id = "test-order-exclusive",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-exclusive") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-exclusive/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("metadataPrefix", "rdfxml")
                    .param("resumptionToken", "test-order-exclusive:rdfxml:50"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers should return badArgument when resumptionToken is combined with set`() {
        val order =
            UnionGraphOrder(
                id = "test-order-exclusive-ids",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-exclusive-ids") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-exclusive-ids/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("set", "org:123456789")
                    .param("resumptionToken", "test-order-exclusive-ids:rdfxml:50"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `badArgument error should include request without attributes`() {
        val order =
            UnionGraphOrder(
                id = "test-order-req",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-req") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-req/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("metadataPrefix", "rdfxml")
                    .param("resumptionToken", "test-order-req:rdfxml:50"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").doesNotExist())
            .andExpect(xpath("/OAI-PMH/request/@metadataPrefix").doesNotExist())
    }

    @Test
    fun `badResumptionToken error should include request`() {
        val order =
            UnionGraphOrder(
                id = "test-order-req2",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.now(),
            )

        every { unionGraphService.getOrder("test-order-req2") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-req2",
                "CONCEPT",
                1650,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns emptyList()

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-req2/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("resumptionToken", "test-order-req2:rdfxml:1650"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badResumptionToken"))
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").string("ListRecords"))
            .andExpect(xpath("/OAI-PMH/request/@resumptionToken").string("test-order-req2:rdfxml:1650"))
    }

    @Test
    fun `should return 400 when verb is invalid`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-13",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-13") } returns order

        // When & Then
        mockMvc
            .perform(get("/v1/union-graphs/test-order-13/oai-pmh").param("verb", "InvalidVerb"))
            .andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badVerb"))
    }

    @Test
    fun `should return 400 when verb is missing`() {
        // When & Then
        mockMvc
            .perform(get("/v1/union-graphs/test-order/oai-pmh"))
            .andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badVerb"))
    }

    @Test
    fun `Identify should return repository information`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-identify",
                name = "Test Union Graph",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                createdAt = Instant.parse("2024-01-01T00:00:00Z"),
            )

        every { unionGraphService.getOrder("test-order-identify") } returns order

        // When & Then
        mockMvc
            .perform(get("/v1/union-graphs/test-order-identify/oai-pmh").param("verb", "Identify"))
            .andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").string("Identify"))
            .andExpect(content().contentType(MediaType.APPLICATION_XML))
            .andExpect(xpath("/OAI-PMH/Identify/repositoryName").string("FDK Union Graph: Test Union Graph"))
            .andExpect(xpath("/OAI-PMH/Identify/baseURL").exists())
            .andExpect(xpath("/OAI-PMH/Identify/protocolVersion").string("2.0"))
            .andExpect(xpath("/OAI-PMH/Identify/adminEmail").exists())
            .andExpect(xpath("/OAI-PMH/Identify/earliestDatestamp").exists())
            .andExpect(xpath("/OAI-PMH/Identify/deletedRecord").string("no"))
            .andExpect(xpath("/OAI-PMH/Identify/granularity").string("YYYY-MM-DDThh:mm:ssZ"))
    }

    @Test
    fun `Identify should return 404 when union graph does not exist`() {
        // Given
        every { unionGraphService.getOrder("non-existent") } returns null

        // When & Then
        mockMvc
            .perform(get("/v1/union-graphs/non-existent/oai-pmh").param("verb", "Identify"))
            .andExpect(status().isNotFound)
            .andExpect(xpath("/OAI-PMH/error/@code").string("idDoesNotExist"))
    }

    @Test
    fun `ListMetadataFormats should return rdfxml format`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-formats",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-formats") } returns order

        // When & Then
        mockMvc
            .perform(get("/v1/union-graphs/test-order-formats/oai-pmh").param("verb", "ListMetadataFormats"))
            .andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").string("ListMetadataFormats"))
            .andExpect(content().contentType(MediaType.APPLICATION_XML))
            .andExpect(xpath("/OAI-PMH/ListMetadataFormats/metadataFormat/metadataPrefix").string("rdfxml"))
            .andExpect(xpath("/OAI-PMH/ListMetadataFormats/metadataFormat/schema").exists())
            .andExpect(xpath("/OAI-PMH/ListMetadataFormats/metadataFormat/metadataNamespace").exists())
    }

    @Test
    fun `ListMetadataFormats should validate identifier when provided`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-formats",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        val snapshot =
            UnionGraphResourceSnapshot(
                unionGraphId = "test-order-formats",
                resourceId = "resource-1",
                resourceType = "CONCEPT",
                resourceGraphData = "<rdf:RDF></rdf:RDF>",
                resourceGraphFormat = "RDF_XML",
            )

        every { unionGraphService.getOrder("test-order-formats") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceId(
                "test-order-formats",
                "resource-1",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshot

        // When & Then - valid identifier (using path-based format)
        val baseUrl = "http://localhost/v1/union-graphs/test-order-formats/oai-pmh"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-formats/oai-pmh")
                    .param("verb", "ListMetadataFormats")
                    .param("identifier", "$baseUrl/records/resource-1"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/ListMetadataFormats/metadataFormat/metadataPrefix").string("rdfxml"))

        // When & Then - invalid identifier
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceId(
                "test-order-formats",
                "invalid-resource",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns null

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-formats/oai-pmh")
                    .param("verb", "ListMetadataFormats")
                    .param("identifier", "$baseUrl/records/invalid-resource"),
            ).andExpect(status().isNotFound)
            .andExpect(xpath("/OAI-PMH/error/@code").string("idDoesNotExist"))
    }

    @Test
    fun `GetRecord should return a single record`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                processedAt = Instant.parse("2024-01-01T12:00:00Z"),
            )

        val snapshot =
            UnionGraphResourceSnapshot(
                unionGraphId = "test-order-get",
                resourceId = "resource-1",
                resourceType = "CONCEPT",
                resourceGraphData =
                "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" " +
                    "xmlns:ex=\"http://example.org/\"><rdf:Description rdf:about=\"http://example.org/resource1\">" +
                    "<rdf:type rdf:resource=\"http://example.org/Concept\"/></rdf:Description></rdf:RDF>",
                resourceGraphFormat = "RDF_XML",
            )

        every { unionGraphService.getOrder("test-order-get") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceId(
                "test-order-get",
                "resource-1",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshot

        // When & Then
        val baseUrl = "http://localhost/v1/union-graphs/test-order-get/oai-pmh"
        val result =
            mockMvc
                .perform(
                    get("/v1/union-graphs/test-order-get/oai-pmh")
                        .param("verb", "GetRecord")
                        .param("identifier", "$baseUrl/records/resource-1")
                        .param("metadataPrefix", "rdfxml"),
                ).andExpect(status().isOk)
                .andExpect(xpath("/OAI-PMH/request").exists())
                .andExpect(xpath("/OAI-PMH/request/@verb").string("GetRecord"))
                .andExpect(content().contentType(MediaType.APPLICATION_XML))
                .andExpect(xpath("/OAI-PMH/GetRecord/record/header/identifier[contains(., '/records/resource-1')]").exists())
                .andExpect(xpath("/OAI-PMH/GetRecord/record/header/datestamp").exists())
                .andExpect(xpath("/OAI-PMH/GetRecord/record/metadata").exists())
                .andReturn()

        // Verify identifier is a valid URI
        val response = result.response.contentAsString
        assert(response.contains("/records/resource-1")) {
            "Identifier should contain the expected path"
        }
    }

    @Test
    fun `GetRecord should return 400 when identifier is missing`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-get") } returns order

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `GetRecord should return 400 when metadataPrefix is missing`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-get") } returns order

        // When & Then
        val baseUrl = "http://localhost/v1/union-graphs/test-order-get/oai-pmh"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("identifier", "$baseUrl/records/resource-1"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `GetRecord should return 400 when metadataPrefix is not rdfxml`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-get") } returns order

        // When & Then
        val baseUrl = "http://localhost/v1/union-graphs/test-order-get/oai-pmh"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("identifier", "$baseUrl/records/resource-1")
                    .param("metadataPrefix", "oai_dc"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `GetRecord should return 404 when record does not exist`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-get") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceId(
                "test-order-get",
                "non-existent",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns null

        // When & Then
        val baseUrl = "http://localhost/v1/union-graphs/test-order-get/oai-pmh"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("identifier", "$baseUrl/records/non-existent")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isNotFound)
            .andExpect(xpath("/OAI-PMH/error/@code").string("idDoesNotExist"))
    }

    @Test
    fun `GetRecord should return 400 when identifier format is invalid`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-get",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-get") } returns order

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("identifier", "invalid-format")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers should return record headers with pagination`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-identifiers",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.parse("2024-01-01T12:00:00Z"),
            )

        val snapshots =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-identifiers",
                    resourceId = "resource-1",
                    resourceType = "CONCEPT",
                    resourceGraphData = "<rdf:RDF></rdf:RDF>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )

        every { unionGraphService.getOrder("test-order-identifiers") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-identifiers",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshots
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-identifiers",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 1L

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-identifiers/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").string("ListIdentifiers"))
            .andExpect(content().contentType(MediaType.APPLICATION_XML))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/identifier[contains(., '/records/resource-1')]").exists())
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/datestamp").exists())
            // Should not have metadata element
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/metadata").doesNotExist())
    }

    @Test
    fun `ListIdentifiers should support resumption tokens`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-identifiers",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
            )

        val snapshotsPage1 =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-identifiers",
                    resourceId = "resource-1",
                    resourceType = "CONCEPT",
                    resourceGraphData = "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"/>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )

        val snapshotsPage2 =
            listOf(
                UnionGraphResourceSnapshot(
                    unionGraphId = "test-order-identifiers",
                    resourceId = "resource-2",
                    resourceType = "CONCEPT",
                    resourceGraphData = "<rdf:RDF></rdf:RDF>",
                    resourceGraphFormat = "RDF_XML",
                ),
            )

        every { unionGraphService.getOrder("test-order-identifiers") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-identifiers",
                "CONCEPT",
                1,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshotsPage2
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-identifiers",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 2L
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-identifiers",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshotsPage1

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-identifiers/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken/@cursor").string("0"))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken/@completeListSize").string("2"))

        // When & Then
        val resumptionToken = "test-order-identifiers:rdfxml:1"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-identifiers/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("resumptionToken", resumptionToken),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/identifier[contains(., '/records/resource-2')]").exists())
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken").exists())
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken").string(""))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken/@completeListSize").string("2"))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken/@cursor").string("1"))
    }

    @Test
    fun `ListIdentifiers should return 400 when metadataPrefix is missing`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-identifiers",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-identifiers") } returns order

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-identifiers/oai-pmh")
                    .param("verb", "ListIdentifiers"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers should return 400 when metadataPrefix is not rdfxml`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-identifiers",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )

        every { unionGraphService.getOrder("test-order-identifiers") } returns order

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-identifiers/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "oai_dc"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers should return 404 when union graph does not exist`() {
        // Given
        every { unionGraphService.getOrder("non-existent") } returns null

        // When & Then
        mockMvc
            .perform(
                get("/v1/union-graphs/non-existent/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isNotFound)
            .andExpect(xpath("/OAI-PMH/error/@code").string("idDoesNotExist"))
    }

    @Test
    fun `ListIdentifiers should return 404 when union graph is FAILED`() {
        val order =
            UnionGraphOrder(
                id = "test-order-failed",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.FAILED,
            )

        every { unionGraphService.getOrder("test-order-failed") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-failed/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isNotFound)
            .andExpect(xpath("/OAI-PMH/error/@code").string("idDoesNotExist"))
    }

    @Test
    fun `ListIdentifiers should return 200 when union graph is PENDING and allow access to existing snapshots`() {
        val order =
            UnionGraphOrder(
                id = "test-order-pending",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.PENDING,
                resourceTypes = listOf("CONCEPT"),
            )

        every { unionGraphService.getOrder("test-order-pending") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-pending",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns emptyList()
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-pending",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns 0L

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-pending/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/ListIdentifiers").exists())
    }

    @Test
    fun `responseDate should be present and in ISO format for all responses`() {
        // Given
        val order =
            UnionGraphOrder(
                id = "test-order-response-date",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                createdAt = Instant.parse("2024-01-01T00:00:00Z"),
            )

        every { unionGraphService.getOrder("test-order-response-date") } returns order

        // When & Then - Test Identify verb
        val result =
            mockMvc
                .perform(get("/v1/union-graphs/test-order-response-date/oai-pmh").param("verb", "Identify"))
                .andExpect(status().isOk)
                .andExpect(content().contentType(MediaType.APPLICATION_XML))
                .andExpect(xpath("/OAI-PMH/responseDate").exists())
                .andReturn()

        // Extract responseDate and validate ISO format
        val responseContent = result.response.contentAsString
        val responseDateMatch =
            java.util.regex.Pattern
                .compile("<responseDate>(.*?)</responseDate>")
                .matcher(responseContent)
        assert(responseDateMatch.find()) { "responseDate element should be present" }

        val responseDate = responseDateMatch.group(1)
        // Validate ISO 8601 format: yyyy-MM-dd'T'HH:mm:ss'Z'
        val isoPattern =
            java.util.regex.Pattern
                .compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z")
        assert(isoPattern.matcher(responseDate).matches()) {
            "responseDate should be in ISO format (yyyy-MM-dd'T'HH:mm:ss'Z'), but was: $responseDate"
        }

        // Verify it can be parsed as Instant
        try {
            val parsedDate = Instant.parse(responseDate)
            assert(parsedDate.isAfter(Instant.now().minusSeconds(5))) {
                "responseDate should be recent (within last 5 seconds)"
            }
            assert(parsedDate.isBefore(Instant.now().plusSeconds(5))) {
                "responseDate should be recent (within next 5 seconds)"
            }
        } catch (e: Exception) {
            throw AssertionError("responseDate should be parseable as Instant: $responseDate", e)
        }
    }

    @Test
    fun `responseDate should be present in error responses`() {
        // When & Then - Test error response
        val result =
            mockMvc
                .perform(get("/v1/union-graphs/test-order/oai-pmh"))
                .andExpect(status().isBadRequest)
                .andExpect(xpath("/OAI-PMH/responseDate").exists())
                .andExpect(xpath("/OAI-PMH/request").exists())
                .andExpect(xpath("/OAI-PMH/request/@verb").doesNotExist())
                .andReturn()

        // Extract responseDate and validate ISO format
        val responseContent = result.response.contentAsString
        val responseDateMatch =
            java.util.regex.Pattern
                .compile("<responseDate>(.*?)</responseDate>")
                .matcher(responseContent)
        assert(responseDateMatch.find()) { "responseDate element should be present in error responses" }

        val responseDate = responseDateMatch.group(1)
        // Validate ISO 8601 format: yyyy-MM-dd'T'HH:mm:ss'Z'
        val isoPattern =
            java.util.regex.Pattern
                .compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z")
        assert(isoPattern.matcher(responseDate).matches()) {
            "responseDate should be in ISO format (yyyy-MM-dd'T'HH:mm:ss'Z'), but was: $responseDate"
        }
    }

    @Test
    fun `ListSets should return org set with setSpec and setName`() {
        val order =
            UnionGraphOrder(
                id = "test-order-sets",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )
        every { unionGraphService.getOrder("test-order-sets") } returns order

        mockMvc
            .perform(get("/v1/union-graphs/test-order-sets/oai-pmh").param("verb", "ListSets"))
            .andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request").exists())
            .andExpect(xpath("/OAI-PMH/request/@verb").string("ListSets"))
            .andExpect(content().contentType(MediaType.APPLICATION_XML))
            .andExpect(xpath("/OAI-PMH/ListSets/set/setSpec").string("org"))
            .andExpect(xpath("/OAI-PMH/ListSets/set/setName").string("Organization (by orgnr)"))
    }

    @Test
    fun `ListIdentifiers with from and until should use filtered repository and echo params in request`() {
        val order =
            UnionGraphOrder(
                id = "test-order-dates",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
            )
        val snapshot =
            UnionGraphResourceSnapshot(
                unionGraphId = "test-order-dates",
                resourceId = "resource-1",
                resourceType = "CONCEPT",
                resourceGraphData = "<rdf:RDF></rdf:RDF>",
                resourceGraphFormat = "RDF_XML",
                resourceModifiedAt = Instant.parse("2024-06-15T10:00:00Z"),
                publisherOrgnr = null,
            )

        every { unionGraphService.getOrder("test-order-dates") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-dates",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
                java.sql.Timestamp.from(Instant.parse("2024-01-01T00:00:00Z")),
                java.sql.Timestamp.from(Instant.parse("2024-12-31T23:59:59Z")),
                null,
            )
        } returns listOf(snapshot)
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-dates",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
                java.sql.Timestamp.from(Instant.parse("2024-01-01T00:00:00Z")),
                java.sql.Timestamp.from(Instant.parse("2024-12-31T23:59:59Z")),
                null,
            )
        } returns 1L

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-dates/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("from", "2024-01-01T00:00:00Z")
                    .param("until", "2024-12-31T23:59:59Z"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request/@from").string("2024-01-01T00:00:00Z"))
            .andExpect(xpath("/OAI-PMH/request/@until").string("2024-12-31T23:59:59Z"))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/datestamp").string("2024-06-15T10:00:00Z"))
    }

    @Test
    fun `ListIdentifiers with set org orgnr should filter by publisher and include setSpec in header`() {
        val order =
            UnionGraphOrder(
                id = "test-order-set",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
            )
        val snapshot =
            UnionGraphResourceSnapshot(
                unionGraphId = "test-order-set",
                resourceId = "resource-1",
                resourceType = "CONCEPT",
                resourceGraphData = "<rdf:RDF></rdf:RDF>",
                resourceGraphFormat = "RDF_XML",
                resourceModifiedAt = null,
                publisherOrgnr = "986252932",
            )

        every { unionGraphService.getOrder("test-order-set") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                "test-order-set",
                "CONCEPT",
                0,
                50,
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
                null,
                null,
                "986252932",
            )
        } returns listOf(snapshot)
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(
                "test-order-set",
                "CONCEPT",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
                null,
                null,
                "986252932",
            )
        } returns 1L

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-set/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("set", "org:986252932"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/request/@set").string("org:986252932"))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/setSpec").string("org:986252932"))
    }

    @Test
    fun `ListIdentifiers should return badArgument when set format is invalid`() {
        val order =
            UnionGraphOrder(
                id = "test-order-bad-set",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
            )
        every { unionGraphService.getOrder("test-order-bad-set") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-bad-set/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("set", "invalid-set"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers should return badArgument when from is after until`() {
        val order =
            UnionGraphOrder(
                id = "test-order-bad-dates",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
            )
        every { unionGraphService.getOrder("test-order-bad-dates") } returns order

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-bad-dates/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("from", "2024-12-31T00:00:00Z")
                    .param("until", "2024-01-01T00:00:00Z"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `GetRecord should use resourceModifiedAt for datestamp and setSpec when publisherOrgnr present`() {
        val order =
            UnionGraphOrder(
                id = "test-order-get-datestamp",
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("CONCEPT"),
                processedAt = Instant.parse("2024-01-01T12:00:00Z"),
            )
        val snapshot =
            UnionGraphResourceSnapshot(
                unionGraphId = "test-order-get-datestamp",
                resourceId = "resource-1",
                resourceType = "CONCEPT",
                resourceGraphData = "<rdf:RDF></rdf:RDF>",
                resourceGraphFormat = "RDF_XML",
                resourceModifiedAt = Instant.parse("2024-06-10T14:30:00Z"),
                publisherOrgnr = "974760673",
            )

        every { unionGraphService.getOrder("test-order-get-datestamp") } returns order
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceId(
                "test-order-get-datestamp",
                "resource-1",
                java.sql.Timestamp.valueOf("2099-12-31 23:59:59"),
            )
        } returns snapshot

        val baseUrl = "http://localhost/v1/union-graphs/test-order-get-datestamp/oai-pmh"
        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-get-datestamp/oai-pmh")
                    .param("verb", "GetRecord")
                    .param("metadataPrefix", "rdfxml")
                    .param("identifier", "$baseUrl/records/resource-1"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/GetRecord/record/header/datestamp").string("2024-06-10T14:30:00Z"))
            .andExpect(xpath("/OAI-PMH/GetRecord/record/header/setSpec").string("org:974760673"))
    }

    private fun pagedSnapshots(unionGraphId: String, range: IntRange, publisherOrgnr: String? = null) = range.map {
        UnionGraphResourceSnapshot(
            unionGraphId = unionGraphId,
            resourceId = "resource-$it",
            resourceType = "DATASET",
            resourceGraphData = "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"></rdf:RDF>",
            resourceGraphFormat = "RDF_XML",
            resourceModifiedAt = Instant.parse("2024-06-15T10:00:00Z"),
            publisherOrgnr = publisherOrgnr,
        )
    }

    private fun resumptionTokenFrom(response: String): String {
        val token =
            Regex("""<resumptionToken[^>]*>([^<]+)</resumptionToken>""")
                .find(response)
                ?.groupValues
                ?.get(1)
        assertNotNull(token)
        assertTrue(token!!.matches(Regex("^[A-Za-z0-9_-]+$")), token)
        return token
    }

    @Test
    fun `ListRecords with set should keep the set filter when following the resumption token`() {
        val id = "test-order-set-paging"
        val orgnr = "971040238"
        val sentinel = java.sql.Timestamp.valueOf("2099-12-31 23:59:59")
        every { unionGraphService.getOrder(id) } returns
            UnionGraphOrder(
                id = id,
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("DATASET"),
            )
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                0,
                50,
                sentinel,
                null,
                null,
                orgnr,
            )
        } returns pagedSnapshots(id, 1..50, orgnr)
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                50,
                50,
                sentinel,
                null,
                null,
                orgnr,
            )
        } returns pagedSnapshots(id, 51..51, orgnr)
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(id, "DATASET", sentinel, null, null, orgnr)
        } returns 51L

        val firstPage =
            mockMvc
                .perform(
                    get("/v1/union-graphs/$id/oai-pmh")
                        .param("verb", "ListRecords")
                        .param("metadataPrefix", "rdfxml")
                        .param("set", "org:$orgnr"),
                ).andExpect(status().isOk)
                .andExpect(xpath("count(/OAI-PMH/ListRecords/record)").number(50.0))
                .andReturn()
                .response.contentAsString

        mockMvc
            .perform(
                get("/v1/union-graphs/$id/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("resumptionToken", resumptionTokenFrom(firstPage)),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/error").doesNotExist())
            .andExpect(xpath("count(/OAI-PMH/ListRecords/record)").number(1.0))
            .andExpect(xpath("/OAI-PMH/ListRecords/record/header/identifier[contains(., '/records/resource-51')]").exists())
            .andExpect(xpath("/OAI-PMH/ListRecords/record/header/setSpec").string("org:$orgnr"))
            .andExpect(xpath("/OAI-PMH/ListRecords/resumptionToken/@cursor").string("50"))

        verify(exactly = 1) {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                50,
                50,
                sentinel,
                null,
                null,
                orgnr,
            )
        }
    }

    @Test
    fun `ListIdentifiers with from and until should keep the date filters when following the resumption token`() {
        val id = "test-order-dates-paging"
        val sentinel = java.sql.Timestamp.valueOf("2099-12-31 23:59:59")
        val fromTs = java.sql.Timestamp.from(Instant.parse("2024-01-01T00:00:00Z"))
        val untilTs = java.sql.Timestamp.from(Instant.parse("2024-12-31T23:59:59Z"))
        every { unionGraphService.getOrder(id) } returns
            UnionGraphOrder(
                id = id,
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("DATASET"),
            )
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                0,
                50,
                sentinel,
                fromTs,
                untilTs,
                null,
            )
        } returns pagedSnapshots(id, 1..50)
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                50,
                50,
                sentinel,
                fromTs,
                untilTs,
                null,
            )
        } returns pagedSnapshots(id, 51..51)
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(id, "DATASET", sentinel, fromTs, untilTs, null)
        } returns 51L

        val firstPage =
            mockMvc
                .perform(
                    get("/v1/union-graphs/$id/oai-pmh")
                        .param("verb", "ListIdentifiers")
                        .param("metadataPrefix", "rdfxml")
                        .param("from", "2024-01-01T00:00:00Z")
                        .param("until", "2024-12-31T23:59:59Z"),
                ).andExpect(status().isOk)
                .andExpect(xpath("count(/OAI-PMH/ListIdentifiers/header)").number(50.0))
                .andReturn()
                .response.contentAsString

        mockMvc
            .perform(
                get("/v1/union-graphs/$id/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("resumptionToken", resumptionTokenFrom(firstPage)),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/error").doesNotExist())
            .andExpect(xpath("count(/OAI-PMH/ListIdentifiers/header)").number(1.0))
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/header/identifier[contains(., '/records/resource-51')]").exists())
            .andExpect(xpath("/OAI-PMH/ListIdentifiers/resumptionToken/@cursor").string("50"))

        verify(exactly = 1) {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                50,
                50,
                sentinel,
                fromTs,
                untilTs,
                null,
            )
        }
    }

    @Test
    fun `ListIdentifiers should return badArgument when from is not a valid date`() {
        every { unionGraphService.getOrder("test-order-invalid-from") } returns
            UnionGraphOrder(id = "test-order-invalid-from", name = "Test Order", status = UnionGraphOrder.GraphStatus.COMPLETED)

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-invalid-from/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("from", "2026-13-45"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListRecords should return badArgument when until is not a valid date`() {
        every { unionGraphService.getOrder("test-order-invalid-until") } returns
            UnionGraphOrder(id = "test-order-invalid-until", name = "Test Order", status = UnionGraphOrder.GraphStatus.COMPLETED)

        mockMvc
            .perform(
                get("/v1/union-graphs/test-order-invalid-until/oai-pmh")
                    .param("verb", "ListRecords")
                    .param("metadataPrefix", "rdfxml")
                    .param("until", "not-a-date"),
            ).andExpect(status().isBadRequest)
            .andExpect(xpath("/OAI-PMH/error/@code").string("badArgument"))
    }

    @Test
    fun `ListIdentifiers with date-only until should include the whole day`() {
        val id = "test-order-until-day"
        val sentinel = java.sql.Timestamp.valueOf("2099-12-31 23:59:59")
        val endOfDay = java.sql.Timestamp.from(Instant.parse("2024-06-15T23:59:59.999999Z"))
        every { unionGraphService.getOrder(id) } returns
            UnionGraphOrder(
                id = id,
                name = "Test Order",
                status = UnionGraphOrder.GraphStatus.COMPLETED,
                resourceTypes = listOf("DATASET"),
            )
        every {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                0,
                50,
                sentinel,
                null,
                endOfDay,
                null,
            )
        } returns pagedSnapshots(id, 1..1)
        every {
            unionGraphResourceSnapshotRepository.countByUnionGraphIdAndResourceType(id, "DATASET", sentinel, null, endOfDay, null)
        } returns 1L

        mockMvc
            .perform(
                get("/v1/union-graphs/$id/oai-pmh")
                    .param("verb", "ListIdentifiers")
                    .param("metadataPrefix", "rdfxml")
                    .param("until", "2024-06-15"),
            ).andExpect(status().isOk)
            .andExpect(xpath("/OAI-PMH/error").doesNotExist())
            .andExpect(xpath("count(/OAI-PMH/ListIdentifiers/header)").number(1.0))

        verify(exactly = 1) {
            unionGraphResourceSnapshotRepository.findByUnionGraphIdAndResourceTypePaginated(
                id,
                "DATASET",
                0,
                50,
                sentinel,
                null,
                endOfDay,
                null,
            )
        }
    }
}
