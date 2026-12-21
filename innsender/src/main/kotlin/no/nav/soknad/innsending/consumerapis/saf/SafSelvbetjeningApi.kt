package no.nav.soknad.innsending.consumerapis.saf

import com.expediagroup.graphql.client.spring.GraphQLWebClient
import kotlinx.coroutines.runBlocking
import no.nav.soknad.innsending.consumerapis.HealthRequestInterface
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.saf.dto.ArkiverteSaker
import no.nav.soknad.innsending.consumerapis.saf.dto.Dokument
import no.nav.soknad.innsending.safselvbetjening.generated.HentDokumentOversikt
import no.nav.soknad.innsending.safselvbetjening.generated.enums.Journalposttype
import no.nav.soknad.innsending.safselvbetjening.generated.hentdokumentoversikt.DokumentInfo
import no.nav.soknad.innsending.safselvbetjening.generated.hentdokumentoversikt.Dokumentoversikt
import no.nav.soknad.innsending.util.dokumentsoknad.isUnauthenticatedSubmission
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service

@Service
@Profile("test | dev | prod")
@Qualifier("saf")
class SafSelvbetjeningApi(
	private val safSelvbetjeningGraphQLClient: GraphQLWebClient,
	private val externalCalls: ExternalCalls,
) : SafSelvbetjeningInterface, HealthRequestInterface {

	// Følgende liste er generert på basis av ulike temaer på søknader funnet i innsending-api sin database september 2025
	private val relevanteTema = listOf(
		"AAP",
		"AAR",
		"AGR",
		"BAR",
		"BID",
		"BIL",
		"DAG",
		"ENF",
		"ERS",
		"EYB",
		"EYO",
		"FAR",
		"FEI",
		"FOR",
		"FOS",
		"FRI",
		"FUL",
		"GEN",
		"GRA",
		"GRU",
		"HEL",
		"HJE",
		"IND",
		"KLL",
		"KON",
		"MED",
		"MOB",
		"OMS",
		"OPP",
		"PEN",
		"REH",
		"RPO",
		"SAK",
		"SER",
		"STO",
		"SUP",
		"SYK",
		"SYM",
		"TIL",
		"TRK",
		"TRY",
		"TSO",
		"TSR",
		"UFM",
		"UFO",
		"VEN",
		"YRA",
		"YRK"	)

	override fun ping(): String {
//		healthApi.ping()
		return "pong"
	}

	override fun isReady(): String {
		// Ikke implementert kall mot SAF for å sjekke om tjenesten er oppe.
		return "ok"
	}

	override fun isAlive(): String {
//		healthApi.isReady()
		return "ok"
	}


	override fun hentBrukersSakerIArkivet(brukerId: String): List<ArkiverteSaker> = runBlocking {
		val hentetDokumentoversikt = getSoknadsDataForPerson(brukerId)
		val dokumentoversikt = filtrerPaJournalposttypeAndTema(
			hentetDokumentoversikt,
			listOf(Journalposttype.I), relevanteTema
		)
		dokumentoversikt.journalposter
			.filterNot { it.kanal.isUnauthenticatedSubmission() }
			.map {
				ArkiverteSaker(
					it.eksternReferanseId, it.tittel ?: "", it.tema ?: "",
					it.relevanteDatoer.firstOrNull()?.dato, konverterTilDokumentListe(it.dokumenter ?: emptyList())
				)
			}
	}

	private fun konverterTilDokumentListe(dokumentInfo: List<DokumentInfo?>): List<Dokument> {
		if (dokumentInfo.isEmpty()) return emptyList()

		val hoveddokument = dokumentInfo.first()
		val vedlegg = dokumentInfo.drop(1)
		fun konverter(dokument: DokumentInfo?, type: String) =
			Dokument(KonverteringsUtility().brevKodeKontroll(dokument?.brevkode), dokument?.tittel ?: "", type)

		return listOf(konverter(hoveddokument, "Hoveddokument"))
			.plus(vedlegg.map { konverter(it, "Vedlegg") })
	}

	fun filtrerPaJournalposttypeAndTema(
		dokumentOversikt: Dokumentoversikt,
		journalposttyper: List<Journalposttype>, temaer: List<String>
	): Dokumentoversikt {
		return Dokumentoversikt(
			journalposter = dokumentOversikt.journalposter
				.filter { journalposttyper.contains(it.journalposttype) && temaer.contains(it.tema) }
		)
	}


	suspend fun getSoknadsDataForPerson(brukerId: String): Dokumentoversikt =
		externalCalls.callGraphQL(
			ExternalOperation.SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT,
			safSelvbetjeningGraphQLClient,
			HentDokumentOversikt(HentDokumentOversikt.Variables(brukerId)),
		).dokumentoversiktSelvbetjening
}
