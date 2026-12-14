package no.nav.soknad.innsending.consumerapis.antivirus

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.put
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import io.prometheus.metrics.model.registry.PrometheusRegistry
import nl.altindag.log.LogCaptor
import no.nav.soknad.innsending.supervision.InnsenderMetrics
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AntivirusServiceTest {

	companion object {
		// Uses the same stubs as the application tests, from src/test/resources/mappings/antivirusStub.json
		@JvmField
		@RegisterExtension
		val wireMock: WireMockExtension = WireMockExtension.newInstance()
			.options(wireMockConfig().dynamicPort().withRootDirectory("src/test/resources"))
			.build()
	}

	private lateinit var antivirusService: AntivirusService
	private val logCaptor = LogCaptor.forClass(AntivirusService::class.java)

	@BeforeEach
	fun setup() {
		val restClient = RestClient.builder()
			.baseUrl("${wireMock.baseUrl()}/antivirus")
			.requestFactory(SimpleClientHttpRequestFactory())
			.build()
		antivirusService = AntivirusService(restClient, InnsenderMetrics(PrometheusRegistry()))
	}

	@AfterEach
	fun tearDown() {
		wireMock.resetToDefaultMappings()
		logCaptor.clearLogs()
	}

	@Test
	fun `Skal gi true naar virusscan returnerer OK`() {
		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.OK, result)
		assertTrue(logCaptor.errorLogs.isEmpty())
		assertTrue(logCaptor.logs.none { it.contains("testfile") })
	}

	@Test
	fun `Skal gi false naar virusscan returnerer FOUND`() {
		wireMock.setScenarioState("antivirus", "virus-found")

		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.FOUND, result)
		assertTrue(logCaptor.errorLogs.isEmpty())
		assertTrue(logCaptor.warnLogs.single().contains("EICAR-TEST-STRING"))
		assertTrue(logCaptor.logs.none { it.contains("testfile") })
	}

	@Test
	fun `Skal gi false naar virusscan returnerer ERROR`() {
		wireMock.setScenarioState("antivirus", "virus-error")

		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.ERROR, result)
		assertEquals(1, logCaptor.errorLogs.size)
		assertTrue(logCaptor.errorLogs.single().contains("503"))
		assertTrue(logCaptor.errorLogs.single().contains("Scan failure"))
		assertTrue(logCaptor.logs.none { it.contains("testfile") })
	}

	@Test
	fun `Skal returnere ERROR og ikke logge filnavn ved 200-respons med ERROR`() {
		wireMock.stubFor(
			put(urlEqualTo("/antivirus/api/v2/scan"))
				.atPriority(1)
				.willReturn(
					aResponse()
						.withStatus(200)
						.withHeader("Content-Type", "application/json")
						.withBody("""[{"filename":"sensitivt-filnavn.pdf","result":"ERROR","virus":"","error":"Scan failure"}]""")
				)
		)

		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.ERROR, result)
		assertEquals(1, logCaptor.errorLogs.size)
		assertTrue(logCaptor.errorLogs.single().contains("Scan failure"))
		assertTrue(logCaptor.logs.none { it.contains("sensitivt-filnavn.pdf") })
	}

	@Test
	fun `Skal returnere ERROR og logge en error ved tilkoblingsfeil`() {
		wireMock.stubFor(
			put(urlEqualTo("/antivirus/api/v2/scan"))
				.atPriority(1)
				.willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
		)

		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.ERROR, result)
		assertEquals(1, logCaptor.errorLogs.size)
	}

	@Test
	fun `Skal returnere ERROR og logge en error ved ugyldig 2xx-respons`() {
		wireMock.stubFor(
			put(urlEqualTo("/antivirus/api/v2/scan"))
				.atPriority(1)
				.willReturn(
					aResponse()
						.withStatus(200)
						.withHeader("Content-Type", "application/json")
						.withBody("ikke-json")
				)
		)

		val result = antivirusService.scan("testfil".toByteArray())

		assertEquals(AntivirusScanResult.ERROR, result)
		assertEquals(1, logCaptor.errorLogs.size)
	}
}
