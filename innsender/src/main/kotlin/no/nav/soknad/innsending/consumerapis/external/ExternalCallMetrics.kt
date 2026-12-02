package no.nav.soknad.innsending.consumerapis.external

import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.model.registry.PrometheusRegistry
import org.springframework.stereotype.Component

@Component
class ExternalCallMetrics(registry: PrometheusRegistry) {

	private val calls = Histogram.builder()
		.name(CALLS)
		.help("Duration and outcome of calls to external applications, including retries")
		.classicUpperBounds(0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0)
		.labelNames(LABEL_APP, LABEL_OPERATION, LABEL_OUTCOME, LABEL_FAILURE_TYPE)
		.register(registry)

	private val retries = Counter.builder()
		.name(RETRIES)
		.help("Attempts against external applications that failed and were retried")
		.labelNames(LABEL_APP, LABEL_FAILURE_TYPE)
		.register(registry)

	// Seriene starter på 0, så increase() også teller den første feilen etter oppstart
	init {
		ExternalOperation.entries.forEach { operation ->
			possibleOutcomes.forEach { (outcome, failureType) ->
				calls.initLabelValues(operation.app.tag, operation.tag, outcome.tag, failureType.tag)
			}
		}
		ExternalApp.entries.forEach { app ->
			(ExternalFailureType.entries - ExternalFailureType.NONE).forEach { retries.initLabelValues(app.tag, it.tag) }
		}
	}

	fun observeCall(
		operation: ExternalOperation,
		outcome: ExternalCallOutcome,
		failureType: ExternalFailureType,
		seconds: Double,
	) = calls.labelValues(operation.app.tag, operation.tag, outcome.tag, failureType.tag).observe(seconds)

	fun incRetry(app: ExternalApp, failureType: ExternalFailureType) =
		retries.labelValues(app.tag, failureType.tag).inc()

	companion object {
		const val CALLS = "innsendingapi_external_call_seconds"

		// client_java legger til _total når counteren eksponeres
		const val RETRIES = "innsendingapi_external_call_retries"

		const val LABEL_APP = "external_app"
		const val LABEL_OPERATION = "operation"
		const val LABEL_OUTCOME = "outcome"
		const val LABEL_FAILURE_TYPE = "failure_type"
	}
}
