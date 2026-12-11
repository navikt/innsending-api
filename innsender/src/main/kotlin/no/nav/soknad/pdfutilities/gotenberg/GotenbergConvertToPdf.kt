package no.nav.soknad.pdfutilities.gotenberg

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
) : FileToPdfInterface {
	companion object GotenbergConsts {
		private const val LIBRE_OFFICE_ROUTE = "/forms/libreoffice/convert"
		private const val PDF_MERGE_ROUTE = "/forms/pdf/merge"
		private const val PDF_FLATTEN_ROUTE = "/forms/pdf/flatten-form"
		private const val GOTENBERG_TRACE_HEADER = "gotenberg-trace"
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

		return convertFileRequest(fileName, multipartBody, LIBRE_OFFICE_ROUTE)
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
		val merged =  convertFileRequest(fileName, multipartBody, PDF_MERGE_ROUTE)
		val tidsbruk = System.currentTimeMillis() - start
		logger.debug("Tid brukt på å slå sammen filer=$tidsbruk")

		return merged
	}

	override fun flattenPdf(fileName: String, pdf: ByteArray): ByteArray {
		val properties = mapOf(
			"dropSignatures" to "true",
		)

		val multipartBody = MultipartBodyBuilder().run {
			part("files", ByteArrayMultipartFile(fileName, pdf).resource)
			properties.forEach{ part(it.key, it.value) }
			build()
		}

		return convertFileRequest(fileName, multipartBody, PDF_FLATTEN_ROUTE)
	}

	private fun convertFileRequest(
		filename: String,
		multipartBody: MultiValueMap<String, HttpEntity<*>>,
		route: String
	): ByteArray {

		val uri = route
		logger.info( "Calling Gotenberg route=$uri")
		val response = gotenbergClient
			.post()
			.uri(uri)
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
			.body(multipartBody)
			.exchange { request, response ->

				if (response.statusCode.is2xxSuccessful) {
					response.body.readAllBytes()
				} else if (response.statusCode.is4xxClientError) {
					logger.warn("Gotenberg Client side error status = ${response.statusCode}")
					throw IllegalActionException(errorResponse(response, uri), null, ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR)
				} else if (response.statusCode.is5xxServerError) {
					logger.warn("Gotenberg Server side error status = ${response.statusCode}")
					throw IllegalActionException(errorResponse(response, uri), null, ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR)
				} else {
					logger.warn("Gotenberg call error status = ${response.statusCode}")
					throw IllegalActionException(errorResponse(response, uri), null, ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR)
				}
			}

		if (response == null) {
			throw IllegalActionException("Got empty response when requesting $uri", null, ErrorCode.TYPE_DETECTION_OR_CONVERSION_ERROR)
		}
		logger.info("Called Gotenberg route=$uri with response.size=${response.size}")
		return response

	}

	private fun errorResponse(
		response: RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse,
		uri: String
	): String {
		val trace = response.headers.get(GOTENBERG_TRACE_HEADER)?.first()
		if (response.statusCode.is4xxClientError) {
			logger.error("Got ${response.statusCode} when requesting post $uri" + " header trace response: ${trace}")
		} else {
			logger.warn("Got ${response.statusCode} when requesting post $uri" + " header trace response: ${trace}")
		}

		return "Got ${response.statusCode} when trying to convert file to PDF"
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
