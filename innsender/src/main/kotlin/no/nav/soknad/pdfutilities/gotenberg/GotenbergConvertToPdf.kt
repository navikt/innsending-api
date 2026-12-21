package no.nav.soknad.pdfutilities.gotenberg

import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import no.nav.soknad.pdfutilities.FileToPdfInterface
import no.nav.soknad.pdfutilities.FiltypeSjekker
import org.apache.commons.io.FileUtils
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.client.MultipartBodyBuilder
import org.springframework.stereotype.Service
import org.springframework.util.MultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.multipart.MultipartFile
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

@Service
class GotenbergConvertToPdf(
	@Qualifier("gotenbergClient")
	private val gotenbergClient: RestClient,
	private val externalCalls: ExternalCalls,
) : FileToPdfInterface {
	companion object GotenbergConsts {
		private const val LIBRE_OFFICE_ROUTE = "/forms/libreoffice/convert"
		private const val PDF_MERGE_ROUTE = "/forms/pdf/merge"
	}

	private val logger = LoggerFactory.getLogger(GotenbergConvertToPdf::class.java)

	override fun toPdf(
		fileName: String,
		fileContent: ByteArray,
	): ByteArray {
		val properties = mapOf(
			"paperSize" to "A4",
			"nativePdfa" to "PDF/A-2b",
			"nativePdfua" to "PDF/UA-1"
		)

		val multipartBody = MultipartBodyBuilder().run {
			part("files", ByteArrayMultipartFile(fileName, fileContent).resource)
			properties.forEach{ part(it.key, it.value) }
			build()
		}

		return convertFileRequest(
			fileName,
			multipartBody,
			LIBRE_OFFICE_ROUTE,
			ExternalOperation.UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF,
		)
	}

	override fun mergePdfs(fileName: String, docs: List<ByteArray>): ByteArray {
		val properties = mapOf(
			"dropSignatures" to "true",
		)

		val multipartBody = MultipartBodyBuilder().run {
			docs.forEachIndexed { index, doc ->
				part("files", ByteArrayMultipartFile("${index}-merge-${UUID.randomUUID()}.pdf", doc).resource)
				properties.forEach{ part(it.key, it.value) }
			}
			build()
		}

		val start = System.currentTimeMillis()
		val merged = convertFileRequest(
			fileName,
			multipartBody,
			PDF_MERGE_ROUTE,
			ExternalOperation.UPLOAD_CONVERT_TO_PDF_SLAA_SAMMEN_PDF,
		)
		val tidsbruk = System.currentTimeMillis() - start
		logger.debug("Tid brukt på å slå sammen filer=$tidsbruk")

		return merged
	}

	private fun convertFileRequest(
		filename: String,
		multipartBody: MultiValueMap<String, HttpEntity<*>>,
		route: String,
		operation: ExternalOperation,
	): ByteArray {
		logger.info("Calling Gotenberg route=$route")
		val response = try {
			externalCalls.call(operation) {
				val body = gotenbergClient
					.post()
					.uri(route)
					.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
					.body(multipartBody)
					.retrieve()
					.body(ByteArray::class.java)
				if (body == null || body.isEmpty()) {
					throw IllegalStateException("Got empty response when requesting $route")
				}
				body
			}
		} catch (e: ExternalIntegrationException) {
			if (e.failureType == ExternalFailureType.HTTP_4XX) {
				throw IllegalActionException(
					"Got ${e.httpStatus} when trying to convert file to PDF",
					null,
					ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR,
				)
			}
			throw e
		}

		logger.info("Called Gotenberg route=$route with response.size=${response.size}")
		return response
	}

	private class ByteArrayMultipartFile(
		private val filnavn: String,
		private val bytes: ByteArray,
	) : MultipartFile {
		override fun getInputStream() = ByteArrayInputStream(bytes)

		override fun getName() = "files"

		override fun getOriginalFilename() = filnavn

		override fun getContentType() = FiltypeSjekker().detectContentType(bytes)

		override fun isEmpty(): Boolean = bytes.isEmpty()

		override fun getSize() = bytes.size.toLong()

		override fun getBytes() = bytes

		override fun transferTo(dest: File) {
			FileUtils.writeByteArrayToFile(dest, bytes)
		}
	}

}
