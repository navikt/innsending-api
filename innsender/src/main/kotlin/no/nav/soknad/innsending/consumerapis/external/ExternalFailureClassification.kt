package no.nav.soknad.innsending.consumerapis.external

import no.nav.soknad.innsending.exceptions.utils.causeChain
import no.nav.soknad.innsending.exceptions.utils.isDecodingFailure
import no.nav.soknad.innsending.exceptions.utils.isTimeout
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.springframework.web.reactive.function.client.WebClientResponseException
import reactor.netty.http.client.PrematureCloseException
import java.io.IOException

internal data class ExternalFailureClassification(
	val outcome: ExternalCallOutcome,
	val failureType: ExternalFailureType,
	val httpStatus: Int? = null,
)

private val expectedGraphQLErrorCodes = setOf("not_found", "bad_request")

// Alle kombinasjoner classify og et vellykket kall kan gi. ExternalCallMetrics initialiserer disse med 0
internal val possibleOutcomes: List<Pair<ExternalCallOutcome, ExternalFailureType>> =
	listOf(ExternalCallOutcome.SUCCESS to ExternalFailureType.NONE) +
		(ExternalFailureType.entries - ExternalFailureType.NONE).map { ExternalCallOutcome.FAILURE to it } +
		listOf(ExternalFailureType.HTTP_4XX, ExternalFailureType.GRAPHQL_ERROR).map { ExternalCallOutcome.CLIENT_ERROR to it }

internal fun classify(
	exception: Throwable,
	expectedClientErrors: Set<Int> = DEFAULT_EXPECTED_CLIENT_ERRORS,
): ExternalFailureClassification {
	if (exception is ExternalGraphQLErrorException) {
		val expected = exception.codes.isNotEmpty() && exception.codes.all { it in expectedGraphQLErrorCodes }
		val outcome = if (expected) ExternalCallOutcome.CLIENT_ERROR else ExternalCallOutcome.FAILURE
		return ExternalFailureClassification(outcome, ExternalFailureType.GRAPHQL_ERROR)
	}

	val status = when (exception) {
		is RestClientResponseException -> exception.statusCode.value()
		is WebClientResponseException -> exception.statusCode.value()
		else -> null
	}
	if (status != null) {
		return when (status) {
			in expectedClientErrors ->
				ExternalFailureClassification(ExternalCallOutcome.CLIENT_ERROR, ExternalFailureType.HTTP_4XX, status)

			in 400..499 -> ExternalFailureClassification(ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_4XX, status)
			in 500..599 -> ExternalFailureClassification(ExternalCallOutcome.FAILURE, ExternalFailureType.HTTP_5XX, status)
			else -> ExternalFailureClassification(ExternalCallOutcome.FAILURE, ExternalFailureType.UNKNOWN, status)
		}
	}

	val chain = exception.causeChain()
	val failureType = when {
		// Brudd mens svaret leses kan komme innpakket i en decoding-feil
		chain.any { it is PrematureCloseException } -> ExternalFailureType.CONNECTION
		// Jackson 2-feil arver fra IOException, men er ugyldige svar og ikke nettverksfeil
		chain.any { it.isDecodingFailure() } -> ExternalFailureType.UNKNOWN
		chain.any { it.isTimeout() } -> ExternalFailureType.TIMEOUT
		chain.any { it is IOException || it is ResourceAccessException || it is WebClientRequestException } ->
			ExternalFailureType.CONNECTION

		else -> ExternalFailureType.UNKNOWN
	}
	return ExternalFailureClassification(ExternalCallOutcome.FAILURE, failureType)
}
