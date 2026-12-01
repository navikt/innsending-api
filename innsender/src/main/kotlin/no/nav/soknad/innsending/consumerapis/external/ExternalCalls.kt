package no.nav.soknad.innsending.consumerapis.external

import io.netty.channel.ConnectTimeoutException
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.security.MissingUserTokenException
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.core.codec.DecodingException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.springframework.web.reactive.function.client.WebClientResponseException
import reactor.netty.http.client.PrematureCloseException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.http.HttpTimeoutException
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException

// Felles måling og logging av kall mot eksterne applikasjoner. Se docs/adr/0001-monitorering-av-eksterne-integrasjoner.md
@Component
class ExternalCalls(private val metrics: ExternalCallMetrics) {

	private val logger = LoggerFactory.getLogger(javaClass)

	fun <T> call(app: ExternalApp, operation: String, block: () -> T): T {
		val start = System.nanoTime()
		val result = try {
			block()
		} catch (exception: Exception) {
			throw failed(app, operation, start, exception)
		}
		metrics.observeCall(app, operation, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE, secondsSince(start))
		return result
	}

	suspend fun <T> callSuspend(app: ExternalApp, operation: String, block: suspend () -> T): T {
		val start = System.nanoTime()
		val result = try {
			block()
		} catch (exception: Exception) {
			throw failed(app, operation, start, exception)
		}
		metrics.observeCall(app, operation, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE, secondsSince(start))
		return result
	}

	// Kalles før et nytt forsøk. attempt er forsøket som feilet, og maxAttempts inkluderer det første forsøket
	fun retrying(app: ExternalApp, attempt: Long, maxAttempts: Long, failure: Throwable) {
		val classification = classify(failure)
		metrics.incRetry(app, classification.failureType)
		logger.atWarn()
			.withIntegrationFields(app, null, classification)
			.addKeyValue("attempt", attempt)
			.addKeyValue("max_attempts", maxAttempts)
			.log(
				"Kall til ${app.tag} feilet, prøver på nytt (forsøk $attempt av $maxAttempts): " +
					describe(failure, classification)
			)
	}

	private fun failed(app: ExternalApp, operation: String, start: Long, exception: Exception): Exception {
		// Tokenfeil gjelder Texas og ikke appen vi kaller. De håndteres og logges av tokenklientene
		if (exception is ExternalIntegrationException || exception is CancellationException ||
			exception is TokenServiceUnavailableException || exception is MissingUserTokenException
		) return exception

		val classification = classify(exception)
		metrics.observeCall(app, operation, classification.outcome, classification.failureType, secondsSince(start))

		val event = if (classification.outcome == ExternalCallOutcome.FAILURE) logger.atError() else logger.atWarn()
		event
			.withIntegrationFields(app, operation, classification)
			.log("Kall til ${app.tag} feilet: $operation. ${describe(exception, classification)}")

		// Feilsvar fra HTTP-klientene inneholder svaret fra appen vi kaller, som kan ha personopplysninger
		val cause = if (classification.httpStatus == null) exception else null
		return ExternalIntegrationException(
			app, operation, classification.outcome, classification.failureType, classification.httpStatus, cause
		)
	}

	private fun LoggingEventBuilder.withIntegrationFields(
		app: ExternalApp,
		operation: String?,
		classification: Classification,
	): LoggingEventBuilder = this
		.addKeyValue("error_category", "external_integration")
		.addKeyValue("external_app", app.tag)
		.apply { if (operation != null) addKeyValue("external_operation", operation) }
		.addKeyValue("failure_type", classification.failureType.tag)
		.apply { classification.httpStatus?.let { addKeyValue("http_status", it) } }

	// Meldinger fra ukjente feil, for eksempel Jackson-feil, kan inneholde verdier fra svaret. Da logger vi bare typene
	private fun describe(exception: Throwable, classification: Classification): String = when {
		classification.httpStatus != null -> "Status ${classification.httpStatus}"
		exception is ExternalGraphQLErrorException -> exception.message.orEmpty()
		classification.failureType == ExternalFailureType.UNKNOWN ->
			exception.causeChain().joinToString(" <- ") { it.javaClass.simpleName }

		else -> exception.causeChain().last().let { "${it.javaClass.simpleName}: ${it.message ?: "ingen melding"}" }
	}

	private fun secondsSince(start: Long): Double = (System.nanoTime() - start) / 1_000_000_000.0

	internal data class Classification(
		val outcome: ExternalCallOutcome,
		val failureType: ExternalFailureType,
		val httpStatus: Int? = null,
	)

	internal companion object {
		// Svar som betyr at forespørselen var gyldig, men at appen ikke har data for den
		private val expectedClientErrors = setOf(400, 404, 409, 422)
		private val expectedGraphQLErrorCodes = setOf("not_found", "bad_request")

		fun classify(exception: Throwable): Classification {
			if (exception is ExternalGraphQLErrorException) {
				val expected = exception.codes.isNotEmpty() && exception.codes.all { it in expectedGraphQLErrorCodes }
				val outcome = if (expected) ExternalCallOutcome.CLIENT_ERROR else ExternalCallOutcome.FAILURE
				return Classification(outcome, ExternalFailureType.GRAPHQL_ERROR)
			}

			val status = when (exception) {
				is RestClientResponseException -> exception.statusCode.value()
				is WebClientResponseException -> exception.statusCode.value()
				else -> null
			}
			if (status != null) {
				return when (status) {
					in expectedClientErrors -> Classification(ExternalCallOutcome.CLIENT_ERROR, ExternalFailureType.HTTP_4XX, status)
					in 400..499 -> Classification(ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_4XX, status)
					in 500..599 -> Classification(ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_5XX, status)
					else -> Classification(ExternalCallOutcome.FAILURE, ExternalFailureType.UNKNOWN, status)
				}
			}

			val chain = exception.causeChain()
			val failureType = when {
				// Brudd mens svaret leses kan komme innpakket i en avkodingsfeil
				chain.any { it is PrematureCloseException } -> ExternalFailureType.CONNECTION
				// Jackson 2-feil arver fra IOException, men er ugyldige svar og ikke nettverksfeil
				chain.any { it.isDecodingFailure() } -> ExternalFailureType.UNKNOWN
				chain.any { it.isTimeout() } -> ExternalFailureType.TIMEOUT
				chain.any { it is IOException || it is ResourceAccessException || it is WebClientRequestException } ->
					ExternalFailureType.CONNECTION

				else -> ExternalFailureType.UNKNOWN
			}
			return Classification(ExternalCallOutcome.FAILURE, failureType)
		}

		private fun Throwable.isDecodingFailure() =
			this is HttpMessageNotReadableException || this is DecodingException ||
				javaClass.name.startsWith("com.fasterxml.jackson.") || javaClass.name.startsWith("tools.jackson.")

		private fun Throwable.isTimeout() =
			this is SocketTimeoutException || this is HttpTimeoutException || this is TimeoutException ||
				this is ConnectTimeoutException || this is io.netty.handler.timeout.TimeoutException

		private fun Throwable.causeChain(): List<Throwable> =
			generateSequence(this) { current -> current.cause?.takeIf { it !== current } }.take(10).toList()
	}
}
