package no.nav.soknad.innsending.supervision

import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.model.VisningsType
import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import no.nav.soknad.innsending.security.TokenValidationOutcome
import no.nav.soknad.innsending.security.TokenValidationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class InnsenderMetricsTest {

	private lateinit var innsenderMetrics: InnsenderMetrics

	@BeforeEach
	fun init() {
		innsenderMetrics = InnsenderMetrics(PrometheusRegistry())
	}

	@Test
	fun testFileNumberOfPages() {
		val numbers = listOf(120.0, 30.0, 50.0)

		for (element in numbers) {
			innsenderMetrics.setFileNumberOfPages(element.toLong())
		}

		val summary = innsenderMetrics.fileNumberOfPagesSummary
		val sum = summary.collect().dataPoints[0].sum
		val count = summary.collect().dataPoints[0].count

		assertEquals(numbers.sum(), sum)
		assertEquals(numbers.size.toLong(), count)

	}

	@Test
	fun testFileSizes() {
		val sizes = listOf(7128.0, 1002232.0, 25550.0, 35550.0)
		for (element in sizes) {
			innsenderMetrics.setFileSize(element.toLong())
		}

		val summary = innsenderMetrics.fileSizeSummary
		val sum = summary.collect().dataPoints[0].sum
		val count = summary.collect().dataPoints[0].count

		assertEquals(sizes.sum(), sum)
		assertEquals(sizes.size.toLong(), count)
	}

	@Test
	fun testFileSizes_and_numberOfPages() {
		val pagesAndSizes = listOf(
			listOf(150.0, 7000.0),
			listOf(30.0, 1000000.0),
			listOf(50.0, 50000.0),
			listOf(10.0, 20000.0),
			listOf(40.0, 30000.0),
			listOf(20.0, 35550.0)
		)
		for (element in pagesAndSizes) {
			innsenderMetrics.setFileNumberOfPages(element[0].toLong())
			innsenderMetrics.setFileSize(element[1].toLong())
		}

		val pagesSummary = innsenderMetrics.fileNumberOfPagesSummary
		val pagesSum = pagesSummary.collect().dataPoints[0].sum
		val pagesCount = pagesSummary.collect().dataPoints[0].count

		val fileSizeSummary = innsenderMetrics.fileSizeSummary
		val fileSizeSum = fileSizeSummary.collect().dataPoints[0].sum
		val fileSizeCount = fileSizeSummary.collect().dataPoints[0].count

		assertEquals(pagesAndSizes.sumOf { it[0] }, pagesSum)
		assertEquals(pagesAndSizes.size.toLong(), pagesCount)

		assertEquals(pagesAndSizes.sumOf { it[1] }, fileSizeSum)
		assertEquals(pagesAndSizes.size.toLong(), fileSizeCount)


	}

	@Test
	fun testAntivirusScanCounter() {
		innsenderMetrics.incAntivirusScanCounter("digital", "async", "ok")
		innsenderMetrics.incAntivirusScanCounter("digital", "async", "ok")
		innsenderMetrics.incAntivirusScanCounter("digital", "async", "error")

		assertEquals(2.0, innsenderMetrics.getAntivirusScanCounter("digital", "async", "ok"))
		assertEquals(1.0, innsenderMetrics.getAntivirusScanCounter("digital", "async", "error"))
	}

	@Test
	fun testTokenValidationCounter() {
		val ok = TokenValidationOutcome(TokenValidationResult.OK, "azure", "prod-gcp:flex:app")
		val inactive = TokenValidationOutcome(TokenValidationResult.INACTIVE, "tokenx", "unknown")

		innsenderMetrics.incTokenValidation(ok)
		innsenderMetrics.incTokenValidation(ok)
		innsenderMetrics.incTokenValidation(inactive)

		assertEquals(2.0, innsenderMetrics.getTokenValidationCount(ok))
		assertEquals(1.0, innsenderMetrics.getTokenValidationCount(inactive))
	}

	@Test
	fun testSubmissionsCounterSeparatesVisningstypeAndAuthMode() {
		innsenderMetrics.incSubmissionsCounter(VisningsType.fyllUt, AuthMode.AUTHENTICATED)
		innsenderMetrics.incSubmissionsCounter(VisningsType.fyllUt, AuthMode.AUTHENTICATED)
		innsenderMetrics.incSubmissionsCounter(VisningsType.fyllUt, AuthMode.UNAUTHENTICATED)
		innsenderMetrics.incSubmissionsCounter(VisningsType.ettersending, AuthMode.AUTHENTICATED)
		innsenderMetrics.incSubmissionsCounter(null, AuthMode.UNAUTHENTICATED)

		assertEquals(2.0, innsenderMetrics.getSubmissionsCounter(VisningsType.fyllUt, AuthMode.AUTHENTICATED))
		assertEquals(1.0, innsenderMetrics.getSubmissionsCounter(VisningsType.fyllUt, AuthMode.UNAUTHENTICATED))
		assertEquals(1.0, innsenderMetrics.getSubmissionsCounter(VisningsType.ettersending, AuthMode.AUTHENTICATED))
		assertEquals(0.0, innsenderMetrics.getSubmissionsCounter(VisningsType.ettersending, AuthMode.UNAUTHENTICATED))
		assertEquals(1.0, innsenderMetrics.getSubmissionsCounter(null, AuthMode.UNAUTHENTICATED))
	}

}
