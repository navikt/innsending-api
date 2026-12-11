package no.nav.soknad.innsending.consumerapis.external

import io.prometheus.metrics.model.registry.PrometheusRegistry
import io.prometheus.metrics.model.snapshots.CounterSnapshot
import io.prometheus.metrics.model.snapshots.HistogramSnapshot
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.CALLS
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_APP
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_FAILURE_TYPE
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_OPERATION
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.LABEL_OUTCOME
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics.Companion.RETRIES
import no.nav.soknad.innsending.utils.snapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClientResponseException
import java.net.SocketException
import java.net.SocketTimeoutException

class ExternalCallMetricsTest {

	private val registry = PrometheusRegistry().also { ExternalCallMetrics(it) }

	@Test
	fun `every operation and outcome is exposed with zero calls before the first call`() {
		val calls = registry.snapshot<HistogramSnapshot>(CALLS)

		val labels = calls.dataPoints.map {
			listOf(LABEL_APP, LABEL_OPERATION, LABEL_OUTCOME, LABEL_FAILURE_TYPE).map { label -> it.labels.get(label) }
		}
		assertEquals(ExternalOperation.entries.size * possibleOutcomes.size, labels.size)
		assertTrue(listOf("pdl-api", "hent-identer", "failure", "connection") in labels)
		assertTrue(listOf("arena-api", "hent-maalgrupper", "client_error", "http_4xx") in labels)
		assertTrue(calls.dataPoints.all { it.count == 0L })
	}

	@Test
	fun `every app and failure type is exposed with zero retries before the first retry`() {
		val retries = registry.snapshot<CounterSnapshot>(RETRIES)

		assertEquals(ExternalApp.entries.size * (ExternalFailureType.entries.size - 1), retries.dataPoints.size)
		assertTrue(retries.dataPoints.all { it.value == 0.0 })
	}

	@Test
	fun `every classification is among the initialized outcomes`() {
		val failures = listOf(
			ExternalGraphQLErrorException(codes = listOf("not_found"), dataMissing = true),
			ExternalGraphQLErrorException(codes = listOf("server_error"), dataMissing = true),
			HttpClientErrorException.create(HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, ByteArray(0), null),
			HttpClientErrorException.create(HttpStatus.FORBIDDEN, "Forbidden", HttpHeaders.EMPTY, ByteArray(0), null),
			HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable", HttpHeaders.EMPTY, ByteArray(0), null),
			RestClientResponseException("Found", HttpStatus.FOUND, "Found", HttpHeaders.EMPTY, ByteArray(0), null),
			ResourceAccessException("I/O error", SocketTimeoutException("Read timed out")),
			ResourceAccessException("I/O error", SocketException("Connection reset")),
			IllegalStateException("ukjent"),
		)

		failures.forEach { failure ->
			val classification = classify(failure)
			assertTrue(
				classification.outcome to classification.failureType in possibleOutcomes,
				"${failure.javaClass.simpleName} ga ${classification.outcome} og ${classification.failureType}"
			)
		}
	}
}
