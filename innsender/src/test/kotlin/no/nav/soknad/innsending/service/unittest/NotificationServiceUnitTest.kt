package no.nav.soknad.innsending.service.unittest

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.impl.annotations.InjectMockKs
import io.mockk.impl.annotations.MockK
import io.mockk.impl.annotations.RelaxedMockK
import io.mockk.junit5.MockKExtension
import io.mockk.slot
import io.mockk.verify
import no.nav.soknad.arkivering.soknadsmottaker.model.AddNotification
import no.nav.soknad.arkivering.soknadsmottaker.model.SoknadRef
import no.nav.soknad.innsending.brukernotifikasjon.BrukernotifikasjonPublisher
import no.nav.soknad.innsending.config.BrukerNotifikasjonConfig
import no.nav.soknad.innsending.consumerapis.brukernotifikasjonpublisher.PublisherInterface
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.ExceptionHelper
import no.nav.soknad.innsending.location.UrlHandler
import no.nav.soknad.innsending.repository.SoknadRepository
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import no.nav.soknad.innsending.security.SubjectHandlerInterface
import no.nav.soknad.innsending.service.NotificationService
import no.nav.soknad.innsending.supervision.InnsenderMetrics
import no.nav.soknad.innsending.utils.builders.SoknadDbDataTestBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals


@ExtendWith(MockKExtension::class)
class NotificationServiceUnitTest {

	private val defaultUser = "12345678901"

	@RelaxedMockK
	lateinit var innsenderMetrics: InnsenderMetrics

	@RelaxedMockK
	lateinit var exceptionHelper: ExceptionHelper

	@RelaxedMockK
	lateinit var subjectHandler: SubjectHandlerInterface

	@MockK
	lateinit var notifikasjonConfig: BrukerNotifikasjonConfig

	@MockK
	lateinit var kafkaPublisher: PublisherInterface

	@MockK
	lateinit var urlHandler: UrlHandler

	@RelaxedMockK
	lateinit var soknadRepository: SoknadRepository

	@InjectMockKs
	lateinit var brukernotifikasjonPublisher: BrukernotifikasjonPublisher

	@InjectMockKs
	lateinit var notificationService: NotificationService

	@Test
	fun `Should publish new notification when requested`() {
		// Given 1 søknad with defaultUser in state Opprettet
		val soknadDb = SoknadDbDataTestBuilder(brukerId = defaultUser, skjemanr="NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every {soknadRepository.findByInnsendingsid(soknadDb.innsendingsid)} returns soknadDb
		every {kafkaPublisher.opprettBrukernotifikasjon(any())} returns Unit
		every {urlHandler.getFyllutUrl(any())} returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every {urlHandler.getSendInnUrl(any())} returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every {notifikasjonConfig.publisereEndringer} returns true

		val captorNotification = slot<AddNotification>()

		// When
		notificationService.create(soknadDb.innsendingsid)

		// Then
		verify(exactly = 2) { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) }
		verify(exactly = 1) { kafkaPublisher.opprettBrukernotifikasjon(capture(captorNotification)) }

		val expectedLink = "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}/nav207413/oppsummering?sub=digital&innsendingsId=${soknadDb.innsendingsid}"
		val addNotification = captorNotification.captured
		assertEquals(soknadDb.innsendingsid, addNotification.soknadRef.innsendingId)
		assertEquals(soknadDb.brukerid, addNotification.soknadRef.personId)
		assertEquals(expectedLink, addNotification.brukernotifikasjonInfo.lenke)
		assertEquals(soknadDb.tittel, addNotification.brukernotifikasjonInfo.notifikasjonsTittel)
	}


	@Test
	fun `Should not publish new notification when status innsendt`() {
		// Given 1 søknad with defaultUser in state Opprettet
		val soknadDb = SoknadDbDataTestBuilder(brukerId = defaultUser, skjemanr="NAV 20-74.13", status = SoknadsStatus.Innsendt).build()
		every {soknadRepository.findByInnsendingsid(soknadDb.innsendingsid)} returns soknadDb
		every {kafkaPublisher.opprettBrukernotifikasjon(any())} returns Unit
		every {urlHandler.getFyllutUrl(any())} returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every {urlHandler.getSendInnUrl(any())} returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every {notifikasjonConfig.publisereEndringer} returns true

		// When
		notificationService.create(soknadDb.innsendingsid)

		// Then
		verify(exactly = 2) { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) }
		verify(exactly = 0) { kafkaPublisher.opprettBrukernotifikasjon(any()) }

	}


	@Test
	fun `Should not publish new notification when brukerid is null`() {
		// Given 1 søknad with defaultUser in state Opprettet
		val soknadDb = SoknadDbDataTestBuilder(brukerId = null, skjemanr="NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every {soknadRepository.findByInnsendingsid(soknadDb.innsendingsid)} returns soknadDb
		every {kafkaPublisher.opprettBrukernotifikasjon(any())} throws RuntimeException("An error occured")
		every {urlHandler.getFyllutUrl(any())} returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every {urlHandler.getSendInnUrl(any())} returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every {notifikasjonConfig.publisereEndringer} returns true

		// When
		notificationService.create(soknadDb.innsendingsid)

		// Then
		verify(exactly = 2) { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) }
		verify(exactly = 0) { kafkaPublisher.opprettBrukernotifikasjon(any()) }

	}


	@Test
	fun `Should publish close notification`() {
		// Given 1 søknad with defaultUser in state Opprettet
		val soknadDb = SoknadDbDataTestBuilder(brukerId = defaultUser, skjemanr="NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every {soknadRepository.findByInnsendingsid(soknadDb.innsendingsid)} returns soknadDb
		every {kafkaPublisher.avsluttBrukernotifikasjon(any())} returns Unit
		every {urlHandler.getFyllutUrl(any())} returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every {urlHandler.getSendInnUrl(any())} returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every {notifikasjonConfig.publisereEndringer} returns true

		val captorSoknadRef = slot<SoknadRef>()

		// When
		notificationService.close(soknadDb.innsendingsid)

		// Then
		verify(exactly = 1) { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) }
		verify(exactly = 1) { kafkaPublisher.avsluttBrukernotifikasjon(capture(captorSoknadRef)) }

		val soknadRef = captorSoknadRef.captured
		assertEquals(soknadDb.innsendingsid, soknadRef.innsendingId)
		assertEquals(soknadDb.brukerid, soknadRef.personId)
	}

	@Test
	fun `Should not publish close notification if brukerid is null`() {
		// Given 1 søknad with defaultUser in state Opprettet
		val soknadDb = SoknadDbDataTestBuilder(brukerId = null, skjemanr="NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every {soknadRepository.findByInnsendingsid(soknadDb.innsendingsid)} returns soknadDb
		every {kafkaPublisher.avsluttBrukernotifikasjon(any())} returns Unit
		every {urlHandler.getFyllutUrl(any())} returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every {urlHandler.getSendInnUrl(any())} returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every {notifikasjonConfig.publisereEndringer} returns true

		// When
		notificationService.close(soknadDb.innsendingsid)

		// Then
		verify(exactly = 1) { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) }
		verify(exactly = 0) { kafkaPublisher.avsluttBrukernotifikasjon(any()) }

	}

	@Test
	fun `logs warning instead of error when soknadsmottaker fails with ExternalIntegrationException`() {
		val soknadDb = SoknadDbDataTestBuilder(brukerId = defaultUser, skjemanr = "NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) } returns soknadDb
		every { urlHandler.getFyllutUrl(any()) } returns "https://fyllut.intern.nav.no/fyllut/${soknadDb.innsendingsid}"
		every { urlHandler.getSendInnUrl(any()) } returns "https://sendinn.intern.nav.no/${soknadDb.innsendingsid}"
		every { notifikasjonConfig.publisereEndringer } returns true
		every { kafkaPublisher.opprettBrukernotifikasjon(any()) } throws ExternalIntegrationException(
			operation = ExternalOperation.SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON,
			outcome = ExternalCallOutcome.FAILURE,
			failureType = ExternalFailureType.HTTP_5XX,
			httpStatus = 503,
			cause = null,
		)
		every { kafkaPublisher.avsluttBrukernotifikasjon(any()) } throws ExternalIntegrationException(
			operation = ExternalOperation.SOKNADSMOTTAKER_AVSLUTT_BRUKERNOTIFIKASJON,
			outcome = ExternalCallOutcome.FAILURE,
			failureType = ExternalFailureType.HTTP_5XX,
			httpStatus = 503,
			cause = null,
		)

		val logger = LoggerFactory.getLogger(NotificationService::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)
		try {
			notificationService.create(soknadDb.innsendingsid)
			notificationService.close(soknadDb.innsendingsid)
			every { kafkaPublisher.opprettBrukernotifikasjon(any()) } throws TokenServiceUnavailableException("Texas svarte 503")
			every { kafkaPublisher.avsluttBrukernotifikasjon(any()) } throws TokenServiceUnavailableException("Texas svarte 503")
			notificationService.create(soknadDb.innsendingsid)
			notificationService.close(soknadDb.innsendingsid)
		} finally {
			logger.detachAppender(appender)
		}

		assertEquals(0, appender.list.count { it.level == Level.ERROR })
		assertEquals(4, appender.list.count { it.level == Level.WARN })
	}

	@Test
	fun `logs error when an unexpected failure occurs during notification publishing`() {
		val soknadDb = SoknadDbDataTestBuilder(brukerId = defaultUser, skjemanr = "NAV 20-74.13", status = SoknadsStatus.Opprettet).build()
		every { soknadRepository.findByInnsendingsid(soknadDb.innsendingsid) } throws IllegalStateException("DB feil")

		val logger = LoggerFactory.getLogger(NotificationService::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)
		try {
			notificationService.create(soknadDb.innsendingsid)
		} finally {
			logger.detachAppender(appender)
		}

		assertEquals(1, appender.list.count { it.level == Level.ERROR })
	}


}
