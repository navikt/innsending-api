package no.nav.soknad.pdfutilities

import no.nav.soknad.innsending.utils.Hjelpemetoder
import no.nav.soknad.innsending.utils.builders.DokumentSoknadDtoTestBuilder
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import kotlin.test.assertEquals

class KonverterTilPdfTest {

	private val konverterTilPdf = GotenbergTestConverters.konverterTilPdf

	private val soknadDto = DokumentSoknadDtoTestBuilder().build()

	@Test
	@Disabled
	fun `test pdf manuelt`() {
		val jpg = Hjelpemetoder.getBytesFromFile("/2MbJpg.jpg")
		val (jpgPdf) = konverterTilPdf.tilPdf(jpg, soknadDto.innsendingsId!!, ".jpg", "Annet", "nb-NO")

		val doc = Hjelpemetoder.getBytesFromFile("/__files/soknadsarkiverer-og-flere-poder.docx")
		val (docPdf) = konverterTilPdf.tilPdf(
			doc,
			soknadDto.innsendingsId!!,
			filtype = ".docx",
			tittel = "Vedleggstittel",
			spraak = "nb-NO"
		)

		File("ny doc.pdf").writeBytes(docPdf)
	}

	@Test
	fun verifiserKonverteringAvJpg() {
		val jpg = Hjelpemetoder.getBytesFromFile("/2MbJpg.jpg")

		val (pdf, antallSider) = konverterTilPdf.tilPdf(jpg, soknadDto.innsendingsId!!, ".jpg", "Annet", "nb-NO")
		assertEquals(1, antallSider)

		val metadata = GotenbergTestConverters.getPdfMetadata("test", pdf)
		assertEquals("Gotenberg-convert", metadata.producer)
		assertEquals("Annet", metadata.title)

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}

	@Test
	fun verifiserKonverteringAvMellomstorJpg() {
		val jpg = Hjelpemetoder.getBytesFromFile("/mellomstorJpg.jpg")

		val start = System.currentTimeMillis()
		val (pdf, antallSider) = konverterTilPdf.tilPdf(jpg, soknadDto.innsendingsId!!, ".jpg", "Annet", "nb-NO")
		val ferdig = System.currentTimeMillis()
		println("Tid til konvertering av mellomstorJpg = ${ferdig - start}")
		assertEquals(1, antallSider)
		assertTrue(harSynligInnhold(pdf))

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}

	@Test
	fun verifiserKonverteringAvJpgMedMangePiksler() {
		val jpg = Hjelpemetoder.getBytesFromFile("/A-Messeavisa-MC-messen-19-feb-2026.jpg")

		val start = System.currentTimeMillis()
		val (pdf, antallSider) = konverterTilPdf.tilPdf(jpg, soknadDto.innsendingsId!!, ".jpg", "Annet", "nb-NO")
		val ferdig = System.currentTimeMillis()
		println("Tid til konvertering av A-Messeavisa-MC-messen-19-feb-2026.jpg = ${ferdig - start}")
		assertEquals(1, antallSider)
		assertTrue(harSynligInnhold(pdf))

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}


	@Test
	fun verifiserKonverteringAvTxtFil() {
		val jpg = Hjelpemetoder.getBytesFromFile("/__files/test-ex2.txt")

		val start = System.currentTimeMillis()
		val (pdf, antallSider) = konverterTilPdf.tilPdf(
			jpg,
			soknadDto.innsendingsId!!,
			filtype = ".txt",
			tittel = "Vedleggstittel",
			spraak = "nb-NO",
		)
		val ferdig = System.currentTimeMillis()
		println("Tid til konvertering av txtFil = ${ferdig - start}")
		assertEquals(11, antallSider)

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}



	@Test
	fun verifiserKonverteringAvNotepadEncodedTxtFil() {
		val jpg = Hjelpemetoder.getBytesFromFile("/__files/tekst-notepad-encoding.txt")

		val start = System.currentTimeMillis()
		val (pdf, antallSider) = konverterTilPdf.tilPdf(
			jpg,
			soknadDto.innsendingsId!!,
			filtype = ".txt",
			tittel = "Vedleggstittel",
			spraak = "nb-NO",
		)
		val ferdig = System.currentTimeMillis()
		println("Tid til konvertering av txtFil = ${ferdig - start}")
		assertEquals(2, antallSider)

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}


	@Test
	fun verifiserKonverteringAvDocxFil() {
		val doc = Hjelpemetoder.getBytesFromFile("/__files/soknadsarkiverer-og-flere-poder.docx")

		val start = System.currentTimeMillis()
		val (pdf, antallSider) = konverterTilPdf.tilPdf(
			doc,
			soknadDto.innsendingsId!!,
			filtype = ".docx",
			tittel = "Vedleggstittel",
			spraak = "nb-NO"
		)
		val ferdig = System.currentTimeMillis()
		println("Tid til konvertering av txtFil = ${ferdig - start}")
		assertEquals(13, antallSider)

		val metadata = GotenbergTestConverters.getPdfMetadata("test", pdf)
		assertEquals("Gotenberg-convert", metadata.producer)

		val validation = VeraPDFValidator().validatePdf(pdf)

		assertTrue(validation.isPdfACompliant)
	}


	// The same files as the REST upload tests. bilde.jpeg and bilde.tif have the same content as bilde.jpg and bilde.tiff,
	// so ValiderFilformatTest covers those extensions without converting the files twice.
	@ParameterizedTest
	@ValueSource(strings = ["bilde.jpg", "bilde.png", "bilde.bmp", "bilde.tiff", "bilde.gif", "office.docx", "office.doc", "office.odt", "office.rtf"])
	fun `every supported image and office type is converted to PDF`(filnavn: String) {
		val fil = Hjelpemetoder.getBytesFromFile("/__files/$filnavn")
		val filtype = Validerer().validereFilformat(soknadDto.innsendingsId!!, fil, filnavn)

		val (pdf, antallSider) = konverterTilPdf.tilPdf(fil, soknadDto.innsendingsId!!, filtype, "Vedleggstittel", "nb-NO")

		assertTrue(antallSider >= 1, "Expected at least one page for $filnavn")
		assertEquals(antallSider, AntallSider().finnAntallSider(pdf))
	}

	private fun harSynligInnhold(pdf: ByteArray): Boolean {
		Loader.loadPDF(pdf).use { document ->
			val renderedPage = PDFRenderer(document).renderImageWithDPI(0, 72f, ImageType.RGB)
			for (y in 0 until renderedPage.height) {
				for (x in 0 until renderedPage.width) {
					if (renderedPage.getRGB(x, y) != -1) {
						return true
					}
				}
			}
		}

		return false
	}


}
