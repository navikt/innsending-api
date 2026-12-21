package no.nav.soknad.innsending.consumerapis.external

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.expediagroup.graphql.client.spring.GraphQLWebClient
import com.expediagroup.graphql.client.types.GraphQLClientError
import com.expediagroup.graphql.client.types.GraphQLClientRequest
import com.expediagroup.graphql.client.types.GraphQLClientResponse
import com.fasterxml.jackson.databind.exc.InvalidFormatException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.prometheus.metrics.model.registry.PrometheusRegistry
import kotlinx.coroutines.runBlocking
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.ResourceAccessException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Duration

class ExternalCallsTest {

	private val registry = PrometheusRegistry()
	private val externalCalls = ExternalCalls(ExternalCallMetrics(registry))
	private val logger = LoggerFactory.getLogger(ExternalCalls::class.java) as Logger
	private val appender = ListAppender<ILoggingEvent>()

	@BeforeEach
	fun attachAppender() {
		appender.start()
		logger.addAppender(appender)
	}

	@AfterEach
	fun detachAppender() {
		logger.detachAppender(appender)
	}

	@Test
	fun `a successful call is counted and not logged`() {
		val result = externalCalls.call(ExternalOperation.ARENA_HENT_MAALGRUPPER) { "svar" }

		assertEquals("svar", result)
		assertEquals(1, registry.externalCallCount(ExternalOperation.ARENA_HENT_MAALGRUPPER, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE))
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `a connection reset is logged once as error with the integration fields`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.ARENA_HENT_MAALGRUPPER) {
				throw ResourceAccessException("I/O error on GET request", SocketException("Connection reset"))
			}
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.CONNECTION, exception.failureType)
		assertEquals(1, registry.externalCallCount(ExternalOperation.ARENA_HENT_MAALGRUPPER, ExternalCallOutcome.FAILURE, ExternalFailureType.CONNECTION))

		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertEquals(
			mapOf(
				"error_category" to "external_integration",
				"external_app" to "arena-api",
				"external_operation" to "hent-maalgrupper",
				"failure_type" to "connection",
			),
			event.fields()
		)
	}

	@Test
	fun `a timeout is classified as timeout`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) {
				throw ResourceAccessException("I/O error on POST request", SocketTimeoutException("Read timed out"))
			}
		}

		assertEquals(ExternalFailureType.TIMEOUT, exception.failureType)
	}

	@Test
	fun `a 503 is logged as error without the response body`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.ARENA_HENT_AKTIVITETER) {
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY,
					"hemmelig innhold".toByteArray(), StandardCharsets.UTF_8
				)
			}
		}

		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		assertNull(exception.cause)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertEquals(503, event.fields()["http_status"])
		assertFalse(event.formattedMessage.contains("hemmelig innhold"))
		assertNull(event.throwableProxy)
	}

	@Test
	fun `an unknown failure is logged with exception types only`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_PERSON) {
				throw IllegalStateException("Kunne ikke lese verdien hemmelig innhold")
			}
		}

		assertEquals(ExternalFailureType.UNKNOWN, exception.failureType)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertFalse(event.formattedMessage.contains("hemmelig innhold"))
		assertNull(event.throwableProxy)
	}

	@Test
	fun `a decoding failure is not treated as a network failure and its message is not logged`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_PERSON) {
				throw InvalidFormatException(null, "Cannot deserialize value from String \"hemmelig innhold\"", "hemmelig innhold", Int::class.java)
			}
		}

		assertEquals(ExternalFailureType.UNKNOWN, exception.failureType)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertFalse(event.formattedMessage.contains("hemmelig innhold"))
		assertNull(event.throwableProxy)
	}

	@Test
	fun `a GraphQL server error is a failed call`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) {
				throw ExternalGraphQLErrorException(codes = listOf("server_error"), dataMissing = true)
			}
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.GRAPHQL_ERROR, exception.failureType)
		assertEquals(1, registry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.FAILURE, ExternalFailureType.GRAPHQL_ERROR))
		assertEquals(Level.ERROR, appender.list.single().level)
	}

	@Test
	fun `GraphQL error codes outside the expected format are not logged`() {
		assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) {
				throw ExternalGraphQLErrorException(codes = listOf("server_error", "Hemmelig Innhold 123"), dataMissing = true)
			}
		}

		val message = appender.list.single().formattedMessage
		assertTrue(message.contains("server_error"))
		assertTrue(message.contains("annen"))
		assertFalse(message.contains("Hemmelig"))
	}

	@Test
	fun `a GraphQL not_found is an expected client error`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) {
				throw ExternalGraphQLErrorException(codes = listOf("not_found"), dataMissing = true)
			}
		}

		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(Level.WARN, appender.list.single().level)
	}

	@Test
	fun `an expected client error is logged as warning and not counted as failure`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.ARENA_HENT_MAALGRUPPER) {
				throw HttpClientErrorException.create(
					org.springframework.http.HttpStatus.BAD_REQUEST, "Bad Request", HttpHeaders.EMPTY,
					"hemmelig innhold".toByteArray(), StandardCharsets.UTF_8
				)
			}
		}

		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(1, registry.externalCallCount(ExternalOperation.ARENA_HENT_MAALGRUPPER, ExternalCallOutcome.CLIENT_ERROR, ExternalFailureType.HTTP_4XX))
		assertEquals(0, registry.externalCallCount(ExternalOperation.ARENA_HENT_MAALGRUPPER, ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_4XX))
		assertEquals(Level.WARN, appender.list.single().level)
	}

	@Test
	fun `a token failure is passed on unchanged and not counted against the external app`() {
		val tokenFailure = TokenServiceUnavailableException("Texas svarte 503")

		val exception = assertThrows<TokenServiceUnavailableException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) { throw tokenFailure }
		}

		assertSame(tokenFailure, exception)
		ExternalFailureType.entries.forEach {
			assertEquals(0, registry.externalCallCount(ExternalOperation.PDL_HENT_IDENTER, ExternalCallOutcome.FAILURE, it))
		}
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `a failure after retries logs the total number of attempts and classifies the underlying failure`() {
		val underlying = ResourceAccessException("I/O error on POST request", SocketException("Connection reset"))

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.PDL_HENT_IDENTER) {
				throw ExternalRetriesExhaustedException(retries = 3, cause = underlying)
			}
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.CONNECTION, exception.failureType)
		assertSame(underlying, exception.cause)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertTrue(event.formattedMessage.contains("etter 4 forsøk"))
		assertEquals(
			mapOf(
				"error_category" to "external_integration",
				"external_app" to "pdl-api",
				"external_operation" to "hent-identer",
				"failure_type" to "connection",
				"attempts" to 4L,
			),
			event.fields()
		)
	}

	@Test
	fun `a retry is logged as warning and counted`() {
		externalCalls.retrying(ExternalApp.PDL, SocketException("Connection reset by peer"))

		assertEquals(1.0, registry.externalRetryCount(ExternalApp.PDL, ExternalFailureType.CONNECTION))
		val event = appender.list.single()
		assertEquals(Level.WARN, event.level)
		assertEquals(
			mapOf(
				"error_category" to "external_integration",
				"external_app" to "pdl-api",
				"failure_type" to "connection",
			),
			event.fields()
		)
	}

	@Test
	fun `callWithRetry retries once on 503 and succeeds on the second attempt`() {
		var attempts = 0

		val result = externalCalls.callWithRetry(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, wait = Duration.ZERO) {
			attempts++
			if (attempts == 1) {
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY,
					ByteArray(0), StandardCharsets.UTF_8
				)
			}
			"12345678901"
		}

		assertEquals("12345678901", result)
		assertEquals(2, attempts)
		assertEquals(1.0, registry.externalRetryCount(ExternalApp.KONTOREGISTER, ExternalFailureType.HTTP_5XX))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE)
		)
		assertEquals(1, appender.list.count { it.level == Level.WARN })
		assertEquals(0, appender.list.count { it.level == Level.ERROR })
	}

	@Test
	fun `callWithRetry retries once on connection error and logs two attempts when both fail`() {
		var attempts = 0

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.callWithRetry(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, wait = Duration.ZERO) {
				attempts++
				throw ResourceAccessException("I/O error", SocketException("Connection reset"))
			}
		}

		assertEquals(2, attempts)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.CONNECTION, exception.failureType)
		assertEquals(1.0, registry.externalRetryCount(ExternalApp.KONTOREGISTER, ExternalFailureType.CONNECTION))
		assertEquals(
			1,
			registry.externalCallCount(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, ExternalCallOutcome.FAILURE, ExternalFailureType.CONNECTION)
		)
		assertEquals(1, appender.list.count { it.level == Level.WARN })
		val errorEvent = appender.list.single { it.level == Level.ERROR }
		assertEquals(2L, errorEvent.fields()["attempts"])
	}

	@Test
	fun `callWithRetry does not retry non-transient HTTP errors`() {
		var attempts = 0

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.callWithRetry(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, wait = Duration.ZERO) {
				attempts++
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY,
					ByteArray(0), StandardCharsets.UTF_8
				)
			}
		}

		assertEquals(1, attempts)
		assertEquals(500, exception.httpStatus)
		assertEquals(0.0, registry.externalRetryCount(ExternalApp.KONTOREGISTER, ExternalFailureType.HTTP_5XX))
		assertEquals(0, appender.list.count { it.level == Level.WARN })
		val errorEvent = appender.list.single { it.level == Level.ERROR }
		assertNull(errorEvent.fields()["attempts"])
	}

	@Test
	fun `callWithRetry passes token failures through without retrying`() {
		var attempts = 0
		val tokenFailure = TokenServiceUnavailableException("Texas svarte 503")

		val exception = assertThrows<TokenServiceUnavailableException> {
			externalCalls.callWithRetry(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO, wait = Duration.ZERO) {
				attempts++
				throw tokenFailure
			}
		}

		assertEquals(1, attempts)
		assertSame(tokenFailure, exception)
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `callWithRetry applies configured retries and backoff multiplier`() {
		var attempts = 0
		val startNs = System.nanoTime()

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.callWithRetry(
				operation = ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD,
				retries = 2,
				wait = Duration.ofMillis(25),
				multiplier = 3.0,
			) {
				attempts++
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY,
					ByteArray(0), StandardCharsets.UTF_8
				)
			}
		}

		val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
		assertEquals(3, attempts)
		assertTrue(elapsedMs >= 90, "Expected backoff waits of 25 ms + 75 ms, got $elapsedMs ms")
		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(2.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
		val errorEvent = appender.list.single { it.level == Level.ERROR }
		assertEquals(3L, errorEvent.fields()["attempts"])
		assertEquals(2, appender.list.count { it.level == Level.WARN })
	}

	@Test
	fun `callWithRetry retries HTTP 500 when configured in retryableStatuses`() {
		var attempts = 0

		val result = externalCalls.callWithRetry(
			operation = ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD,
			wait = Duration.ZERO,
			retryableStatuses = setOf(500, 502, 503, 504),
		) {
			attempts++
			if (attempts == 1) {
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", HttpHeaders.EMPTY,
					ByteArray(0), StandardCharsets.UTF_8
				)
			}
			"ok"
		}

		assertEquals("ok", result)
		assertEquals(2, attempts)
		assertEquals(1.0, registry.externalRetryCount(ExternalApp.SOKNADSMOTTAKER, ExternalFailureType.HTTP_5XX))
	}

	@Test
	fun `callWithRetry rejects a multiplier below one`() {
		assertThrows<IllegalArgumentException> {
			externalCalls.callWithRetry(
				operation = ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD,
				multiplier = 0.5,
			) { "ok" }
		}
	}

	@Test
	fun `callGraphQL returns data and counts success when response has no errors`() = runBlocking {
		val client = mockk<GraphQLWebClient>()
		val request = mockk<GraphQLClientRequest<String>>()
		val response = mockk<GraphQLClientResponse<String>> {
			every { data } returns "ok"
			every { errors } returns null
		}
		coEvery { client.execute(request) } returns response

		val result = externalCalls.callGraphQL(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, client, request)

		assertEquals("ok", result)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `callGraphQL fails on GraphQL errors even when data is present and logs only sanitized codes`() = runBlocking {
		val client = mockk<GraphQLWebClient>()
		val request = mockk<GraphQLClientRequest<String>>()
		val error = mockk<GraphQLClientError> {
			every { extensions } returns mapOf("code" to "server_error")
			every { message } returns "hemmelig feilmelding"
		}
		val response = mockk<GraphQLClientResponse<String>> {
			every { data } returns "partial"
			every { errors } returns listOf(error)
		}
		coEvery { client.execute(request) } returns response

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.callGraphQL(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, client, request)
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.GRAPHQL_ERROR, exception.failureType)
		val cause = exception.cause as ExternalGraphQLErrorException
		assertEquals(listOf("server_error"), cause.codes)
		assertFalse(cause.dataMissing)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertTrue(event.formattedMessage.contains("server_error"))
		assertFalse(event.formattedMessage.contains("hemmelig feilmelding"))
	}

	@Test
	fun `callGraphQL fails when response data is missing without errors`() = runBlocking {
		val client = mockk<GraphQLWebClient>()
		val request = mockk<GraphQLClientRequest<String>>()
		val response = mockk<GraphQLClientResponse<String>> {
			every { data } returns null
			every { errors } returns emptyList()
		}
		coEvery { client.execute(request) } returns response

		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.callGraphQL(ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT, client, request)
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.GRAPHQL_ERROR, exception.failureType)
		assertTrue((exception.cause as ExternalGraphQLErrorException).dataMissing)
		assertEquals(Level.ERROR, appender.list.single().level)
	}

	@Test
	fun `extraFailureFields attaches custom fields without overwriting http_status from an HTTP error`() {
		assertThrows<ExternalIntegrationException> {
			externalCalls.call(
				operation = ExternalOperation.TEXAS_TOKEN,
				extraFailureFields = { mapOf("identity_provider" to "entra_id", "http_status" to 200) },
			) {
				throw HttpServerErrorException.create(
					org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY,
					ByteArray(0), StandardCharsets.UTF_8
				)
			}
		}

		val fields = appender.list.single().fields()
		assertEquals("entra_id", fields["identity_provider"])
		assertEquals(503, fields["http_status"])
	}

	@Test
	fun `Texas failures never log raw exception messages or retain cause even on connection errors`() {
		val exception = assertThrows<ExternalIntegrationException> {
			externalCalls.call(ExternalOperation.TEXAS_TOKEN) {
				throw ResourceAccessException("I/O error", SocketException("hemmelig-token-i-melding"))
			}
		}

		assertEquals(ExternalFailureType.CONNECTION, exception.failureType)
		assertNull(exception.cause)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertFalse(event.formattedMessage.contains("hemmelig-token-i-melding"))
		assertNull(event.throwableProxy)
	}

	private fun ILoggingEvent.fields(): Map<String, Any?> = keyValuePairs.orEmpty().associate { it.key to it.value }
}
