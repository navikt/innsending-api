package no.nav.soknad.innsending.consumerapis.pdl

import com.expediagroup.graphql.client.spring.GraphQLWebClient
import com.expediagroup.graphql.client.types.GraphQLClientRequest
import kotlinx.coroutines.runBlocking
import no.nav.soknad.innsending.consumerapis.HealthRequestInterface
import no.nav.soknad.innsending.consumerapis.external.ExternalApp
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalGraphQLErrorException
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.pdl.dto.IdentDto
import no.nav.soknad.innsending.consumerapis.pdl.dto.PersonDto
import no.nav.soknad.innsending.pdl.generated.HentIdenter
import no.nav.soknad.innsending.pdl.generated.HentPerson
import no.nav.soknad.innsending.pdl.generated.PrefillData
import no.nav.soknad.innsending.supervision.InnsenderOperation
import no.nav.soknad.innsending.supervision.timer.Timed
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service

@Service
@Profile("test | dev | prod")
@Qualifier("pdl")
class PdlAPI(
	private val pdlGraphQLClient: GraphQLWebClient,
	private val externalCalls: ExternalCalls,
) : PdlInterface, HealthRequestInterface {

	private val logger = LoggerFactory.getLogger(javaClass)

	override fun ping(): String {
		return "pong"
	}

	override fun isReady(): String {
		// Ikke implementert kall mot PDL for å sjekke om tjenesten er oppe.
		return "ok"
	}

	override fun isAlive(): String {
		return "ok"
	}

	@Timed(operation = InnsenderOperation.PDL_HENT_PERSON_IDENTS)
	@Cacheable("hentPersonIdents")
	override fun hentPersonIdents(brukerId: String): List<IdentDto> = runBlocking {
		logger.info("Skal hente en personsidenter fra PDL")
		try {
			hentIdenter(brukerId).hentIdenter?.identer?.map { IdentDto(it.ident, it.gruppe.toString(), it.historisk) }
				?: listOf(IdentDto(brukerId, "FOLKEREGISTERIDENT", false))
		} catch (ex: Exception) {
			logger.warn(("Henting fra PDL feilet med ${ex.message}. Returnerer pålogget ident"))
			listOf(IdentDto(brukerId, "FOLKEREGISTERIDENT", false))
		}
	}

	@Timed(operation = InnsenderOperation.PDL_HENT_PERSON_DATA)
	override fun hentPersonData(brukerId: String): PersonDto? = runBlocking {
		try {
			hentPerson(brukerId).hentPerson?.navn?.map { PersonDto(brukerId, it.fornavn, it.mellomnavn, it.etternavn) }
				?.first()
		} catch (ex: Exception) {
			logger.warn(("Henting fra PDL feilet med ${ex.message}"))
			null
		}
	}


	@Cacheable("hentPerson")
	suspend fun hentPerson(ident: String): HentPerson.Result =
		execute("hent-person", HentPerson(HentPerson.Variables(ident)))

	@Timed(operation = InnsenderOperation.PDL_HENT_PREFILL_PERSON)
	@Cacheable("getPrefillPersonInfo")
	override suspend fun getPrefillPersonInfo(ident: String): PrefillData.Result? {
		logger.info("Skal hente en preutfyllingsinfo fra PDL")

		// Does not include historic data
		return try {
			execute("hent-prefill-data", PrefillData(PrefillData.Variables(ident, false)))
		} catch (exception: ExternalIntegrationException) {
			// Uten data fortsetter preutfyllingen uten persondata, som før. Andre feil går videre
			if ((exception.cause as? ExternalGraphQLErrorException)?.dataMissing == true) null else throw exception
		}
	}

	@Cacheable("hentIdenter")
	suspend fun hentIdenter(ident: String): HentIdenter.Result =
		execute("hent-identer", HentIdenter(HentIdenter.Variables(ident)))

	// Feil i GraphQL-svaret sjekkes inne i det målte kallet, så de telles som feil mot PDL og ikke som vellykkede kall
	private suspend fun <T : Any> execute(operation: String, request: GraphQLClientRequest<T>): T =
		externalCalls.callSuspend(ExternalApp.PDL, operation) {
			val response = pdlGraphQLClient.execute(request)
			val data = response.data
			val errors = response.errors.orEmpty()
			if (data == null || errors.isNotEmpty()) {
				throw ExternalGraphQLErrorException(
					codes = errors.mapNotNull { it.extensions?.get("code")?.toString() }.distinct(),
					dataMissing = data == null,
				)
			}
			data
		}

}
