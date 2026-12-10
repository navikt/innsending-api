package no.nav.soknad.pdfutilities

import nl.altindag.log.LogCaptor
import no.nav.soknad.innsending.utils.Hjelpemetoder
import org.junit.Assert.assertTrue
import org.junit.jupiter.api.Test

class KonverterTilPngTest {

	private val logCaptor: LogCaptor = LogCaptor.forRoot()

	@Test
	fun `Skal ikke logge feilmelding for JPEG2000 bilde i en PDF`() {
		// Gitt PDF med JPEG2000 bilde
		val filnavn = "jpeg2000"

		// Når
		konverterTilPng(filnavn)

		// Så
		// Root-loggeren fanger også ERROR fra planlagte jobber i Spring-kontekster som lever i samme test-JVM.
		val errorLogsFromThisThread = logCaptor.logEvents.filter {
			it.level == "ERROR" && it.threadName == Thread.currentThread().name
		}
		assertTrue("Error logs skal være tom", errorLogsFromThisThread.isEmpty())
	}

	private fun konverterTilPng(filnavn: String) {
		val pdf = Hjelpemetoder.getBytesFromFile("/pdfs/$filnavn.pdf")
		val bilde = KonverterTilPng().konverterTilPng(pdf)

		assertTrue("Skal gi minst ett bilde", bilde.isNotEmpty())
	}
}
