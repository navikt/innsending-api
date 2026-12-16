package no.nav.soknad.innsending.consumerapis.external

import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.utils.causeChain
import no.nav.soknad.innsending.security.MissingUserTokenException
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

@Component
class ExternalCalls(private val metrics: ExternalCallMetrics) {

	private val logger = LoggerFactory.getLogger(javaClass)

	fun <T> call(operation: ExternalOperation, block: () -> T): T {
		val start = System.nanoTime()
		val result = try {
			block()
		} catch (exception: Exception) {
			throw failed(operation, start, exception)
		}
		metrics.observeCall(operation, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE, secondsSince(start))
		return result
	}

	suspend fun <T> callSuspend(operation: ExternalOperation, block: suspend () -> T): T {
		val start = System.nanoTime()
		val result = try {
			block()
		} catch (exception: Exception) {
			throw failed(operation, start, exception)
		}
		metrics.observeCall(operation, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE, secondsSince(start))
		return result
	}

	fun retrying(app: ExternalApp, failure: Throwable) {
		val classification = classify(failure)
		metrics.incRetry(app, classification.failureType)
		logger.atWarn()
			.withIntegrationFields(app, null, classification)
			.log("Kall til ${app.tag} feilet, prøver på nytt: ${describe(failure, classification)}")
	}

	private fun failed(operation: ExternalOperation, start: Long, exception: Exception): Exception {
		val retriesExhausted = exception.causeChain().filterIsInstance<ExternalRetriesExhaustedException>().firstOrNull()
		val failure = retriesExhausted?.cause ?: exception
		if (failure is ExternalIntegrationException || failure is CancellationException ||
			failure is TokenServiceUnavailableException || failure is MissingUserTokenException
		) return failure

		val classification = classify(failure)
		metrics.observeCall(operation, classification.outcome, classification.failureType, secondsSince(start))

		val attempts = retriesExhausted?.let { it.retries + 1 }?.takeIf { it > 1 }
		val attemptsText = attempts?.let { " etter $it forsøk" }.orEmpty()
		val event = if (classification.outcome == ExternalCallOutcome.FAILURE) logger.atError() else logger.atWarn()
		event
			.withIntegrationFields(operation.app, operation, classification)
			.apply { attempts?.let { addKeyValue("attempts", it) } }
			.log("Kall til ${operation.app.tag} feilet$attemptsText: ${operation.tag}. ${describe(failure, classification)}")

		val cause = if (classification.httpStatus == null) failure else null
		return ExternalIntegrationException(
			operation, classification.outcome, classification.failureType, classification.httpStatus, cause
		)
	}

	private fun LoggingEventBuilder.withIntegrationFields(
		app: ExternalApp,
		operation: ExternalOperation?,
		classification: ExternalFailureClassification,
	): LoggingEventBuilder = this
		.addKeyValue("error_category", "external_integration")
		.addKeyValue("external_app", app.tag)
		.apply { if (operation != null) addKeyValue("external_operation", operation.tag) }
		.addKeyValue("failure_type", classification.failureType.tag)
		.apply { classification.httpStatus?.let { addKeyValue("http_status", it) } }

	private fun describe(exception: Throwable, classification: ExternalFailureClassification): String = when {
		classification.httpStatus != null -> "Status ${classification.httpStatus}"
		exception is ExternalGraphQLErrorException -> exception.message.orEmpty()
		classification.failureType == ExternalFailureType.UNKNOWN ->
			exception.causeChain().joinToString(" <- ") { it.javaClass.simpleName }

		else -> exception.causeChain().last().let { "${it.javaClass.simpleName}: ${it.message ?: "ingen melding"}" }
	}

	private fun secondsSince(start: Long): Double = (System.nanoTime() - start) / 1_000_000_000.0
}
