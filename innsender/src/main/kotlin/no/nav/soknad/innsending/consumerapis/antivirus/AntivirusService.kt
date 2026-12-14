package no.nav.soknad.innsending.consumerapis.antivirus

import no.nav.soknad.innsending.supervision.InnsenderMetrics
import no.nav.soknad.innsending.supervision.InnsenderOperation
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.core.ParameterizedTypeReference

@Service
@Profile("dev | prod")
class AntivirusService(private val antivirusRestClient: RestClient, private val innsenderMetrics: InnsenderMetrics) :
	AntivirusInterface {

	private val logger = LoggerFactory.getLogger(javaClass)

	val responseType = object: ParameterizedTypeReference<List<ScanResult>>() {}


	override fun scan(file: ByteArray): AntivirusScanResult {
		val startTime = System.currentTimeMillis()
		logger.info("Starter scanning av dokument for virus")

		val histogramTimer = innsenderMetrics.startOperationHistogramLatency(InnsenderOperation.VIRUS_SCAN.name)
		try {
			val response =
				antivirusRestClient
					.put()
					.uri("/api/v2/scan")
					.body(file)
					.exchange { _, response ->
						if (response.statusCode.isError) {
							val error = if (response.statusCode.isSameCodeAs(HttpStatus.SERVICE_UNAVAILABLE)) {
								runCatching { response.bodyTo(responseType)?.firstOrNull()?.error }.getOrNull()
							} else null
							logger.error(
								"Feil ved scanning for virus av dokument ({}): {}",
								response.statusCode,
								error.orEmpty().ifBlank { "ukjent årsak" },
							)
							return@exchange null
						}
						response.bodyTo(responseType) ?: emptyList()
					}


			logger.info("Virus scanning brukte ${System.currentTimeMillis() - startTime}ms på å fullføre")

			if (response == null) {
				return AntivirusScanResult.ERROR
			}

			if (response.size != 1) {
				logger.error("Feil størrelse på responsen fra virus scan")
				return AntivirusScanResult.ERROR
			}

			logger.info("Antivirus respons: $response")

			val (filename, result, virus, error) = response.first()

			return when (result) {
				ClamAvResult.OK -> AntivirusScanResult.OK
				ClamAvResult.ERROR -> {
					logger.error("$filename kunne ikke skannes for virus: ${error.orEmpty().ifBlank { "ukjent årsak" }}")
					AntivirusScanResult.ERROR
				}
				ClamAvResult.FOUND -> {
					logger.warn("$filename har virus: ${virus.orEmpty().ifBlank { "ukjent virus" }}")
					AntivirusScanResult.FOUND
				}

			}
		} catch (ex: RestClientException) {
			logger.error("Feil ved kall til antivirus", ex)
			return AntivirusScanResult.ERROR
		} finally {
			innsenderMetrics.endOperationHistogramLatency(histogramTimer)

		}
	}
}
