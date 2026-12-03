package no.nav.soknad.innsending.consumerapis.external

import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.CALLS
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_APP
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_FAILURE_TYPE
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_OPERATION
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_OUTCOME
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.RETRIES
import no.nav.soknad.innsending.utils.counterValue
import no.nav.soknad.innsending.utils.histogramCount

fun PrometheusRegistry.externalCallCount(
	operation: ExternalOperation,
	outcome: ExternalCallOutcome,
	failureType: ExternalFailureType,
): Long = histogramCount(
	CALLS,
	LABEL_APP to operation.app.tag,
	LABEL_OPERATION to operation.tag,
	LABEL_OUTCOME to outcome.tag,
	LABEL_FAILURE_TYPE to failureType.tag,
)

fun PrometheusRegistry.externalRetryCount(app: ExternalApp, failureType: ExternalFailureType): Double =
	counterValue(RETRIES, LABEL_APP to app.tag, LABEL_FAILURE_TYPE to failureType.tag)
