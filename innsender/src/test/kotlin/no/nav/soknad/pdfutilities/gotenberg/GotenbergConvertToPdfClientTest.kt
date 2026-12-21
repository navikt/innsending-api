package no.nav.soknad.pdfutilities.gotenberg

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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class GotenbergConvertToPdfClientTest {

	private val wireMock = WireMockServer(wireMockConfig().dynamicPort())
	private lateinit var registry: PrometheusRegistry
	private lateinit var converter: GotenbergConvertToPdf

	@BeforeEach
	fun setUp() {
		wireMock.start()
		registry = PrometheusRegistry()
		val restClient = GotenbergClientConfig().getGotenbergClient(wireMock.baseUrl())
		converter = GotenbergConvertToPdf(restClient, ExternalCalls(ExternalCallMetrics(registry)))
	}

	@AfterEach
	fun tearDown() {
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
	}

	@Test
	fun `records 400 as client_error and throws IllegalActionException`() {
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
	}

	@Test
	fun `records 503 as failure and throws ExternalIntegrationException`() {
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
	}

	@Test
	fun `records connection failure as failure and throws ExternalIntegrationException`() {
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
	}
}
