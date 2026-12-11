package no.nav.soknad.pdfutilities

import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import no.nav.soknad.pdfutilities.FiltypeSjekker.Companion.imageFileTypes
import no.nav.soknad.pdfutilities.FiltypeSjekker.Companion.officeFileTypes
import no.nav.soknad.pdfutilities.FiltypeSjekker.Companion.textTypes
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.io.ByteArrayOutputStream
import java.util.UUID


@Service
class KonverterTilPdf(
	private val pdfConverter: FileToPdfInterface,
	private val pdfMerger: PdfMerger
) : KonverterTilPdfInterface {

	private val logger = LoggerFactory.getLogger(KonverterTilPdf::class.java)
	private val imageDownscaler = ImageDownscaler()

	override fun tilPdf(
		fil: ByteArray,
		innsendingId: String,
		filtype: String,
		tittel: String,
		spraak: String?,
	): Pair<ByteArray, Int> {

		logger.info("$innsendingId: Skal konvertere filtype=$filtype til PDF")

		return if ("pdf".equals(filtype, ignoreCase = true)) {
			checkAndFormatPDF(genererFilnavn(innsendingId, ".pdf"), fil)
		} else if (officeFileTypes.keys.contains(filtype)) {
			createPDFFromOfficeDoc(genererFilnavn(innsendingId, filtype), fil, tittel, spraak ?: "nb-NO")
		} else if (imageFileTypes.keys.contains(filtype)) {
			createPDFFromImage(genererFilnavn(innsendingId, filtype), filtype, fil, tittel, spraak ?: "nb-NO")
		} else if (textTypes.contains(filtype)) {
			createPDFFromText(tittel, fil, spraak)
		}	else {
			throw IllegalActionException(
				message = "Ulovlig filformat. Kan ikke konvertere til PDF",
				errorCode = ErrorCode.NOT_SUPPORTED_FILE_FORMAT
			)
		}
	}

	private fun checkAndFormatPDF(filnavn: String, fil: ByteArray): Pair<ByteArray, Int> {

		val antallSider = AntallSider().finnAntallSider(fil) ?: 0

		val pdf = if (CheckAndFormatPdf().harSkrivbareFelt(fil)) {
			pdfConverter.flattenPdf(filnavn, fil)
		} else {
			fil
		}

		return Pair(pdf, antallSider)
	}

	private fun genererFilnavn(innsendingId: String, filtype:String): String {
		val generertFilnavn = innsendingId + "-" + UUID.randomUUID().toString() + filtype
		logger.info("${innsendingId}: Skal konvertere $filtype til vedlegg med filnavn=$generertFilnavn")
		return generertFilnavn
	}

	private fun createPDFFromText(tittel: String?, text: ByteArray, spraak: String?): Pair<ByteArray, Int> {
		val textString = FiltypeSjekker().charsetDetectAndReturnString(text)

		val pdf = PdfGenerator().lagPdfFraTekstFil(
			spraak = spraak,
			vedleggsTittel = tittel ?: "Annet",
			text = textString
		)
		val antallSider = AntallSider().finnAntallSider(pdf) ?: 0
		return Pair(pdf, antallSider)
	}

	private fun createPDFFromOfficeDoc(filnavn: String, fil: ByteArray, tittel: String = "Annet", spraak: String = "nb-NO"): Pair<ByteArray, Int> {
		val pdf = pdfConverter.toPdf(filnavn, fil)
		val antallSider = AntallSider().finnAntallSider(pdf) ?: 0
		return Pair(setPdfMetadata(pdf, tittel, spraak), antallSider)
	}

	private fun createPDFFromImage(
		filnavn: String,
		filtype: String,
		fil: ByteArray,
		tittel: String = "Annet",
		spraak: String = "nb-NO"
	): Pair<ByteArray, Int> {
		val scaledImage = imageDownscaler.downscaleForPdfIfNeeded(filnavn, filtype, fil)
		val pdf = pdfConverter.toPdf(filnavn, scaledImage)
		val antallSider = AntallSider().finnAntallSider(pdf) ?: 0
		return Pair(setPdfMetadata(pdf, tittel, spraak), antallSider)
	}

	override fun flatUtPdf(fil: ByteArray, antallSider: Int): ByteArray {
		return CheckAndFormatPdf().flatUtPdf(pdfMerger, fil, antallSider)
	}

	override fun harSkrivbareFelt(input: ByteArray?): Boolean {
		return CheckAndFormatPdf().harSkrivbareFelt(input)
	}

	// Using libreOffice route, metadata for language and title is not set
	private fun setPdfMetadata(file: ByteArray, title: String, language: String): ByteArray {
		var pdfDocument: PDDocument? = null
		val out = ByteArrayOutputStream()
		try {
			pdfDocument = Loader.loadPDF(file)
			val docInfo = pdfDocument.documentInformation
			val docCatalog = pdfDocument.documentCatalog
			docInfo.title = title
			docCatalog.language = fixLanguage(language)
			pdfDocument.save(out)
			return out.toByteArray()
		} finally {
			out.close()
			pdfDocument?.close()
		}
	}

	private fun fixLanguage(language: String): String {
		if(language.length > 2) return language
		else if (language.startsWith("en")) {return language.substring(0,2)+"-UK"}
		else if (language.startsWith("no") || language.startsWith("nn") || language.startsWith("nb")) {return language.substring(0,2)+"-NO"}
		else return "en-UK"
	}
}
