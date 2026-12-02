package no.nav.soknad.innsending.consumerapis.external

import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.utils.causeChain
import no.nav.soknad.innsending.security.MissingUserTokenException
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

// Se docs/adr/0001-monitorering-av-eksterne-integrasjoner.md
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

	// attempt er forsøket som feilet. maxAttempts inkluderer det første forsøket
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
		// Tokenfeil gjelder Texas og ikke appen vi kaller. Tokenklientene logger dem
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
		classification: ExternalFailureClassification,
	): LoggingEventBuilder = this
		.addKeyValue("error_category", "external_integration")
		.addKeyValue("external_app", app.tag)
		.apply { if (operation != null) addKeyValue("external_operation", operation) }
		.addKeyValue("failure_type", classification.failureType.tag)
		.apply { classification.httpStatus?.let { addKeyValue("http_status", it) } }

	// Meldinger fra ukjente feil, for eksempel Jackson-feil, kan inneholde verdier fra svaret. Da logger vi bare typene
	private fun describe(exception: Throwable, classification: ExternalFailureClassification): String = when {
		classification.httpStatus != null -> "Status ${classification.httpStatus}"
		exception is ExternalGraphQLErrorException -> exception.message.orEmpty()
		classification.failureType == ExternalFailureType.UNKNOWN ->
			exception.causeChain().joinToString(" <- ") { it.javaClass.simpleName }

		else -> exception.causeChain().last().let { "${it.javaClass.simpleName}: ${it.message ?: "ingen melding"}" }
	}

	private fun secondsSince(start: Long): Double = (System.nanoTime() - start) / 1_000_000_000.0
}
