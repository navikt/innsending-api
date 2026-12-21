package no.nav.soknad.innsending.consumerapis.soknadsmottaker

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.client.WireMock.ok
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED
import io.mockk.every
import io.mockk.mockk
import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.config.RestClientOAuthConfig
import no.nav.soknad.innsending.config.RestConfig
import no.nav.soknad.innsending.consumerapis.external.ExternalApp
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.external.externalCallCount
import no.nav.soknad.innsending.consumerapis.external.externalRetryCount
import no.nav.soknad.innsending.consumerapis.token.AccessTokenProvider
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.innsending.model.VisningsType
import no.nav.soknad.innsending.utils.builders.DokumentSoknadDtoTestBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.OffsetDateTime

class MottakerAPIClientTest {

	private val wireMock = WireMockServer(wireMockConfig().dynamicPort())
	private val accessTokenProvider = mockk<AccessTokenProvider>()
	private lateinit var registry: PrometheusRegistry
	private lateinit var mottakerAPI: MottakerAPI

	@BeforeEach
	fun setUp() {
		wireMock.start()
		registry = PrometheusRegistry()
		every { accessTokenProvider.getMachineToken(any()) } returns "synthetic-token"
		val restConfig = RestConfig().apply { soknadsMottakerHost = wireMock.baseUrl() }
		val restClient = RestClientOAuthConfig("innsending-api")
			.soknadsmottakerRestClient(restConfig, accessTokenProvider, "api://dev-gcp.team-soknad.soknadsmottaker/.default")
		mottakerAPI = MottakerAPI(restConfig, restClient, ExternalCalls(ExternalCallMetrics(registry)), retryDelayMs = 1)
	}

	@AfterEach
	fun tearDown() {
		wireMock.stop()
	}

	@Test
	fun `sends logged-in submission and records success`() {
		wireMock.stubFor(post(urlEqualTo("/loggedin-soknad")).willReturn(ok()))
		val soknad = soknad(VisningsType.fyllUt)

		mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())

		wireMock.verify(1, postRequestedFor(urlEqualTo("/loggedin-soknad")))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE)
		)
	}

	@Test
	fun `sends nologin submission to the nologin endpoint and records success`() {
		wireMock.stubFor(post(urlEqualTo("/nologin-soknad")).willReturn(ok()))
		val soknad = soknad(VisningsType.nologin)

		mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())

		wireMock.verify(1, postRequestedFor(urlEqualTo("/nologin-soknad")))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE)
		)
	}

	@Test
	fun `retries on 503 and succeeds when a later attempt succeeds`() {
		wireMock.stubFor(
			post(urlEqualTo("/loggedin-soknad"))
				.inScenario("submit-retry-success")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("recovered")
				.willReturn(aResponse().withStatus(503))
		)
		wireMock.stubFor(
			post(urlEqualTo("/loggedin-soknad"))
				.inScenario("submit-retry-success")
				.whenScenarioStateIs("recovered")
				.willReturn(ok())
		)
		val soknad = soknad(VisningsType.fyllUt)

		mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())

		wireMock.verify(2, postRequestedFor(urlEqualTo("/loggedin-soknad")))
		assertEquals(1.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE)
		)
	}

	@Test
	fun `gives up after the initial attempt and three retries on 503`() {
		wireMock.stubFor(post(urlEqualTo("/loggedin-soknad")).willReturn(aResponse().withStatus(503)))
		val soknad = soknad(VisningsType.fyllUt)

		val exception = assertThrows<ExternalIntegrationException> {
			mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())
		}

		wireMock.verify(4, postRequestedFor(urlEqualTo("/loggedin-soknad")))
		assertEquals(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		assertEquals(3.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_5XX)
		)
	}

	@Test
	fun `does not retry on 400 and classifies it as client_error`() {
		wireMock.stubFor(post(urlEqualTo("/loggedin-soknad")).willReturn(aResponse().withStatus(400)))
		val soknad = soknad(VisningsType.fyllUt)

		val exception = assertThrows<ExternalIntegrationException> {
			mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())
		}

		wireMock.verify(1, postRequestedFor(urlEqualTo("/loggedin-soknad")))
		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_4XX, exception.failureType)
		assertEquals(400, exception.httpStatus)
		assertEquals(0.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_4XX))
	}

	@Test
	fun `passes token failures through without retrying or counting against soknadsmottaker`() {
		every { accessTokenProvider.getMachineToken(any()) } throws TokenServiceUnavailableException("Texas svarte 503")
		val soknad = soknad(VisningsType.fyllUt)

		assertThrows<TokenServiceUnavailableException> {
			mottakerAPI.sendInnSoknad(soknad, soknad.vedleggsListe, avsender(), bruker())
		}

		wireMock.verify(0, anyRequestedFor(anyUrl()))
		ExternalFailureType.entries.forEach {
			assertEquals(
				0,
				registry.externalCallCount(ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD, ExternalCallOutcome.FAILURE, it)
			)
		}
	}

	private fun soknad(visningsType: VisningsType) = DokumentSoknadDtoTestBuilder(
		visningsType = visningsType,
		innsendtDato = OffsetDateTime.now(),
	).build()

	private fun avsender() = AvsenderDto(id = "12128012345", idType = AvsenderDto.IdType.FNR)

	private fun bruker() = BrukerDto(id = "12128012345", idType = BrukerDto.IdType.FNR)
}
