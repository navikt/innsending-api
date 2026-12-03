package no.nav.soknad.innsending.rest.ekstern

import ch.qos.logback.classic.Logger as LogbackLogger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.ninjasquad.springmockk.MockkSpyBean
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.soknad.arkivering.soknadsmottaker.model.SoknadRef
import no.nav.soknad.innsending.ApplicationTest
import no.nav.soknad.innsending.consumerapis.pdl.PdlInterface
import no.nav.soknad.innsending.consumerapis.pdl.dto.IdentDto
import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.RestExceptionHandler
import no.nav.soknad.innsending.model.*
import no.nav.soknad.innsending.repository.SoknadRepository
import no.nav.soknad.innsending.repository.VedleggRepository
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import no.nav.soknad.innsending.repository.domain.models.ApplicationOwner
import no.nav.soknad.innsending.service.RepositoryUtils
import no.nav.soknad.innsending.util.testpersonid
import no.nav.soknad.innsending.utils.ApiWebClient
import no.nav.soknad.innsending.utils.ApplicationTestRepository
import no.nav.soknad.innsending.utils.TokenGenerator
import no.nav.soknad.innsending.utils.awaitNotification
import no.nav.soknad.innsending.utils.builders.SoknadDbDataTestBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.util.AopTestUtils
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.*
import java.time.LocalDateTime
import kotlin.test.assertNull


class InternInitiertOppgaverTest: ApplicationTest() {

	@Autowired
	lateinit var mockOAuth2Server: MockOAuth2Server

	@MockkSpyBean
	lateinit var pdlInterface: PdlInterface

	@Autowired
	lateinit var repo: RepositoryUtils

	@Autowired
	private lateinit var soknadRepository: SoknadRepository

	@Autowired
	private lateinit var vedleggRepository: VedleggRepository

	@Autowired
	private lateinit var storedApplications: ApplicationTestRepository

	@LocalServerPort
	var serverPort: Int = 0

	private var testApi: ApiWebClient? = null
	private val api: ApiWebClient
		get() = testApi!!

	@BeforeEach
	fun setup() {
		testApi = ApiWebClient(webTestClient, serverPort, mockOAuth2Server)
		clearAllMocks()
		vedleggRepository.deleteAll()
		soknadRepository.deleteAll()
	}

	@ParameterizedTest(name = "source owner present: {0}")
	@ValueSource(booleans = [true, false])
	fun `Azure task uses explicit user when another user has a newer application`(ownerPresent: Boolean) {
		val brukerId = secondSyntheticPersonId
		val skjemanr = "NAV 55-00.60"
		val sourceOwner = if (ownerPresent) ApplicationOwner.person(testpersonid) else null
		val pdl = AopTestUtils.getUltimateTargetObject<PdlInterface>(pdlInterface)
		every { pdl.hentPersonIdents(any()) } answers {
			listOf(IdentDto(firstArg(), "FOLKEREGISTERIDENT", false))
		}
		// REST cannot create a source with a different stored owner or a historical SQL NULL owner.
		val ownApplication = repo.lagreSoknad(
			SoknadDbDataTestBuilder(
				brukerId = brukerId,
				skjemanr = skjemanr,
				status = SoknadsStatus.Innsendt,
				innsendtdato = LocalDateTime.now().minusDays(2),
			).build().copy(owner = sourceOwner)
		)
		repo.lagreSoknad(
			SoknadDbDataTestBuilder(
				brukerId = testpersonid,
				skjemanr = skjemanr,
				status = SoknadsStatus.Innsendt,
				innsendtdato = LocalDateTime.now().minusDays(1),
			).build()
		)

		val vedlegg = listOf("W1")
		val vedleggsListe = vedlegg.map { InnsendtVedleggDto(vedleggsnr = it, tittel = "Tittel$it", url = null) }
		val oppgave = EksternEttersendingsOppgave(
			brukerId = brukerId,
			skjemanr = skjemanr,
			sprak = "nb_NO",
			tema = "BID",
			tittel = "Avtale om barnebidrag",
			koblesTilEksisterendeSoknad = true,
			vedleggsListe = vedleggsListe
		)
		val response = api.createEttersendingsOppgave(oppgave)

		assertNotNull(response)
		assertEquals(HttpStatus.CREATED, response.statusCode)
		val ettersending = response.body!!
		val stored = repo.hentSoknadDb(ettersending.innsendingsId!!)
		assertEquals(brukerId, stored.brukerid)
		assertEquals(ownApplication.innsendingsid, stored.ettersendingsid)
		val listed = api.oppgaveHentSoknaderForSkjemanr(skjemanr, brukerId, null, null)
		assertEquals(HttpStatus.OK, listed.statusCode)
		val fetched = listed.body!!.single { it.innsendingsId == ettersending.innsendingsId }
		assertTrue(fetched.brukerId == brukerId, "The task must retain the request user, not the owner")
		assertEquals(true, fetched.erNavOpprettet)
		val notification = notificationPublisher.awaitNotification(ettersending.innsendingsId!!)
		assertTrue(notification.soknadRef.personId == brukerId, "Notifications must retain the request recipient, not the owner")
		assertEquals(ownApplication.innsendingsid, notification.soknadRef.groupId)
		// Owner is not exposed through REST. Inspect only this internal field in the database.
		val storedOwner = storedApplications.findBySubmissionId(ettersending.innsendingsId!!)
		assertTrue(storedOwner.owner == sourceOwner, "The supplementary application must inherit the source owner")
		assertEquals(sourceOwner == null, storedOwner.ownerIsSqlNull)
	}

	@Test
	fun `happy case create task`() {
		val brukerId = testpersonid
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr)

		assertEquals(brukerId, soknadDto.brukerId)
		assertEquals(skjemanr, soknadDto.skjemanr)
		val notification = notificationPublisher.awaitNotification(soknadDto.innsendingsId!!)
		assertTrue(notification.soknadRef.personId == brukerId, "Notifications must use the explicit request user")
		// Owner is not exposed through REST. Inspect only this internal field in the database.
		val stored = storedApplications.findBySubmissionId(soknadDto.innsendingsId!!)
		assertTrue(stored.owner == ApplicationOwner.person(brukerId), "The task owner must match the request user")
		assertEquals(false, stored.ownerIsSqlNull)
	}

	@Test
	fun `happy case also creates oppgave  notification`() {
		// Given
		val brukerId = testpersonid
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"

		// When
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr)

		// Then
		val notication = notificationPublisher.awaitNotification(soknadDto.innsendingsId!!)
		assertEquals(true, notication.soknadRef.erSystemGenerert)
		assertTrue(notication.soknadRef.erEttersendelse)
		assertEquals(soknadDto.innsendingsId, notication.soknadRef.innsendingId)
		assertEquals(soknadDto.innsendingsId, notication.soknadRef.groupId)
		assertNull(notication.brukernotifikasjonInfo.utsettSendingTil)
	}


	@Test
	fun `happy case also creates utkast notification`() {
		// Given
		val brukerId = testpersonid
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"

		// When
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr, brukernotifikasjonstype = BrukernotifikasjonsType.utkast )

		// Then
		val notication = notificationPublisher.awaitNotification(soknadDto.innsendingsId!!)
		assertEquals(false, notication.soknadRef.erSystemGenerert)
		assertTrue(notication.soknadRef.erEttersendelse)
		assertEquals(soknadDto.innsendingsId, notication.soknadRef.innsendingId)
		assertEquals(soknadDto.innsendingsId, notication.soknadRef.groupId)
		assertNull(notication.brukernotifikasjonInfo.utsettSendingTil)
	}


	@Test
	fun `happy case delete application`() {
		val brukerId = testpersonid
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr)

		val response = api.eksternOppgaveSlett(soknadDto.innsendingsId!! )

		assertNotNull(response)
		assertEquals(HttpStatus.OK, response.statusCode)

		val noticationSlot = slot<SoknadRef>()
		verify(exactly = 1) { notificationPublisher.avsluttBrukernotifikasjon(capture(noticationSlot)) }
		assertEquals(soknadDto.innsendingsId, noticationSlot.captured.innsendingId)
	}

	@Test
	fun `Not found delete application`() {
		val brukerId = testpersonid
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr)

		val response = api.eksternOppgaveSlettFail("12345" )

		assertNotNull(response)
		assertEquals(HttpStatus.NOT_FOUND, response.statusCode)
	}


	@Test
	fun `happy case hent soknader`() {
		val brukerId = testpersonid
		val brukerId2 = secondSyntheticPersonId
		val vedlegg = listOf("W1", "W2")
		val skjemanr = "NAV 55-00.60"
		val skjemanr2 = "NAV 04-02.01"

		// Given
		val soknadDto = opprettSoknad(brukerId, vedlegg, skjemanr)
		val soknadDto2 = opprettSoknad(brukerId, vedlegg, skjemanr2)
		val soknadDto3 = opprettSoknad(brukerId2, vedlegg, skjemanr)

		// When
		val response = api.oppgaveHentSoknaderForSkjemanr(skjemanr, brukerId, listOf(SoknadType.ettersendelse), "nav-call-id" )

		// Then
		assertNotNull(response)
		assertEquals(HttpStatus.OK, response.statusCode)

		val list = response.body
		assertEquals(1, list?.size)
		assertEquals(brukerId, list?.get(0)?.brukerId)
	}

	@Test
	fun `create and lookup accept valid national identity number, D-number and synthetic test identities`() {
		val validIdentities = listOf(
			"${"15"}${"06"}${"99"}${"500"}${"32"}", // FNR 15.06.1899
			"${"55"}${"06"}${"99"}${"500"}${"26"}", // D-number 15.06.1899
			testpersonid,                          // Dolly +80 synthetic
			"${"15"}${"46"}${"90"}${"500"}${"57"}", // +40 synthetic
		)
		val skjemanr = "NAV 55-00.60"

		validIdentities.forEach { brukerId ->
			val created = opprettSoknad(brukerId, listOf("W1"), skjemanr)
			val lookup = api.oppgaveHentSoknaderForSkjemanr(skjemanr, brukerId, listOf(SoknadType.ettersendelse), null)

			assertEquals(HttpStatus.OK, lookup.statusCode)
			assertEquals(1, lookup.body?.count { it.innsendingsId == created.innsendingsId })
		}
	}

	@ParameterizedTest
	@ValueSource(strings = ["12345678901", "31049950058", "1234567890123", "198768 9810", ""])
	fun `create rejects invalid person identity with HTTP 400 without side effects or logging submitted value`(invalidIdent: String) {
		val logs = captureOrdinaryLogs()
		try {
			val response = api.createEttersendingsOppgaveError(taskRequest(invalidIdent))

			assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
			val error = response.body
			assertNotNull(error)
			assertEquals(ErrorCode.ILLEGAL_ARGUMENT.code, error!!.errorCode)
			if (invalidIdent.isNotBlank()) {
				assertFalse(error.message.orEmpty().contains(invalidIdent), "Error response must not echo submitted identity")
				assertTrue(
					logs.list.none { it.formattedMessage.contains(invalidIdent) },
					"Ordinary logs must not contain submitted identity",
				)
			}
			assertEquals(0, soknadRepository.count())
			verify(exactly = 0) { notificationPublisher.opprettBrukernotifikasjon(any()) }
		} finally {
			detachLogAppender(logs)
		}
	}

	@ParameterizedTest
	@ValueSource(strings = ["12345678901", "31049950058", "1234567890123", "198768 9810", ""])
	fun `lookup rejects invalid person identity with HTTP 400 without logging submitted value`(invalidIdent: String) {
		val logs = captureOrdinaryLogs()
		try {
			val response = api.oppgaveHentSoknaderForSkjemanrError("NAV 55-00.60", invalidIdent)

			assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
			val error = response.body
			assertNotNull(error)
			assertEquals(ErrorCode.ILLEGAL_ARGUMENT.code, error!!.errorCode)
			if (invalidIdent.isNotBlank()) {
				assertFalse(error.message.orEmpty().contains(invalidIdent), "Error response must not echo submitted identity")
				assertTrue(
					logs.list.none { it.formattedMessage.contains(invalidIdent) },
					"Ordinary logs must not contain submitted identity",
				)
			}
		} finally {
			detachLogAppender(logs)
		}
	}

	@Test
	fun `unauthorized create and lookup with invalid person identity return HTTP 403 before validation`() {
		val tokenXToken = TokenGenerator(mockOAuth2Server).lagTokenXToken()

		listOf(null, tokenXToken).forEach { token ->
			val createResponse = api.createEttersendingsOppgaveError(taskRequest("invalid-ident"), token = token)
			assertEquals(HttpStatus.FORBIDDEN, createResponse.statusCode)
			assertEquals("errorCode.forbidden", createResponse.body?.errorCode)

			val lookupResponse = api.oppgaveHentSoknaderForSkjemanrError("NAV 55-00.60", "invalid-ident", token = token)
			assertEquals(HttpStatus.FORBIDDEN, lookupResponse.statusCode)
			assertEquals("errorCode.forbidden", lookupResponse.body?.errorCode)
		}
	}

	private fun taskRequest(
		brukerId: String,
		vedlegg: List<String> = listOf("W1"),
		skjemanr: String = "NAV 55-00.60",
		brukernotifikasjonstype: BrukernotifikasjonsType? = null,
	) = EksternEttersendingsOppgave(
		brukerId = brukerId,
		skjemanr = skjemanr,
		sprak = "nb_NO",
		tema = "BID",
		tittel = "Avtale om barnebidrag",
		brukernotifikasjonstype = brukernotifikasjonstype,
		koblesTilEksisterendeSoknad = false,
		vedleggsListe = vedlegg.map { InnsendtVedleggDto(vedleggsnr = it, tittel = "Tittel$it", url = null) },
	)

	private fun captureOrdinaryLogs(): ListAppender<ILoggingEvent> {
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		listOf(
			LoggerFactory.getLogger(InternInitiertOppgaver::class.java),
			LoggerFactory.getLogger(RestExceptionHandler::class.java),
		).filterIsInstance<LogbackLogger>().forEach { it.addAppender(appender) }
		return appender
	}

	private fun detachLogAppender(appender: ListAppender<ILoggingEvent>) {
		listOf(
			LoggerFactory.getLogger(InternInitiertOppgaver::class.java),
			LoggerFactory.getLogger(RestExceptionHandler::class.java),
		).filterIsInstance<LogbackLogger>().forEach { it.detachAppender(appender) }
		appender.stop()
	}

	private fun opprettSoknad(brukerId: String, vedlegg: List<String>, skjemanr: String, brukernotifikasjonstype: BrukernotifikasjonsType? = null): DokumentSoknadDto {
		val response = api.createEttersendingsOppgave(taskRequest(brukerId, vedlegg, skjemanr, brukernotifikasjonstype))

		assertNotNull(response)
		assertEquals(HttpStatus.CREATED, response.statusCode)
		val opprettetSoknaddto = response.body
		assertEquals(true, opprettetSoknaddto?.erNavOpprettet)
		return response.body!!
	}

	private companion object {
		const val secondSyntheticPersonId = "15869050110"
	}


}
