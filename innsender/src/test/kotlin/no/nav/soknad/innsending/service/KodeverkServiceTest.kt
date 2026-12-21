package no.nav.soknad.innsending.service

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED
import no.nav.soknad.innsending.ApplicationTest
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.kodeverk.KodeverkType
import no.nav.soknad.innsending.exceptions.IllegalActionException
import no.nav.soknad.innsending.utils.builders.ettersending.InnsendtVedleggDtoTestBuilder
import no.nav.soknad.innsending.utils.builders.ettersending.OpprettEttersendingTestBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.assertEquals

class KodeverkServiceTest : ApplicationTest() {

	@Autowired
	private lateinit var kodeverkService: KodeverkService

	val validSkjemanr = "NAV 02-07.05"
	val validTema = "AAP"
	val validVedleggsnr = "N6"

	@Test
	fun `Should not throw exception if skjemanr is valid`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().skjemanr(validSkjemanr).build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_NAVSKJEMA)

		// When / Then
		assertDoesNotThrow {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should throw exception if skjemanr is invalid`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().skjemanr("invalid").build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_NAVSKJEMA)

		// When / Then
		assertThrows<IllegalActionException> {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should not throw exception if tema is valid`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().tema(validTema).build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_TEMA)

		// When / Then
		assertDoesNotThrow {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should throw exception if tema is invalid`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().tema("invalidTema").build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_TEMA)

		// When / Then
		assertThrows<IllegalActionException> {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should not throw exception if vedleggsnr is valid`() {
		// Given
		val vedlegg = listOf(InnsendtVedleggDtoTestBuilder().vedleggsnr(validVedleggsnr).build())
		val ettersending = OpprettEttersendingTestBuilder().vedleggsListe(vedlegg).build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_VEDLEGGSKODER)

		// When / Then
		assertDoesNotThrow {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should throw exception if vedleggsnr is invalid`() {
		// Given
		val vedlegg = listOf(InnsendtVedleggDtoTestBuilder().vedleggsnr("invalidVedleggsnr").build())
		val ettersending = OpprettEttersendingTestBuilder().vedleggsListe(vedlegg).build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_VEDLEGGSKODER)

		// When / Then
		assertThrows<IllegalActionException> {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
	}

	@Test
	fun `Should throw exception if kodeverk request fails and cache is empty`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().skjemanr("invalid").build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_NAVSKJEMA)
		WireMock.setScenarioState("kodeverk-navskjema", "failed")

		// When / Then
		val exception = assertThrows<ExternalIntegrationException> {
			kodeverkService.cache.invalidateAll()
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}
		assertEquals(ExternalCallOutcome.CLIENT_ERROR, exception.outcome)
		assertEquals(ExternalFailureType.HTTP_4XX, exception.failureType)
		assertEquals(400, exception.httpStatus)
		wireMock.verify(1, getRequestedFor(urlPathEqualTo("/kodeverk-api/api/v1/kodeverk/NAVSkjema/koder/betydninger")))
	}

	@Test
	fun `retries once on 503 and succeeds when the second attempt succeeds`() {
		val url = "/kodeverk-api/api/v1/kodeverk/NAVSkjema/koder/betydninger"
		wireMock.stubFor(
			get(urlPathEqualTo(url))
				.atPriority(1)
				.inScenario("kodeverk-retry-success")
				.whenScenarioStateIs(STARTED)
				.willSetStateTo("recovered")
				.willReturn(aResponse().withStatus(503))
		)
		val ettersending = OpprettEttersendingTestBuilder().skjemanr(validSkjemanr).build()
		kodeverkService.cache.invalidateAll()

		val events = captureExternalCallLogs {
			assertDoesNotThrow {
				kodeverkService.validateEttersending(ettersending, listOf(KodeverkType.KODEVERK_NAVSKJEMA))
			}
		}

		wireMock.verify(2, getRequestedFor(urlPathEqualTo(url)))
		assertEquals(1, events.count { it.level == Level.WARN })
		assertEquals(0, events.count { it.level == Level.ERROR })
	}

	@Test
	fun `retries once on 503 and logs two attempts when both fail`() {
		val url = "/kodeverk-api/api/v1/kodeverk/NAVSkjema/koder/betydninger"
		wireMock.stubFor(
			get(urlPathEqualTo(url))
				.atPriority(1)
				.willReturn(aResponse().withStatus(503))
		)
		val ettersending = OpprettEttersendingTestBuilder().skjemanr(validSkjemanr).build()
		kodeverkService.cache.invalidateAll()

		var exception: ExternalIntegrationException? = null
		val events = captureExternalCallLogs {
			exception = assertThrows<ExternalIntegrationException> {
				kodeverkService.validateEttersending(ettersending, listOf(KodeverkType.KODEVERK_NAVSKJEMA))
			}
		}

		assertEquals(ExternalCallOutcome.FAILURE, exception?.outcome)
		assertEquals(ExternalFailureType.HTTP_5XX, exception?.failureType)
		assertEquals(503, exception?.httpStatus)
		wireMock.verify(2, getRequestedFor(urlPathEqualTo(url)))
		assertEquals(1, events.count { it.level == Level.WARN })
		val errorEvent = events.single { it.level == Level.ERROR }
		assertEquals(2L, errorEvent.keyValuePairs.orEmpty().associate { it.key to it.value }["attempts"])
	}

	private fun captureExternalCallLogs(block: () -> Unit): List<ILoggingEvent> {
		val logger = LoggerFactory.getLogger(ExternalCalls::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)
		return try {
			block()
			appender.list.toList()
		} finally {
			logger.detachAppender(appender)
		}
	}

	@Test
	fun `Should use old cache if kodeverk request fails`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().skjemanr(validSkjemanr).build()
		val kodeverkTypes = listOf(KodeverkType.KODEVERK_NAVSKJEMA)

		// When / Then

		assertDoesNotThrow {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}

		// Request fails for refreshing
		WireMock.setScenarioState("kodeverk-navskjema", "failed")
		kodeverkService.cache.refresh(KodeverkType.KODEVERK_NAVSKJEMA.value)

		assertDoesNotThrow {
			kodeverkService.validateEttersending(ettersending, kodeverkTypes)
		}

	}

	@Test
	fun `Should add tittel to ettersending from kodeverk if not specified (norwegian)`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().tittel(null).skjemanr("NAV 02-07.05").sprak("nb_NO").build()

		// When
		val enrichedEttersending = kodeverkService.enrichEttersendingWithKodeverkInfo(ettersending)

		// Then
		assertEquals("Søknad om å bli medlem i folketrygden under opphold i Norge", enrichedEttersending.tittel)
	}

	@Test
	fun `Should add tittel to ettersending from kodeverk if not specified (english)`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder().tittel(null).skjemanr("NAV 02-07.05").sprak("en_GB").build()

		// When
		val enrichedEttersending = kodeverkService.enrichEttersendingWithKodeverkInfo(ettersending)

		// Then
		assertEquals("Application for insurance during stay in Norway", enrichedEttersending.tittel)
	}

	@Test
	fun `Should add tittel to vedlegg from kodeverk if not specified (norwegian)`() {
		// Given
		val ettersending = OpprettEttersendingTestBuilder()
			.skjemanr("NAV 02-07.05")
			.vedleggsListe(listOf(InnsendtVedleggDtoTestBuilder().tittel(null).vedleggsnr("N6").build()))
			.sprak("nb_NO")
			.build()

		// When
		val enrichedEttersending = kodeverkService.enrichEttersendingWithKodeverkInfo(ettersending)

		// Then
		assertEquals("Annet", enrichedEttersending.vedleggsListe?.get(0)?.tittel)
	}

	@Test
	fun `Should preserve supplied vedlegg title`() {
		val ettersending = OpprettEttersendingTestBuilder()
			.skjemanr("NAV 02-07.05")
			.vedleggsListe(listOf(InnsendtVedleggDtoTestBuilder().tittel("Supplied title").vedleggsnr("N6").build()))
			.sprak("nb_NO")
			.build()

		val enrichedEttersending = kodeverkService.enrichEttersendingWithKodeverkInfo(ettersending)

		assertEquals("Supplied title", enrichedEttersending.vedleggsListe?.get(0)?.tittel)
	}

	@Test
	fun `returns localized attachment title`() {
		assertEquals("Annet", kodeverkService.getAttachmentTitle("N6", "nb"))
	}

}
