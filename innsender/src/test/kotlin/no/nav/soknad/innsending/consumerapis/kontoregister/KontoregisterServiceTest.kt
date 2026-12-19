package no.nav.soknad.innsending.consumerapis.kontoregister

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.junit5.WireMockExtension
import com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED
import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.RegisterExtension
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient

class KontoregisterServiceTest {

	companion object {
		private const val HENT_AKTIV_KONTO_URL = "/kontoregister-api/api/borger/v1/hent-aktiv-konto"

		// Uses the same stubs as the application tests, from src/test/resources/mappings/kontoregisterBorger.json
		@JvmField
		@RegisterExtension
		val wireMock: WireMockExtension = WireMockExtension.newInstance()
			.options(wireMockConfig().dynamicPort().withRootDirectory("src/test/resources"))
			.build()
	}

	private lateinit var kontoregisterService: KontoregisterService

	@BeforeEach
	fun setup() {
		wireMock.resetAll()
		val restClient = RestClient.builder()
			.baseUrl("${wireMock.baseUrl()}/kontoregister-api/api/borger")
			.requestFactory(SimpleClientHttpRequestFactory())
			.build()
		kontoregisterService = KontoregisterService(restClient, ExternalCalls(ExternalCallMetrics(PrometheusRegistry())))
	}

	@Test
	fun `Should get correct kontonummer`() {
		val kontonummer = kontoregisterService.getKontonummer()

		assertEquals("8361347234732292", kontonummer)
	}

	@Test
	fun `Should throw ExternalIntegrationException without retrying on 400`() {
		wireMock.setScenarioState("kontoregister-borger", "failed")

		val exception = assertThrows<ExternalIntegrationException> {
			kontoregisterService.getKontonummer()
		}

		assertEquals(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, exception.operation)
		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_4XX, exception.failureType)
		assertEquals(400, exception.httpStatus)
		wireMock.verify(1, getRequestedFor(urlPathEqualTo(HENT_AKTIV_KONTO_URL)))
	}

	@Test
	fun `retries once on 503 and succeeds when the second attempt succeeds`() {
		wireMock.stubFor(
			get(urlPathEqualTo(HENT_AKTIV_KONTO_URL))
				.atPriority(1)
				.inScenario("kontoregister-retry-success")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("recovered")
				.willReturn(aResponse().withStatus(503))
		)

		val kontonummer = kontoregisterService.getKontonummer()

		assertEquals("8361347234732292", kontonummer)
		wireMock.verify(2, getRequestedFor(urlPathEqualTo(HENT_AKTIV_KONTO_URL)))
	}
}
