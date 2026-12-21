package no.nav.soknad.innsending.consumerapis.soknadsmottaker

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.arkivering.soknadsmottaker.api.HealthApi
import no.nav.soknad.arkivering.soknadsmottaker.infrastructure.Serializer
import no.nav.soknad.innsending.config.RestConfig
import no.nav.soknad.innsending.consumerapis.HealthRequestInterface
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.model.DokumentSoknadDto
import no.nav.soknad.innsending.model.VedleggDto
import no.nav.soknad.innsending.model.VisningsType
import no.nav.soknad.innsending.util.logging.CombinedLogger
import no.nav.soknad.innsending.util.mapping.translate
import no.nav.soknad.innsending.util.maskerFnr
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import java.time.Duration

@Service
@Profile("dev | prod | endtoend")
@Qualifier("mottaker")
class MottakerAPI(
	private val restConfig: RestConfig,
	@Qualifier("soknadsmottakerRestClient") soknadsmottakerRestClient: RestClient,
	private val externalCalls: ExternalCalls,
	@Value("\${retry.soknadsmottaker.delay-ms:500}") private val retryDelayMs: Long = 500,
) : MottakerInterface, HealthRequestInterface {

	private val logger = LoggerFactory.getLogger(javaClass)
	private val combinedLogger = CombinedLogger(logger)

	private val innsendingLoggedInMottakerApi: no.nav.soknad.arkivering.soknadsmottaker.api.LoggedInSoknadApi
	private val innsendingNoLoggedInMottakerApi: no.nav.soknad.arkivering.soknadsmottaker.api.NologinSoknadApi
	private val healthApi: HealthApi

	init {
		Serializer.jacksonObjectMapper.registerModule(JavaTimeModule())

		innsendingLoggedInMottakerApi = no.nav.soknad.arkivering.soknadsmottaker.api.LoggedInSoknadApi(soknadsmottakerRestClient)
		innsendingNoLoggedInMottakerApi = no.nav.soknad.arkivering.soknadsmottaker.api.NologinSoknadApi(soknadsmottakerRestClient)
		healthApi = HealthApi(restConfig.soknadsMottakerHost)
	}

	override fun isReady(): String {
		try {
			healthApi.isReady()
		} catch (e: Exception) {
			logger.warn("Kall for å sjekke om soknadsmottaker er oppe feiler med ${e.message}")
		}
		return "ok"
	}

	override fun isAlive(): String {
		healthApi.isAlive()
		return "ok"
	}

	override fun ping(): String {
		healthApi.isAlive()
		return "pong"
	}

	override fun sendInnSoknad(
		soknadDto: DokumentSoknadDto,
		vedleggsListe: List<VedleggDto>,
		avsenderDto: AvsenderDto,
		brukerDto: BrukerDto?,
		grantUserDigitalAccess: Boolean?,
	) {
		val innsending = translate(soknadDto, vedleggsListe, avsenderDto, brukerDto, grantUserDigitalAccess)
		val nologin = soknadDto.visningsType == VisningsType.nologin
		val mode = if (nologin) "nologin" else "loggedin"
		combinedLogger.log(
			"${soknadDto.innsendingsId}: klar til å sende inn ($mode)\n${maskerFnr(innsending)}\ntil ${restConfig.soknadsMottakerHost}",
			brukerDto?.id ?: avsenderDto.id ?: avsenderDto.navn ?: "NN"
		)
		externalCalls.callWithRetry(
			operation = ExternalOperation.SOKNADSMOTTAKER_SEND_SOKNAD,
			retries = MAX_RETRIES,
			wait = Duration.ofMillis(retryDelayMs),
			multiplier = RETRY_MULTIPLIER,
			retryableStatuses = RETRYABLE_HTTP_STATUSES,
		) {
			if (nologin) {
				innsendingNoLoggedInMottakerApi.nologinSubmission(innsending, innsending.innsendingsId)
			} else {
				innsendingLoggedInMottakerApi.loggedInSubmission(innsending, innsending.innsendingsId)
			}
		}
		logger.info("${soknadDto.innsendingsId}: sendt inn ($mode)")
	}

	private companion object {
		const val MAX_RETRIES = 3
		const val RETRY_MULTIPLIER = 2.0
		val RETRYABLE_HTTP_STATUSES = setOf(500, 502, 503, 504)
	}

}
