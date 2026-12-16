package no.nav.soknad.pdfutilities

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import no.nav.soknad.innsending.embedded.Gotenberg
import no.nav.soknad.pdfutilities.gotenberg.ByteArrayMultipartFile
import no.nav.soknad.pdfutilities.gotenberg.GotenbergClientConfig
import no.nav.soknad.pdfutilities.gotenberg.GotenbergConvertToPdf
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.client.MultipartBodyBuilder
import org.springframework.util.MultiValueMap
import org.springframework.web.client.toEntity

/**
 * PDF tests that only need Gotenberg, without a Spring context.
 * They use the same Gotenberg container as the Spring contexts. It starts on first use and stops when the JVM exits.
 */
object GotenbergTestConverters {

	private val gotenbergClient by lazy { GotenbergClientConfig().getGotenbergClientEmbedded(Gotenberg.shared) }

	private val converter by lazy { GotenbergConvertToPdf(gotenbergClient) }

	val pdfMerger: PdfMerger by lazy { PdfMerger(converter) }

	val konverterTilPdf: KonverterTilPdf by lazy { KonverterTilPdf(converter, pdfMerger) }

	fun getPdfMetadata(fileName: String, pdf: ByteArray): MetaDataResponse {
		val multipartBody = MultipartBodyBuilder().run {
			part("files", ByteArrayMultipartFile("${fileName}.pdf", pdf).resource)
			build()
		}

		val metadata = gotenbergMetadataRequest(fileName, multipartBody, "/forms/pdf/metadata")

		return metadata
	}

	private fun gotenbergMetadataRequest(
		filename: String,
		multipartBody: MultiValueMap<String, HttpEntity<*>>,
		route: String,
	): MetaDataResponse {

		val response = gotenbergClient
			.post()
			.uri(route)
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
			.body(multipartBody)
			.retrieve()
			.toEntity<String>()

		val jacksonObjectMapper = jacksonObjectMapper()

		return jacksonObjectMapper.treeToValue(
			jacksonObjectMapper.readTree(response.body)["${filename}.pdf"], MetaDataResponse::class.java
		)
	}
}

data class MetaDataResponse(
	val title: String? = null,
	val subject: String? = null,
	val producer: String? = null,
	val creationDate: String? = null,
	val author: String? = null,
	val creator: String? = null,
	val modDate: String? = null,
	val keywords: String? = null
)
