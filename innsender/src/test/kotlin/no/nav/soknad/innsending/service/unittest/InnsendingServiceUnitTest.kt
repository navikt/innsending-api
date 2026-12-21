package no.nav.soknad.innsending.service.unittest

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import no.nav.soknad.innsending.config.RestConfig
import no.nav.soknad.innsending.consumerapis.external.ExternalCallOutcome
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.pdl.PdlInterface
import no.nav.soknad.innsending.consumerapis.soknadsmottaker.MottakerInterface
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.ExceptionHelper
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import no.nav.soknad.innsending.service.DocumentService
import no.nav.soknad.innsending.service.EttersendingService
import no.nav.soknad.innsending.service.FilService
import no.nav.soknad.innsending.service.InnsendingService
import no.nav.soknad.innsending.service.RepositoryUtils
import no.nav.soknad.innsending.service.SoknadService
import no.nav.soknad.innsending.service.TilleggsstonadService
import no.nav.soknad.innsending.service.VedleggService
import no.nav.soknad.innsending.supervision.InnsenderMetrics
import no.nav.soknad.innsending.supervision.InnsenderOperation
import no.nav.soknad.innsending.utils.builders.DokumentSoknadDtoTestBuilder
import no.nav.soknad.innsending.utils.builders.SoknadDbDataTestBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory

class InnsendingServiceUnitTest {

	private val repo = mockk<RepositoryUtils>(relaxed = true)
	private val soknadService = mockk<SoknadService>()
	private val soknadsmottakerAPI = mockk<MottakerInterface>()
	private val innsenderMetrics = mockk<InnsenderMetrics>(relaxed = true)
	private val exceptionHelper = mockk<ExceptionHelper>(relaxed = true)

	private val innsendingService = InnsendingService(
		repo = repo,
		soknadService = soknadService,
		filService = mockk<FilService>(relaxed = true),
		vedleggService = mockk<VedleggService>(relaxed = true),
		tilleggstonadService = mockk<TilleggsstonadService>(relaxed = true),
		soknadsmottakerAPI = soknadsmottakerAPI,
		restConfig = RestConfig(),
		exceptionHelper = exceptionHelper,
		ettersendingService = mockk<EttersendingService>(relaxed = true),
		innsenderMetrics = innsenderMetrics,
		pdlInterface = mockk<PdlInterface>(relaxed = true),
		documentService = mockk<DocumentService>(relaxed = true),
	)

	@Test
	fun `sendInnForArkivering logs warning and leaves status unchanged when soknadsmottaker fails with ExternalIntegrationException`() {
		val soknadDb = SoknadDbDataTestBuilder(status = SoknadsStatus.KlarForInnsending, tema = "FOS").build()
		val soknadDto = DokumentSoknadDtoTestBuilder(innsendingsId = soknadDb.innsendingsid, tema = "FOS").build()
		every { repo.hentSoknadDb(soknadDb.innsendingsid) } returns soknadDb
		every { soknadService.hentSoknad(soknadDb.innsendingsid) } returns soknadDto
		every { soknadsmottakerAPI.sendInnSoknad(any(), any(), any(), any(), any()) } throws ExternalIntegrationException(
			operation = ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD,
			outcome = ExternalCallOutcome.FAILURE,
			failureType = ExternalFailureType.HTTP_5XX,
			httpStatus = 503,
			cause = null,
		)

		val events = captureLogs { innsendingService.sendInnForArkivering(soknadDb.innsendingsid) }

		assertEquals(0, events.count { it.level == Level.ERROR })
		assertEquals(1, events.count { it.level == Level.WARN })
		verify(exactly = 1) { innsenderMetrics.incOperationsErrorCounter(InnsenderOperation.SEND_INN.name, "FOS") }
		verify(exactly = 0) { exceptionHelper.reportException(any(), any(), any()) }
		verify(exactly = 0) { repo.updateStatusAvsenderAndAffecteduser(any()) }

		every { soknadsmottakerAPI.sendInnSoknad(any(), any(), any(), any(), any()) } throws TokenServiceUnavailableException("Texas svarte 503")
		val texasEvents = captureLogs { innsendingService.sendInnForArkivering(soknadDb.innsendingsid) }
		assertEquals(0, texasEvents.count { it.level == Level.ERROR })
		assertEquals(1, texasEvents.count { it.level == Level.WARN })
		verify(exactly = 2) { innsenderMetrics.incOperationsErrorCounter(InnsenderOperation.SEND_INN.name, "FOS") }
		verify(exactly = 0) { repo.updateStatusAvsenderAndAffecteduser(any()) }
	}

	@Test
	fun `sendInnForArkivering logs a single error on unexpected failure during submission`() {
		val soknadDb = SoknadDbDataTestBuilder(status = SoknadsStatus.KlarForInnsending, tema = "FOS").build()
		val soknadDto = DokumentSoknadDtoTestBuilder(innsendingsId = soknadDb.innsendingsid, tema = "FOS").build()
		every { repo.hentSoknadDb(soknadDb.innsendingsid) } returns soknadDb
		every { soknadService.hentSoknad(soknadDb.innsendingsid) } returns soknadDto
		every { soknadsmottakerAPI.sendInnSoknad(any(), any(), any(), any(), any()) } throws IllegalStateException("uventet")

		val events = captureLogs { innsendingService.sendInnForArkivering(soknadDb.innsendingsid) }

		assertEquals(1, events.count { it.level == Level.ERROR })
		verify(exactly = 1) { innsenderMetrics.incOperationsErrorCounter(InnsenderOperation.SEND_INN.name, "FOS") }
		verify(exactly = 0) { exceptionHelper.reportException(any(), any(), any()) }
		verify(exactly = 0) { repo.updateStatusAvsenderAndAffecteduser(any()) }
	}

	private fun captureLogs(block: () -> Unit): List<ILoggingEvent> {
		val logger = LoggerFactory.getLogger(InnsendingService::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)
		try {
			block()
		} finally {
			logger.detachAppender(appender)
		}
		return appender.list.toList()
	}
}
