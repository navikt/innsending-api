package no.nav.soknad.innsending.consumerapis.texas

import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalFailureType
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.exceptions.utils.causeChain
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import java.time.Duration

internal class InvalidTexasResponseException(override val message: String) : RuntimeException(message)

internal fun <T> executeTexasCall(
	externalCalls: ExternalCalls,
	restClient: RestClient,
	operation: ExternalOperation,
	endpoint: String,
	identityProvider: String,
	target: String? = null,
	body: Map<String, String>,
	retryWait: Duration,
	context: String,
	parse: (Map<*, *>?) -> T,
): T {
	var httpStatus: Int? = null
	var invalidResponseMessage: String? = null
	return try {
		externalCalls.callWithRetry(
			operation = operation,
			wait = retryWait,
			extraFailureFields = { failure ->
				buildMap {
					put("identity_provider", identityProvider)
					if (target != null) put("target", target)
					if (httpStatus != null) put("http_status", httpStatus)
					if (failure is InvalidTexasResponseException) {
						put("reason", failure.message)
						put("exception_types", emptyList<String>())
					} else {
						put("exception_types", failure.causeChain(MAX_EXCEPTION_TYPES).map { it.javaClass.name })
					}
				}
			},
		) {
			httpStatus = null
			invalidResponseMessage = null
			val response = restClient.post()
				.uri(endpoint)
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				// Observer status før konvertering. Standardhåndteringen av HTTP-feil er uendret.
				.onStatus({ !it.isError }) { _, response -> httpStatus = response.statusCode.value() }
				.body(Map::class.java)
			try {
				parse(response)
			} catch (e: InvalidTexasResponseException) {
				invalidResponseMessage = e.message
				throw e
			}
		}
	} catch (e: ExternalIntegrationException) {
		throw TokenServiceUnavailableException(errorMessage(e, invalidResponseMessage, context))
	}
}

private fun errorMessage(
	e: ExternalIntegrationException,
	invalidResponseMessage: String?,
	context: String,
): String = when {
	invalidResponseMessage != null -> invalidResponseMessage
	e.httpStatus != null -> "Texas svarte ${e.httpStatus} $context"
	e.failureType == ExternalFailureType.CONNECTION || e.failureType == ExternalFailureType.TIMEOUT ->
		"Fikk ikke kontakt med Texas $context (${e.failureType.tag})"

	else -> "Ugyldig svar fra Texas $context (${e.failureType.tag})"
}

private const val MAX_EXCEPTION_TYPES = 4
