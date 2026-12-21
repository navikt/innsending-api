package no.nav.soknad.innsending.consumerapis.external

import com.expediagroup.graphql.client.spring.GraphQLWebClient
import com.expediagroup.graphql.client.types.GraphQLClientRequest
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.utils.causeChain
import no.nav.soknad.innsending.security.MissingUserTokenException
import org.slf4j.LoggerFactory
import org.slf4j.spi.LoggingEventBuilder
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClientResponseException
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException

@Component
class ExternalCalls(private val metrics: ExternalCallMetrics) {

	private val logger = LoggerFactory.getLogger(javaClass)

	fun <T> call(operation: ExternalOperation, block: () -> T): T = call(operation, { emptyMap() }, block)

	fun <T> call(
		operation: ExternalOperation,
		extraFailureFields: (Throwable) -> Map<String, Any?>,
		block: () -> T,
	): T {
		val start = System.nanoTime()
		val result = try {
			block()
		} catch (exception: Exception) {
			throw failed(operation, start, exception, extraFailureFields)
		}
		metrics.observeCall(operation, ExternalCallOutcome.SUCCESS, ExternalFailureType.NONE, secondsSince(start))
		return result
	}

	fun <T> callWithRetry(
		operation: ExternalOperation,
		retries: Int = 1,
		wait: Duration = DEFAULT_RETRY_WAIT,
		multiplier: Double = 1.0,
		retryableStatuses: Set<Int> = TRANSIENT_HTTP_STATUSES,
		extraFailureFields: (Throwable) -> Map<String, Any?> = { emptyMap() },
		block: () -> T,
	): T {
		require(retries >= 0) { "retries must be >= 0" }
		require(multiplier >= 1.0) { "multiplier must be >= 1.0" }
		return call(operation, extraFailureFields) {
			executeWithRetry(operation.app, retries, wait, multiplier, retryableStatuses, block)
		}
	}

	private fun <T> executeWithRetry(
		app: ExternalApp,
		retries: Int,
		wait: Duration,
		multiplier: Double,
		retryableStatuses: Set<Int>,
		block: () -> T,
	): T {
		var attempt = 0
		var nextWaitMs = wait.toMillis().toDouble()
		while (true) {
			try {
				return block()
			} catch (failure: Exception) {
				if (attempt >= retries) {
					if (attempt > 0) throw ExternalRetriesExhaustedException(attempt.toLong(), failure)
					throw failure
				}
				if (!isTransientHttpFailure(failure, retryableStatuses)) throw failure
				retrying(app, failure)
				if (nextWaitMs > 0.0) {
					try {
						Thread.sleep(nextWaitMs.toLong())
					} catch (_: InterruptedException) {
						Thread.currentThread().interrupt()
						throw failure
					}
					nextWaitMs = (nextWaitMs * multiplier).coerceAtMost(Long.MAX_VALUE.toDouble())
				}
				attempt++
			}
		}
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

	suspend fun <T : Any> callGraphQL(
		operation: ExternalOperation,
		client: GraphQLWebClient,
		request: GraphQLClientRequest<T>,
	): T = callSuspend(operation) {
		val response = client.execute(request)
		val data = response.data
		val errors = response.errors.orEmpty()
		if (data == null || errors.isNotEmpty()) {
			throw ExternalGraphQLErrorException(
				codes = errors.mapNotNull { it.extensions?.get("code")?.toString() }.distinct(),
				dataMissing = data == null,
			)
		}
		data
	}

	fun retrying(app: ExternalApp, failure: Throwable) {
		val classification = classify(failure, app.expectedClientErrors)
		metrics.incRetry(app, classification.failureType)
		logger.atWarn()
			.withIntegrationFields(app, null, classification)
			.log("Kall til ${app.tag} feilet, prøver på nytt: ${describe(app, failure, classification)}")
	}

	private fun failed(
		operation: ExternalOperation,
		start: Long,
		exception: Exception,
		extraFailureFields: (Throwable) -> Map<String, Any?> = { emptyMap() },
	): Exception {
		val retriesExhausted = exception.causeChain().filterIsInstance<ExternalRetriesExhaustedException>().firstOrNull()
		val failure = retriesExhausted?.cause ?: exception
		if (failure is ExternalIntegrationException || failure is CancellationException ||
			failure is TokenServiceUnavailableException || failure is MissingUserTokenException
		) return failure

		val classification = classify(failure, operation.app.expectedClientErrors)
		metrics.observeCall(operation, classification.outcome, classification.failureType, secondsSince(start))

		val attempts = retriesExhausted?.let { it.retries + 1 }?.takeIf { it > 1 }
		val attemptsText = attempts?.let { " etter $it forsøk" }.orEmpty()
		val event = if (classification.outcome == ExternalCallOutcome.FAILURE) logger.atError() else logger.atWarn()
		event
			.withIntegrationFields(operation.app, operation, classification)
			.apply { attempts?.let { addKeyValue("attempts", it) } }
			.apply {
				extraFailureFields(failure).forEach { (key, value) ->
					if (value != null && (key != "http_status" || classification.httpStatus == null)) {
						addKeyValue(key, value)
					}
				}
			}
			.log("Kall til ${operation.app.tag} feilet$attemptsText: ${operation.tag}. ${describe(operation.app, failure, classification)}")

		val cause = if (classification.httpStatus == null && !operation.app.redactExceptionMessages) failure else null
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

	private fun describe(
		app: ExternalApp,
		exception: Throwable,
		classification: ExternalFailureClassification,
	): String = when {
		classification.httpStatus != null -> "Status ${classification.httpStatus}"
		exception is ExternalGraphQLErrorException -> exception.message.orEmpty()
		// For apper med sensitive feilmeldinger (som Texas) kan meldinger inneholde token eller responsinnhold
		classification.failureType == ExternalFailureType.UNKNOWN || app.redactExceptionMessages ->
			exception.causeChain(MAX_CAUSE_CHAIN_FOR_LOG).joinToString(" <- ") { it.javaClass.simpleName }

		else -> exception.causeChain().last().let { "${it.javaClass.simpleName}: ${it.message ?: "ingen melding"}" }
	}

	private fun secondsSince(start: Long): Double = (System.nanoTime() - start) / 1_000_000_000.0

	private fun isTransientHttpFailure(exception: Throwable, retryableStatuses: Set<Int>): Boolean =
		exception is ResourceAccessException ||
			(exception is RestClientResponseException && exception.statusCode.value() in retryableStatuses)

	companion object {
		internal val DEFAULT_RETRY_WAIT: Duration = Duration.ofMillis(200)
		private val TRANSIENT_HTTP_STATUSES = setOf(502, 503, 504)
		private const val MAX_CAUSE_CHAIN_FOR_LOG = 4
	}
}
