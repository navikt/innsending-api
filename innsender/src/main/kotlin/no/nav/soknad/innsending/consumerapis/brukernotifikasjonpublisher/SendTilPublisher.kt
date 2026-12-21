package no.nav.soknad.innsending.consumerapis.brukernotifikasjonpublisher

import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import no.nav.soknad.arkivering.soknadsmottaker.api.CancelNotificationApi
import no.nav.soknad.arkivering.soknadsmottaker.api.HealthApi
import no.nav.soknad.arkivering.soknadsmottaker.api.NewNotificationApi
import no.nav.soknad.arkivering.soknadsmottaker.infrastructure.Serializer.jacksonObjectMapper
import no.nav.soknad.arkivering.soknadsmottaker.model.AddNotification
import no.nav.soknad.arkivering.soknadsmottaker.model.SoknadRef
import no.nav.soknad.innsending.config.RestConfig
import no.nav.soknad.innsending.consumerapis.HealthRequestInterface
import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import java.time.Duration

@Service
@Profile("dev | prod")
@Qualifier("notifikasjon")
class SendTilPublisher(
	private val restConfig: RestConfig,
	@Qualifier("soknadsmottakerRestClient") soknadsmottakerRestClient: RestClient,
	private val externalCalls: ExternalCalls,
	@Value("\${retry.brukernotifikasjon.delay-ms:5000}") private val retryDelayMs: Long = 5000,
) : PublisherInterface, HealthRequestInterface {

	private val logger = LoggerFactory.getLogger(javaClass)

	private val notificationPublisherApi: NewNotificationApi
	private val cancelNotificationPublisherApi: CancelNotificationApi
	private val healthApi: HealthApi

	init {
		jacksonObjectMapper.registerModule(JavaTimeModule())
		notificationPublisherApi = NewNotificationApi(soknadsmottakerRestClient)
		cancelNotificationPublisherApi = CancelNotificationApi(soknadsmottakerRestClient)
		healthApi = HealthApi(restConfig.soknadsMottakerHost)
	}

	override fun avsluttBrukernotifikasjon(soknadRef: SoknadRef) {
		externalCalls.callWithRetry(
			operation = ExternalOperation.SOKNADSMOTTAKER_AVSLUTT_BRUKERNOTIFIKASJON,
			retries = MAX_RETRIES,
			wait = Duration.ofMillis(retryDelayMs),
			multiplier = RETRY_MULTIPLIER,
			retryableStatuses = RETRYABLE_HTTP_STATUSES,
		) {
			cancelNotificationPublisherApi.cancelNotification(soknadRef)
		}
	}

	override fun opprettBrukernotifikasjon(nyNotifikasjon: AddNotification) {
		logger.info("Send melding til ${restConfig.soknadsMottakerHost} for publisering av Brukernotifikasjon for ${nyNotifikasjon.soknadRef.innsendingId}")
		externalCalls.callWithRetry(
			operation = ExternalOperation.SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON,
			retries = MAX_RETRIES,
			wait = Duration.ofMillis(retryDelayMs),
			multiplier = RETRY_MULTIPLIER,
			retryableStatuses = RETRYABLE_HTTP_STATUSES,
		) {
			notificationPublisherApi.newNotification(nyNotifikasjon)
		}
	}

	override fun isReady(): String {
		try {
			healthApi.isReady()
		} catch (e: Exception) {
			logger.warn(
				"Kall mot ${restConfig.soknadsMottakerHost} for å sjekke om publisher for brukernotifikasjoner er oppe, feiler",
				e
			)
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

	private companion object {
		const val MAX_RETRIES = 5
		const val RETRY_MULTIPLIER = 2.0
		val RETRYABLE_HTTP_STATUSES = setOf(500, 502, 503, 504)
	}
}
