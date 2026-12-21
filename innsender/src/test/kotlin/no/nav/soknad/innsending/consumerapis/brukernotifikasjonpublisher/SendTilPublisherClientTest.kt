package no.nav.soknad.innsending.consumerapis.brukernotifikasjonpublisher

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
import no.nav.soknad.arkivering.soknadsmottaker.model.AddNotification
import no.nav.soknad.arkivering.soknadsmottaker.model.NotificationInfo
import no.nav.soknad.arkivering.soknadsmottaker.model.SoknadRef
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.OffsetDateTime
import java.util.UUID

class SendTilPublisherClientTest {

	private val wireMock = WireMockServer(wireMockConfig().dynamicPort())
	private val accessTokenProvider = mockk<AccessTokenProvider>()
	private lateinit var registry: PrometheusRegistry
	private lateinit var publisher: SendTilPublisher

	@BeforeEach
	fun setUp() {
		wireMock.start()
		registry = PrometheusRegistry()
		every { accessTokenProvider.getMachineToken(any()) } returns "synthetic-token"
		val restConfig = RestConfig().apply { soknadsMottakerHost = wireMock.baseUrl() }
		val restClient = RestClientOAuthConfig("innsending-api")
			.soknadsmottakerRestClient(restConfig, accessTokenProvider, "api://dev-gcp.team-soknad.soknadsmottaker/.default")
		publisher = SendTilPublisher(restConfig, restClient, ExternalCalls(ExternalCallMetrics(registry)), retryDelayMs = 1)
	}

	@AfterEach
	fun tearDown() {
		wireMock.stop()
	}

	@Test
	fun `gives up after the initial attempt and five retries when creating a notification fails with 503`() {
		wireMock.stubFor(post(urlEqualTo("/notify/new")).willReturn(aResponse().withStatus(503)))

		val exception = assertThrows<ExternalIntegrationException> {
			publisher.opprettBrukernotifikasjon(addNotification())
		}

		wireMock.verify(6, postRequestedFor(urlEqualTo("/notify/new")))
		assertEquals(ExternalOperation.SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		assertEquals(5.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.HTTP_5XX,
			)
		)
	}

	@Test
	fun `retries creating a notification on 500 and succeeds on the second attempt`() {
		wireMock.stubFor(
			post(urlEqualTo("/notify/new"))
				.inScenario("create-retry-success")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("recovered")
				.willReturn(aResponse().withStatus(500))
		)
		wireMock.stubFor(
			post(urlEqualTo("/notify/new"))
				.inScenario("create-retry-success")
				.whenScenarioStateIs("recovered")
				.willReturn(ok())
		)

		publisher.opprettBrukernotifikasjon(addNotification())

		wireMock.verify(2, postRequestedFor(urlEqualTo("/notify/new")))
		assertEquals(1.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
	}

	@Test
	fun `retries closing a notification on 503 and succeeds on the third attempt`() {
		wireMock.stubFor(
			post(urlEqualTo("/notify/done"))
				.inScenario("close-retry-success")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("second-failure")
				.willReturn(aResponse().withStatus(503))
		)
		wireMock.stubFor(
			post(urlEqualTo("/notify/done"))
				.inScenario("close-retry-success")
				.whenScenarioStateIs("second-failure")
				.willSetStateTo("recovered")
				.willReturn(aResponse().withStatus(503))
		)
		wireMock.stubFor(
			post(urlEqualTo("/notify/done"))
				.inScenario("close-retry-success")
				.whenScenarioStateIs("recovered")
				.willReturn(ok())
		)

		publisher.avsluttBrukernotifikasjon(soknadRef())

		wireMock.verify(3, postRequestedFor(urlEqualTo("/notify/done")))
		assertEquals(2.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SOKNADSMOTTAKER_AVSLUTT_BRUKERNOTIFIKASJON,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
	}

	@Test
	fun `does not retry on 400 and classifies it as client_error`() {
		wireMock.stubFor(post(urlEqualTo("/notify/new")).willReturn(aResponse().withStatus(400)))

		val exception = assertThrows<ExternalIntegrationException> {
			publisher.opprettBrukernotifikasjon(addNotification())
		}

		wireMock.verify(1, postRequestedFor(urlEqualTo("/notify/new")))
		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_4XX, exception.failureType)
		assertEquals(400, exception.httpStatus)
		assertEquals(0.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_4XX))
	}

	@Test
	fun `passes token failures through without retrying or counting against soknadsmottaker`() {
		every { accessTokenProvider.getMachineToken(any()) } throws TokenServiceUnavailableException("Texas svarte 503")

		assertThrows<TokenServiceUnavailableException> {
			publisher.avsluttBrukernotifikasjon(soknadRef())
		}

		wireMock.verify(0, anyRequestedFor(anyUrl()))
		ExternalFailureType.entries.forEach {
			assertEquals(
				0,
				registry.externalCallCount(
					ExternalOperation.SOKNADSMOTTAKER_AVSLUTT_BRUKERNOTIFIKASJON,
					ExternalCallOutcome.FAILURE,
					it,
				)
			)
		}
	}

	private fun soknadRef(): SoknadRef {
		val id = UUID.randomUUID().toString()
		return SoknadRef(
			innsendingId = id,
			erEttersendelse = false,
			groupId = id,
			personId = "12128012345",
			tidpunktEndret = OffsetDateTime.now(),
		)
	}

	private fun addNotification() = AddNotification(
		soknadRef = soknadRef(),
		brukernotifikasjonInfo = NotificationInfo(
			notifikasjonsTittel = "Søknad",
			lenke = "https://sendinn.example/sendinn",
			antallAktiveDager = 14,
			eksternVarsling = emptyList(),
		),
	)
}
