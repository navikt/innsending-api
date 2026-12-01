package no.nav.soknad.innsending.consumerapis.external

import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.model.registry.PrometheusRegistry
import org.springframework.stereotype.Component

@Component
class ExternalCallMetrics(registry: PrometheusRegistry) {

	// Ett logisk kall, inkludert nye forsøk. Labelene har bare verdier fra enumene i ExternalCallTypes og faste operasjonsnavn
	private val calls = Histogram.builder()
		.name("innsendingapi_external_call_seconds")
		.help("Duration and outcome of calls to external applications, including retries")
		.classicUpperBounds(0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, 10.0, 30.0, 60.0)
		.labelNames("external_app", "operation", "outcome", "failure_type")
		.register(registry)

	private val retries = Counter.builder()
		.name("innsendingapi_external_call_retries_total")
		.help("Attempts against external applications that failed and were retried")
		.labelNames("external_app", "failure_type")
		.register(registry)

	fun observeCall(
		app: ExternalApp,
		operation: String,
		outcome: ExternalCallOutcome,
		failureType: ExternalFailureType,
		seconds: Double,
	) = calls.labelValues(app.tag, operation, outcome.tag, failureType.tag).observe(seconds)

	fun incRetry(app: ExternalApp, failureType: ExternalFailureType) =
		retries.labelValues(app.tag, failureType.tag).inc()

	// Brukes i tester
	fun callCount(app: ExternalApp, operation: String, outcome: ExternalCallOutcome, failureType: ExternalFailureType): Long =
		calls.collect().dataPoints
			.firstOrNull {
				it.labels.get("external_app") == app.tag && it.labels.get("operation") == operation &&
					it.labels.get("outcome") == outcome.tag && it.labels.get("failure_type") == failureType.tag
			}
			?.count ?: 0

	// Brukes i tester
	fun retryCount(app: ExternalApp, failureType: ExternalFailureType): Double =
		retries.labelValues(app.tag, failureType.tag).get()
}
