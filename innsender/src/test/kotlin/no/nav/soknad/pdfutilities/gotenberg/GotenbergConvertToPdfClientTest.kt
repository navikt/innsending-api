package no.nav.soknad.pdfutilities.gotenberg

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.github.tomakehurst.wiremock.http.Fault
import io.prometheus.metrics.model.registry.PrometheusRegistry
import no.nav.soknad.innsending.consumerapis.external.ExternalCallMetrics
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.external.externalCallCount
import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory

class GotenbergConvertToPdfClientTest {

	private val wireMock = WireMockServer(wireMockConfig().dynamicPort())
	private lateinit var registry: PrometheusRegistry
	private lateinit var converter: GotenbergConvertToPdf
	private val externalCallsLogger = LoggerFactory.getLogger(ExternalCalls::class.java) as Logger
	private val appender = ListAppender<ILoggingEvent>()

	@BeforeEach
	fun setUp() {
		wireMock.start()
		registry = PrometheusRegistry()
		val restClient = GotenbergClientConfig().getGotenbergClient(wireMock.baseUrl())
		converter = GotenbergConvertToPdf(restClient, ExternalCalls(ExternalCallMetrics(registry)))
		appender.start()
		externalCallsLogger.addAppender(appender)
	}

	@AfterEach
	fun tearDown() {
		externalCallsLogger.detachAppender(appender)
		appender.stop()
		appender.list.clear()
		wireMock.stop()
	}

	@Test
	fun `converts a file to pdf and records success`() {
		val expectedPdf = "%PDF-1.7 test".toByteArray()
		wireMock.stubFor(
			post(urlEqualTo("/forms/libreoffice/convert"))
				.willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody(expectedPdf))
		)

		val actual = converter.toPdf("vedlegg.txt", "innhold".toByteArray())

		assertArrayEquals(expectedPdf, actual)
		wireMock.verify(1, postRequestedFor(urlEqualTo("/forms/libreoffice/convert")))
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `merges pdfs and records success`() {
		val expectedPdf = "%PDF-1.7 merged".toByteArray()
		wireMock.stubFor(
			post(urlEqualTo("/forms/pdf/merge"))
				.willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody(expectedPdf))
		)

		val actual = converter.mergePdfs("mergedFile", listOf("%PDF-1.7 a".toByteArray(), "%PDF-1.7 b".toByteArray()))

		assertArrayEquals(expectedPdf, actual)
		wireMock.verify(1, postRequestedFor(urlEqualTo("/forms/pdf/merge")))
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_SLAA_SAMMEN_PDF,
				ExternalCallOutcome.SUCCESS,
				ExternalFailureType.NONE,
			)
		)
		assertEquals(emptyList<ILoggingEvent>(), appender.list)
	}

	@Test
	fun `logs 400 as warning with integration fields and throws IllegalActionException`() {
		wireMock.stubFor(
			post(urlEqualTo("/forms/libreoffice/convert"))
				.willReturn(aResponse().withStatus(400).withBody("hemmelig feilsvar"))
		)

		val exception = assertThrows<IllegalActionException> {
			converter.toPdf("ugyldig.docx", "korrupt".toByteArray())
		}

		assertEquals(ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR, exception.errorCode)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
				ExternalCallOutcome.CLIENT_ERROR,
				ExternalFailureType.HTTP_4XX,
			)
		)
		assertEquals(
			0,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.HTTP_4XX,
			)
		)
		val event = appender.list.single()
		assertEquals(Level.WARN, event.level)
		assertEquals(
			mapOf(
				"error_category" to "external_integration",
				"external_app" to "upload-convert-to-pdf",
				"external_operation" to "konverter-til-pdf",
				"failure_type" to "http_4xx",
				"http_status" to 400,
			),
			event.fields()
		)
		assertFalse(event.formattedMessage.contains("hemmelig feilsvar"))
		assertNull(event.throwableProxy)
	}

	@Test
	fun `logs 503 as error and throws ExternalIntegrationException`() {
		wireMock.stubFor(
			post(urlEqualTo("/forms/libreoffice/convert"))
				.willReturn(aResponse().withStatus(503).withBody("hemmelig feilsvar"))
		)

		val exception = assertThrows<ExternalIntegrationException> {
			converter.toPdf("vedlegg.docx", "innhold".toByteArray())
		}

		assertEquals(ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_5XX, exception.failureType)
		assertEquals(503, exception.httpStatus)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.HTTP_5XX,
			)
		)
		val event = appender.list.single()
		assertEquals(Level.ERROR, event.level)
		assertEquals(503, event.fields()["http_status"])
		assertFalse(event.formattedMessage.contains("hemmelig feilsvar"))
	}

	@Test
	fun `treats an empty 200 response as failure`() {
		wireMock.stubFor(
			post(urlEqualTo("/forms/pdf/merge"))
				.willReturn(aResponse().withStatus(200).withBody(ByteArray(0)))
		)

		val exception = assertThrows<ExternalIntegrationException> {
			converter.mergePdfs("mergedFile", listOf("%PDF-1.7 a".toByteArray(), "%PDF-1.7 b".toByteArray()))
		}

		assertEquals(ExternalOperation.UPLOAD_CONVERT_TO_PDF_SLAA_SAMMEN_PDF, exception.operation)
		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.UNKNOWN, exception.failureType)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_SLAA_SAMMEN_PDF,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.UNKNOWN,
			)
		)
		assertEquals(Level.ERROR, appender.list.single().level)
	}

	@Test
	fun `logs connection failure as error and throws ExternalIntegrationException`() {
		wireMock.stubFor(
			post(urlEqualTo("/forms/libreoffice/convert"))
				.willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
		)

		val exception = assertThrows<ExternalIntegrationException> {
			converter.toPdf("vedlegg.docx", "innhold".toByteArray())
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception.outcome)
		assertEquals(ExternalFailureType.CONNECTION, exception.failureType)
		assertEquals(
			1,
			registry.externalCallCount(
				ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
				ExternalCallOutcome.FAILURE,
				ExternalFailureType.CONNECTION,
			)
		)
		assertEquals(Level.ERROR, appender.list.single().level)
	}

	private fun ILoggingEvent.fields(): Map<String, Any?> = keyValuePairs.orEmpty().associate { it.key to it.value }
}
