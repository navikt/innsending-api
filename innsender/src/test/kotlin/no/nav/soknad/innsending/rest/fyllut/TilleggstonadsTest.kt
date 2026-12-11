package no.nav.soknad.innsending.rest.fyllut

import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import com.github.tomakehurst.wiremock.http.Fault
import com.ninjasquad.springmockk.MockkBean
import io.mockk.every
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.soknad.innsending.ApplicationTest
import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.model.AktivitetEndepunkt
import no.nav.soknad.innsending.model.MaalgruppeType
import no.nav.soknad.innsending.service.FilService
import no.nav.soknad.innsending.service.KodeverkService
import no.nav.soknad.innsending.service.RepositoryUtils
import no.nav.soknad.innsending.service.SoknadService
import no.nav.soknad.innsending.utils.ApiWebClient
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpStatus
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TilleggstonadsTest : ApplicationTest() {

	var testApi: ApiWebClient? = null
	val api: ApiWebClient
		get() = testApi!!

	val postnummerMap = mapOf(
		"7950" to "ABELVÆR",
		"3812" to "AKKERHAUGEN",
		"5575" to "AKSDAL",
		"7318" to "AGDENES",
	)

	@MockkBean
	lateinit var kodeverkService: KodeverkService

	@Autowired
	lateinit var soknadService: SoknadService

	@Autowired
	lateinit var repo: RepositoryUtils

	@Autowired
	lateinit var filService: FilService

	@Autowired
	lateinit var mockOAuth2Server: MockOAuth2Server

	@LocalServerPort
	var serverPort: Int = 0

	@BeforeEach
	fun setup() {
		testApi = ApiWebClient(webTestClient, serverPort, mockOAuth2Server)
		every { kodeverkService.getPoststed(any()) } answers { postnummerMap[firstArg()] }
	}

	@Test
	fun `Should return aktiviteter from Arena`() {
		// When
		val response = api.getAktiviteter(AktivitetEndepunkt.aktivitet)

		// Then
		assertTrue(response != null)
		assertEquals(200, response.statusCode.value())

		val aktivitet = response.body?.first()
		assertTrue(aktivitet != null)
		assertEquals(MaalgruppeType.NEDSARBEVN, aktivitet.maalgruppe?.maalgruppetype)
		assertEquals("Person med nedsatt arbeidsevne pga. sykdom", aktivitet.maalgruppe?.maalgruppenavn)
		assertEquals("130892484", aktivitet.aktivitetId)
		assertEquals("ARBTREN", aktivitet.aktivitetstype)
		assertEquals("Arbeidstrening", aktivitet.aktivitetsnavn)
		assertEquals("2020-05-04", aktivitet.periode.fom.toString())
		assertEquals("2023-06-30", aktivitet.periode.tom.toString())
		assertEquals(5, aktivitet.antallDagerPerUke)
		assertEquals(100, aktivitet.prosentAktivitetsdeltakelse)
		assertEquals("FULLF", aktivitet.aktivitetsstatus)
		assertEquals("Fullført", aktivitet.aktivitetsstatusnavn)
		assertEquals(true, aktivitet.erStoenadsberettigetAktivitet)
		assertEquals(false, aktivitet.erUtdanningsaktivitet)
		assertEquals("MOELV BIL & CARAVAN AS", aktivitet.arrangoer)
		assertNull(aktivitet.saksinformasjon)
	}

	@Test
	fun `Should return daglig reise aktiviteter from Arena`() {
		// When
		val response = api.getAktiviteter(AktivitetEndepunkt.dagligreise)

		// Then
		assertTrue(response != null)
		assertEquals(200, response.statusCode.value())

		val aktivitet = response.body!!.first()
		val vedtaksinformasjon = aktivitet.saksinformasjon!!.vedtaksinformasjon!![0]
		val betalingsplan1 = vedtaksinformasjon.betalingsplan!![0]
		val betalingsplan2 = vedtaksinformasjon.betalingsplan!![1]

		assertEquals(MaalgruppeType.NEDSARBEVN, aktivitet.maalgruppe?.maalgruppetype)
		assertEquals("Person med nedsatt arbeidsevne pga. sykdom", aktivitet.maalgruppe?.maalgruppenavn)
		assertEquals("130892484", aktivitet.aktivitetId)
		assertEquals("ARBTREN", aktivitet.aktivitetstype)
		assertEquals("Arbeidstrening", aktivitet.aktivitetsnavn)
		assertEquals("2020-05-04", aktivitet.periode.fom.toString())
		assertEquals("2023-06-30", aktivitet.periode.tom.toString())
		assertEquals(5, aktivitet.antallDagerPerUke)
		assertEquals(100, aktivitet.prosentAktivitetsdeltakelse)
		assertEquals("FULLF", aktivitet.aktivitetsstatus)
		assertEquals("Fullført", aktivitet.aktivitetsstatusnavn)
		assertEquals(true, aktivitet.erStoenadsberettigetAktivitet)
		assertEquals(false, aktivitet.erUtdanningsaktivitet)
		assertEquals("MOELV BIL & CARAVAN AS", aktivitet.arrangoer)
		assertEquals("12837895", aktivitet.saksinformasjon?.saksnummerArena)
		assertEquals("TSR", aktivitet.saksinformasjon?.sakstype)

		assertEquals("34359921", vedtaksinformasjon.vedtakId)
		assertEquals(63, vedtaksinformasjon.dagsats)
		assertEquals("2020-06-06", vedtaksinformasjon.periode.fom.toString())
		assertEquals("2020-12-31", vedtaksinformasjon.periode.tom.toString())
		assertEquals(false, vedtaksinformasjon.trengerParkering)

		assertEquals("14514540", betalingsplan1.betalingsplanId)
		assertEquals(315, betalingsplan1.beloep)
		assertEquals("2020-06-06", betalingsplan1.utgiftsperiode.fom.toString())
		assertEquals("2020-06-12", betalingsplan1.utgiftsperiode.tom.toString())
		assertEquals("480716180", betalingsplan1.journalpostId)

		assertEquals("14514541", betalingsplan2.betalingsplanId)
		assertEquals(315, betalingsplan2.beloep)
		assertEquals("2020-06-13", betalingsplan2.utgiftsperiode.fom.toString())
		assertEquals("2020-06-19", betalingsplan2.utgiftsperiode.tom.toString())
		assertEquals("480716180", betalingsplan2.journalpostId)

	}


	@Test
	fun `Should return correct prefill-data from Arena (maalgruppe)`() {
		// Given
		val properties = "sokerMaalgruppe"

		// When
		val response = api.getPrefillData(properties)

		// Then
		assertTrue(response != null)
		assertEquals(200, response.statusCode.value())
		assertEquals(MaalgruppeType.NEDSARBEVN, response.body?.sokerMaalgruppe?.maalgruppetype)
		assertEquals("Person med nedsatt arbeidsevne pga. sykdom", response.body?.sokerMaalgruppe?.maalgruppenavn)
	}

	@Test
	fun `Should return prefill-data without maalgruppe when Arena responds with 503`() {
		// Given
		wireMock.stubFor(
			get(urlPathMatching("/arena-api/api/v1/maalgrupper.*")).atPriority(1)
				.willReturn(aResponse().withStatus(503).withBody("Tekniske problemer"))
		)

		// When
		val response = api.getPrefillData("sokerMaalgruppe")

		// Then
		assertEquals(200, response.statusCode.value())
		assertNull(response.body?.sokerMaalgruppe)
	}

	@Test
	fun `Should return 503 from aktiviteter when the connection to Arena is reset while fetching aktiviteter`() {
		// Given
		wireMock.stubFor(
			get(urlPathMatching("/arena-api/api/v1/tilleggsstoenad/aktiviteter.*")).atPriority(1)
				.willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
		)

		// When
		val response = api.getAktiviteterResponse(AktivitetEndepunkt.aktivitet)

		// Then
		response
			.assertHttpStatus(HttpStatus.SERVICE_UNAVAILABLE)
			.assertErrorCode(ErrorCode.TEMPORARILY_UNAVAILABLE)
	}

}
