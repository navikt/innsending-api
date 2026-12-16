package no.nav.soknad.innsending.config

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.http.Fault
import com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import io.mockk.verify
import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.consumerapis.external.ExternalApp
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.external.externalCallCount
import no.nav.soknad.innsending.consumerapis.external.externalRetryCount
import no.nav.soknad.innsending.consumerapis.pdl.PdlAPI
import no.nav.soknad.innsending.consumerapis.token.AccessTokenProvider
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.security.UserTokenSource
import no.nav.soknad.innsending.util.Constants.HEADER_BEHANDLINGSNUMMER
import no.nav.soknad.innsending.util.Constants.PDL_BEHANDLINGSNUMMER
import no.nav.soknad.innsending.pdl.generated.HentIdenter
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory

class PdlClientConfigTest {

	private val wireMockServer = WireMockServer(wireMockConfig().dynamicPort())

	@AfterEach
	fun tearDown() {
		wireMockServer.stop()
	}

	@Test
	fun `retries when PDL resets the connection`() {
		wireMockServer.start()
		wireMockServer.stubFor(
			post(urlEqualTo("/graphql"))
				.inScenario("connection reset")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("connection restored")
				.willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
		)
		wireMockServer.stubFor(
			post(urlEqualTo("/graphql"))
				.inScenario("connection reset")
				.whenScenarioStateIs("connection restored")
				.willReturn(
					okJson(
						"""
						{
						  "data": {
						    "hentIdenter": {
						      "identer": [
						        {
						          "ident": "12345678901",
						          "gruppe": "FOLKEREGISTERIDENT",
						          "historisk": false
						        }
						      ]
						    }
						  }
						}
						""".trimIndent()
					)
				)
		)

		val response = runBlocking {
			createClientConfig().graphQLClient().execute(HentIdenter(HentIdenter.Variables("12345678901")))
		}

		assertEquals("12345678901", response.data?.hentIdenter?.identer?.single()?.ident)
		wireMockServer.verify(2, postRequestedFor(urlEqualTo("/graphql")))
	}

	@Test
	fun `falls back to the authenticated identity after transport retries are exhausted`() {
		wireMockServer.start()
		wireMockServer.stubFor(
			post(urlEqualTo("/graphql"))
				.willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
		)
		val pdlApi = PdlAPI(createClientConfig().graphQLClient(), externalCalls)
		val logger = LoggerFactory.getLogger(ExternalCalls::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)

		val idents = try {
			pdlApi.hentPersonIdents("12345678901")
		} finally {
			logger.detachAppender(appender)
		}

		assertEquals(listOf("12345678901"), idents.map { it.ident })
		wireMockServer.verify(4, postRequestedFor(urlEqualTo("/graphql")))
		assertEquals(3.0, prometheusRegistry.externalRetryCount(ExternalApp.PDL, ExternalFailureType.CONNECTION))
		assertEquals(
			1,
			prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.FAILURE, ExternalFailureType.CONNECTION)
		)
		assertEquals(3, appender.list.count { it.level == Level.WARN })
		val errorEvent = appender.list.single { it.level == Level.ERROR }
		assertEquals(4L, errorEvent.keyValuePairs.orEmpty().associate { it.key to it.value }["attempts"])
	}

	@Test
	fun `a 503 from PDL is recorded as a failed call without retries`() {
		wireMockServer.start()
		wireMockServer.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(503)))

		val exception = assertThrows<ExternalIntegrationException> {
			runBlocking { PdlAPI(createClientConfig().graphQLClient(), externalCalls).getPrefillPersonInfo("12345678901") }
		}

		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		wireMockServer.verify(1, postRequestedFor(urlEqualTo("/graphql")))
		assertEquals(
			1,
			prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_PREFILL_DATA, ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_5XX)
		)
	}

	@Test
	fun `a GraphQL error from PDL is counted as a failed call and the fallback is unchanged`() {
		wireMockServer.start()
		wireMockServer.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(graphQLErrorResponse("server_error"))))

		val idents = PdlAPI(createClientConfig().graphQLClient(), externalCalls).hentPersonIdents("12345678901")

		assertEquals(listOf("12345678901"), idents.map { it.ident })
		assertEquals(
			1,
			prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.FAILURE, ExternalFailureType.GRAPHQL_ERROR)
		)
		assertEquals(0, prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE))
	}

	@Test
	fun `prefill continues without person data when PDL does not find the person`() {
		wireMockServer.start()
		wireMockServer.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(graphQLErrorResponse("not_found"))))

		val result = runBlocking { PdlAPI(createClientConfig().graphQLClient(), externalCalls).getPrefillPersonInfo("12345678901") }

		assertNull(result)
		assertEquals(
			1,
			prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_PREFILL_DATA, ExternalCallOutcome.CLIENT_ERROR, ExternalFailureType.GRAPHQL_ERROR)
		)
		assertEquals(
			0,
			prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_PREFILL_DATA, ExternalCallOutcome.FAILURE, ExternalFailureType.GRAPHQL_ERROR)
		)
	}

	@Test
	fun `a GraphQL error together with data fails prefill without logging the message from PDL`() {
		wireMockServer.start()
		wireMockServer.stubFor(
			post(urlEqualTo("/graphql")).willReturn(
				okJson("""{"data":{"hentPerson":null},"errors":[{"message":"Syntetisk feilmelding","extensions":{"code":"server_error"}}]}""")
			)
		)
		val logger = LoggerFactory.getLogger(ExternalCalls::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)

		val exception = try {
			assertThrows<ExternalIntegrationException> {
				runBlocking { PdlAPI(createClientConfig().graphQLClient(), externalCalls).getPrefillPersonInfo("12345678901") }
			}
		} finally {
			logger.detachAppender(appender)
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.GRAPHQL_ERROR, exception.failureType)
		val event = appender.list.single()
		assertTrue(event.formattedMessage.contains("server_error"))
		assertFalse(event.formattedMessage.contains("Syntetisk feilmelding"))
	}

	@Test
	fun `exchanges the citizen TokenX token with PDL as target`() {
		wireMockServer.start()
		wireMockServer.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(identerResponse())))

		PdlAPI(createClientConfig().graphQLClient(), externalCalls).hentPersonIdents("12345678901")

		verify(exactly = 1) { accessTokenProvider.exchangeUserToken(pdlTarget, "innbyggerens-tokenx-token") }
		wireMockServer.verify(
			postRequestedFor(urlEqualTo("/graphql"))
				.withHeader("Authorization", equalTo("Bearer pdl-token"))
				.withHeader(HEADER_BEHANDLINGSNUMMER, equalTo(PDL_BEHANDLINGSNUMMER))
		)
	}

	@Test
	fun `a Texas failure stops the call to PDL with the same fallback as before`() {
		wireMockServer.start()
		every { accessTokenProvider.exchangeUserToken(any(), any()) } throws TokenServiceUnavailableException("Texas svarte 503")

		val idents = PdlAPI(createClientConfig().graphQLClient(), externalCalls).hentPersonIdents("12345678901")

		assertEquals(listOf("12345678901"), idents.map { it.ident })
		wireMockServer.verify(0, anyRequestedFor(anyUrl()))
		// Feilen gjelder Texas, så den skal ikke telle som en feil mot PDL
		ExternalFailureType.entries.forEach { failureType ->
			assertEquals(0, prometheusRegistry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.FAILURE, failureType))
		}
	}

	@Test
	fun `without a TokenX token neither Texas nor PDL is called, and the fallback is unchanged`() {
		wireMockServer.start()
		every { userTokenSource.getUserToken() } returns null

		val idents = PdlAPI(createClientConfig().graphQLClient(), externalCalls).hentPersonIdents("12345678901")

		assertEquals(listOf("12345678901"), idents.map { it.ident })
		verify(exactly = 0) { accessTokenProvider.exchangeUserToken(any(), any()) }
		wireMockServer.verify(0, anyRequestedFor(anyUrl()))
	}

	private val pdlTarget = "dev-fss:pdl:pdl-api"
	private val prometheusRegistry = PrometheusRegistry()
	private val externalCalls = ExternalCalls(ExternalCallMetrics(prometheusRegistry))
	private val accessTokenProvider = mockk<AccessTokenProvider> {
		every { exchangeUserToken(pdlTarget, "innbyggerens-tokenx-token") } returns "pdl-token"
	}
	private val userTokenSource = mockk<UserTokenSource> {
		every { getUserToken() } returns "innbyggerens-tokenx-token"
	}

	private fun graphQLErrorResponse(code: String) =
		"""{"data":null,"errors":[{"message":"Syntetisk feilmelding","extensions":{"code":"$code"}}]}"""

	private fun identerResponse() =
		"""{"data":{"hentIdenter":{"identer":[{"ident":"12345678901","gruppe":"FOLKEREGISTERIDENT","historisk":false}]}}}"""

	private fun createClientConfig(): PdlClientConfig {
		val restConfig = RestConfig().apply { pdlUrl = wireMockServer.baseUrl() }
		return PdlClientConfig(restConfig, accessTokenProvider, userTokenSource, pdlTarget, externalCalls)
	}
}
