package no.nav.soknad.innsending.config

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.prometheus.metrics.model.registry.PrometheusRegistry
import kotlinx.coroutines.runBlocking
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.external.externalCallCount
import no.nav.soknad.innsending.consumerapis.saf.SafSelvbetjeningApi
import no.nav.soknad.innsending.consumerapis.token.AccessTokenProvider
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.safselvbetjening.generated.HentDokumentOversikt
import no.nav.soknad.innsending.security.UserTokenSource
import no.nav.soknad.innsending.security.MissingUserTokenException
import no.nav.soknad.innsending.service.SafService
import no.nav.soknad.innsending.util.Constants
import net.logstash.logback.encoder.LogstashEncoder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.buffer.DataBufferLimitException
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import org.springframework.util.unit.DataSize
import org.springframework.web.reactive.function.client.WebClientResponseException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SafSelvbetjeningClientConfigTest {

	private val server = WireMockServer(wireMockConfig().dynamicPort())
	private val target = "dev-fss:teamdokumenthandtering:safselvbetjening"
	private val userToken = "synthetic-user-token"
	private val accessTokenProvider = mockk<AccessTokenProvider>()
	private val userTokenSource = mockk<UserTokenSource>()
	private lateinit var registry: PrometheusRegistry
	private lateinit var externalCalls: ExternalCalls
	private val logger = LoggerFactory.getLogger(SafSelvbetjeningClientConfig::class.java) as Logger
	private val responseLogs = CopyOnWriteArrayList<ILoggingEvent>()
	private val logged = CountDownLatch(1)
	private val appender = object : AppenderBase<ILoggingEvent>() {
		override fun append(event: ILoggingEvent) {
			if (event.message.startsWith("SAF response body")) {
				responseLogs.add(event)
				logged.countDown()
			}
		}
	}

	@BeforeEach
	fun setup() {
		registry = PrometheusRegistry()
		externalCalls = ExternalCalls(ExternalCallMetrics(registry))
		every { userTokenSource.getUserToken() } returns userToken
		every { accessTokenProvider.exchangeUserToken(target, userToken) } returns "synthetic-token"
		server.start()
		appender.start()
		logger.addAppender(appender)
	}

	@AfterEach
	fun tearDown() {
		logger.detachAppender(appender)
		appender.stop()
		server.stop()
	}

	@Test
	fun `reads an archive response larger than the default 256 KiB limit`() {
		val body = archiveResponse(3000)
		assertTrue(body.toByteArray(Charsets.UTF_8).size > 256 * 1024)
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(body)))

		val response = execute()

		assertEquals(3000, response.data?.dokumentoversiktSelvbetjening?.journalposter?.size)
		assertResponseSizeLogged(body)
		server.verify(1, postRequestedFor(urlEqualTo("/graphql")))
	}

	@Test
	fun `counts UTF-8 response bytes without relying on Content-Length`() {
		val body = archiveResponse(10)
		assertTrue(body.toByteArray(Charsets.UTF_8).size > body.length)
		server.stubFor(
			post(urlEqualTo("/graphql"))
				.willReturn(okJson(body).withChunkedDribbleDelay(4, 40))
		)

		val response = execute()

		assertEquals(10, response.data?.dokumentoversiktSelvbetjening?.journalposter?.size)
		assertResponseSizeLogged(body)
	}

	@Test
	fun `keeps the configured buffer limit and marks an interrupted body as incomplete`() {
		val body = archiveResponse(3000)
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(body).withChunkedDribbleDelay(16, 160)))
		val config = RestConfig().apply { safMaxInMemorySize = DataSize.ofKilobytes(64) }

		val exception = assertThrows(WebClientResponseException::class.java) { execute(config) }

		assertTrue(generateSequence<Throwable>(exception) { it.cause }.any { it is DataBufferLimitException })
		assertTrue(logged.await(5, TimeUnit.SECONDS), "Expected a partial response-size log")
		assertEquals(1, responseLogs.size)
		val fields = responseLogs.first().keyValuePairs.associate { it.key to it.value }
		val receivedBytes = fields["saf_response_bytes_received"] as Long
		assertTrue(receivedBytes > config.safMaxInMemorySize.toBytes())
		assertTrue(receivedBytes < body.toByteArray(Charsets.UTF_8).size)
		assertEquals("cancel", fields["saf_response_body_terminal_signal"])
	}

	@Test
	fun `logs the size of an HTTP error response without logging its contents`() {
		val body = """{"error":"synthetic upstream failure"}"""
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(503).withBody(body)))

		val exception = assertThrows(WebClientResponseException::class.java) { execute() }

		assertEquals(503, exception.statusCode.value())
		assertResponseSizeLogged(body)
	}

	@Test
	fun `exchanges the citizen's TokenX token for the SAF selvbetjening target and sends the result as bearer`() {
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(archiveResponse(1))))

		execute()

		verify(exactly = 1) { accessTokenProvider.exchangeUserToken(target, userToken) }
		server.verify(
			1,
			postRequestedFor(urlEqualTo("/graphql"))
				.withHeader("Authorization", equalTo("Bearer synthetic-token"))
				.withHeader(Constants.NAV_CONSUMER_ID, equalTo("innsending-api"))
		)
	}

	@Test
	fun `a Texas failure stops the call to SAF and the citizen gets an empty list`() {
		every { accessTokenProvider.exchangeUserToken(any(), any()) } throws TokenServiceUnavailableException("Texas svarte 503")

		val exception = assertThrows(TokenServiceUnavailableException::class.java) { safSelvbetjeningApi().hentBrukersSakerIArkivet("synthetic-identity") }

		assertTokenNotInMessages(exception)
		ExternalFailureType.entries.forEach {
			assertEquals(
				0,
				registry.externalCallCount(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, ExternalCallOutcome.FAILURE, it)
			)
		}
		assertEquals(emptyList<Any>(), SafService(safSelvbetjeningApi(), mockk()).hentInnsendteSoknader("synthetic-identity"))
		server.verify(0, anyRequestedFor(anyUrl()))
	}

	@Test
	fun `a request without a TokenX token is not exchanged and does not reach SAF`() {
		every { userTokenSource.getUserToken() } returns null

		val exception = assertThrows(MissingUserTokenException::class.java) { safSelvbetjeningApi().hentBrukersSakerIArkivet("synthetic-identity") }

		assertTokenNotInMessages(exception)
		ExternalFailureType.entries.forEach {
			assertEquals(
				0,
				registry.externalCallCount(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, ExternalCallOutcome.FAILURE, it)
			)
		}
		assertEquals(emptyList<Any>(), SafService(safSelvbetjeningApi(), mockk()).hentInnsendteSoknader("synthetic-identity"))
		verify(exactly = 0) { accessTokenProvider.exchangeUserToken(any(), any()) }
		server.verify(0, anyRequestedFor(anyUrl()))
	}

	@Test
	fun `returns an empty list and records success when SAF has no journalposter`() {
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(okJson(archiveResponse(0))))

		val result = safSelvbetjeningApi().hentBrukersSakerIArkivet("synthetic-identity")

		assertEquals(emptyList<Any>(), result)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
	}

	@Test
	fun `throws ExternalIntegrationException without retrying on 503`() {
		server.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(503)))

		val exception = assertThrows(ExternalIntegrationException::class.java) {
			safSelvbetjeningApi().hentBrukersSakerIArkivet("synthetic-identity")
		}

		assertEquals(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.HTTP_5XX,
			)
		)
		server.verify(1, postRequestedFor(urlEqualTo("/graphql")))
	}

	@Test
	fun `times out and classifies as timeout without retrying when SAF responds too slowly`() {
		server.stubFor(
			post(urlEqualTo("/graphql"))
				.willReturn(okJson(archiveResponse(1)).withFixedDelay(500))
		)
		val api = safSelvbetjeningApi(readTimeout = Duration.ofMillis(150))

		val exception = assertThrows(ExternalIntegrationException::class.java) {
			api.hentBrukersSakerIArkivet("synthetic-identity")
		}

		assertEquals(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.TIMEOUT, exception.failureType)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.TIMEOUT,
			)
		)
		server.verify(1, postRequestedFor(urlEqualTo("/graphql")))
	}

	@ParameterizedTest
	@ValueSource(longs = [-1, 0, 2147483648])
	fun `rejects unlimited or overflowing buffer sizes`(bytes: Long) {
		val config = RestConfig().apply { safMaxInMemorySize = DataSize.ofBytes(bytes) }

		assertThrows(IllegalArgumentException::class.java) { createClientConfig(config).graphQLClient() }
	}

	@Test
	fun `binds the SAF size override through application yaml`() {
		val environment = StandardEnvironment().apply {
			propertySources.addFirst(MapPropertySource("test", mapOf("SAF_MAX_IN_MEMORY_SIZE" to "2MB")))
			propertySources.addLast(YamlPropertySourceLoader().load("application", ClassPathResource("application.yml")).first())
		}

		val config = Binder.get(environment).bind("restconfig", RestConfig::class.java).get()

		assertEquals(DataSize.ofMegabytes(2), config.safMaxInMemorySize)
	}

	private fun assertTokenNotInMessages(exception: Throwable) {
		generateSequence(exception) { it.cause }.forEach {
			assertFalse(it.message.orEmpty().contains(userToken))
			assertFalse(it.message.orEmpty().contains("synthetic-token"))
		}
	}

	private fun safSelvbetjeningApi(readTimeout: Duration? = null): SafSelvbetjeningApi {
		val clientConfig = createClientConfig(RestConfig())
		val client = if (readTimeout != null) clientConfig.graphQLClient(readTimeout = readTimeout) else clientConfig.graphQLClient()
		return SafSelvbetjeningApi(client, externalCalls)
	}

	private fun assertResponseSizeLogged(body: String) {
		assertTrue(logged.await(5, TimeUnit.SECONDS), "Expected a response-size log")
		assertEquals(1, responseLogs.size)
		assertEquals("SAF response body received", responseLogs.single().formattedMessage)
		val fields = responseLogs.single().keyValuePairs.associate { it.key to it.value }
		assertEquals(body.toByteArray(Charsets.UTF_8).size.toLong(), fields["saf_response_bytes_received"])
		assertEquals("onComplete", fields["saf_response_body_terminal_signal"])
		val encoder = LogstashEncoder().apply {
			context = logger.loggerContext
			start()
		}
		try {
			val json = String(encoder.encode(responseLogs.single()), Charsets.UTF_8)
			val event = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper().readTree(json)
			assertEquals(body.toByteArray(Charsets.UTF_8).size.toLong(), event["saf_response_bytes_received"].asLong())
			assertEquals("onComplete", event["saf_response_body_terminal_signal"].asText())
			assertFalse(json.contains("synthetic-identity"))
			assertFalse(json.contains("synthetic-token"))
			assertFalse(json.contains(userToken))
			assertFalse(json.contains("Syntetisk"))
			assertFalse(json.contains("synthetic upstream failure"))
		} finally {
			encoder.stop()
		}
	}

	private fun execute(restConfig: RestConfig = RestConfig()) = runBlocking {
		createClientConfig(restConfig).graphQLClient().execute(HentDokumentOversikt(HentDokumentOversikt.Variables("synthetic-identity")))
	}

	private fun createClientConfig(restConfig: RestConfig): SafSelvbetjeningClientConfig {
		restConfig.safselvbetjeningUrl = server.baseUrl()
		return SafSelvbetjeningClientConfig(restConfig, accessTokenProvider, userTokenSource, target, "innsending-api")
	}

	private fun archiveResponse(count: Int): String {
		val posts = (1..count).joinToString(",") {
			"""{"journalpostId":"$it","journalposttype":"I","relevanteDatoer":[],"tittel":"Syntetisk æøå ${"arkivmetadata ".repeat(8)}"}"""
		}
		return """{"data":{"dokumentoversiktSelvbetjening":{"journalposter":[$posts]}}}"""
	}
}
