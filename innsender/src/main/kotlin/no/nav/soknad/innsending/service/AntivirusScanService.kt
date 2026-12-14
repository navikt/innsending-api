package no.nav.soknad.innsending.service

import no.nav.soknad.innsending.consumerapis.antivirus.AntivirusInterface
import no.nav.soknad.innsending.consumerapis.antivirus.AntivirusScanResult
import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import no.nav.soknad.innsending.exceptions.ServiceUnavailableException
import no.nav.soknad.innsending.service.fillager.FileStorageNamespace
import no.nav.soknad.innsending.supervision.InnsenderMetrics
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AntivirusScanService(
	private val antivirus: AntivirusInterface,
	private val innsenderMetrics: InnsenderMetrics,
) {
	private val logger = LoggerFactory.getLogger(javaClass)

	fun scanSynchronously(
		namespace: FileStorageNamespace,
		fileContent: ByteArray,
		innsendingsId: UUID,
		attachmentId: String,
	) {
		val outcome = scan(fileContent)
		registerResult(namespace, AntivirusScanMode.SYNCHRONOUS, outcome.metricResult)

		when (outcome) {
			ScanOutcome.Clean ->
				logger.info("$innsendingsId: Antiviruskontroll bestått for vedlegg $attachmentId")

			ScanOutcome.VirusFound -> {
				logger.warn("$innsendingsId: Antiviruskontroll fant virus for vedlegg $attachmentId")
				throw IllegalActionException(
					message = "Opplasting feilet. Filen inneholder virus",
					errorCode = ErrorCode.VIRUS_SCAN_FAILED,
				)
			}

			is ScanOutcome.Failed -> {
				if (outcome.cause != null) {
					logger.warn("$innsendingsId: Antiviruskontroll kastet feil for vedlegg $attachmentId", outcome.cause)
				} else {
					logger.warn("$innsendingsId: Antiviruskontroll mislyktes for vedlegg $attachmentId")
				}
				throw ServiceUnavailableException(
					message = "Opplasting feilet. Antiviruskontroll er midlertidig utilgjengelig",
					cause = outcome.cause,
					errorCode = ErrorCode.TEMPORARILY_UNAVAILABLE,
				)
			}
		}
	}

	@Async
	fun scanAsynchronously(
		namespace: FileStorageNamespace,
		fileContent: ByteArray,
		innsendingsId: UUID,
		attachmentId: String,
		fileId: String,
	) {
		val outcome = scan(fileContent)
		registerResult(namespace, AntivirusScanMode.ASYNCHRONOUS, outcome.metricResult)

		when (outcome) {
			ScanOutcome.Clean ->
				logger.info("$innsendingsId: Asynkron antiviruskontroll bestått for vedlegg $attachmentId (fileId=$fileId)")

			ScanOutcome.VirusFound ->
				logger.warn("$innsendingsId: Asynkron antiviruskontroll fant virus for vedlegg $attachmentId (fileId=$fileId)")

			is ScanOutcome.Failed -> {
				if (outcome.cause != null) {
					logger.warn(
						"$innsendingsId: Asynkron antiviruskontroll kastet feil for vedlegg $attachmentId (fileId=$fileId)",
						outcome.cause,
					)
				} else {
					logger.warn("$innsendingsId: Asynkron antiviruskontroll mislyktes for vedlegg $attachmentId (fileId=$fileId)")
				}
			}
		}
	}

	private fun scan(fileContent: ByteArray): ScanOutcome =
		try {
			when (antivirus.scan(fileContent)) {
				AntivirusScanResult.OK -> ScanOutcome.Clean
				AntivirusScanResult.FOUND -> ScanOutcome.VirusFound
				AntivirusScanResult.ERROR -> ScanOutcome.Failed()
			}
		} catch (ex: Exception) {
			ScanOutcome.Failed(cause = ex)
		}

	private fun registerResult(
		namespace: FileStorageNamespace,
		mode: AntivirusScanMode,
		result: AntivirusScanResult,
	) {
		innsenderMetrics.incAntivirusScanCounter(namespace.value, mode.value, result.metricValue)
	}

	private sealed interface ScanOutcome {
		val metricResult: AntivirusScanResult

		data object Clean : ScanOutcome {
			override val metricResult = AntivirusScanResult.OK
		}

		data object VirusFound : ScanOutcome {
			override val metricResult = AntivirusScanResult.FOUND
		}

		data class Failed(val cause: Exception? = null) : ScanOutcome {
			override val metricResult = AntivirusScanResult.ERROR
		}
	}
}
