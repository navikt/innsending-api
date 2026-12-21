package no.nav.soknad.innsending.consumerapis.texas

import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.token.AccessTokenProvider
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * Henter token fra Texas-sidecaren:
 * - maskintoken (Entra ID client credentials) via NAIS_TOKEN_ENDPOINT
 * - TokenX-utveksling av innbyggerens token via NAIS_TOKEN_EXCHANGE_ENDPOINT
 *
 * Texas cacher tokenene selv, så klienten har ingen egen cache. Ved forbigående feil prøver klienten én gang til
 * gjennom [ExternalCalls].
 * Feil blir [TokenServiceUnavailableException] uten respons-body og uten cause, slik at verken
 * innbyggerens token eller tokenet fra Texas kan havne i logger gjennom en melding eller stacktrace.
 */
class TexasTokenClient(
	private val restClient: RestClient,
	private val tokenEndpoint: String,
	private val exchangeEndpoint: String,
	private val externalCalls: ExternalCalls,
	private val retryWait: Duration = ExternalCalls.DEFAULT_RETRY_WAIT,
) : AccessTokenProvider {

	override fun getMachineToken(target: String): String =
		fetchToken(
			operation = ExternalOperation.TEXAS_TOKEN,
			endpoint = tokenEndpoint,
			identityProvider = ENTRA_ID,
			target = target,
			body = mapOf("identity_provider" to ENTRA_ID, "target" to target),
		)

	override fun exchangeUserToken(target: String, userToken: String): String =
		fetchToken(
			operation = ExternalOperation.TEXAS_EXCHANGE,
			endpoint = exchangeEndpoint,
			identityProvider = TOKENX,
			target = target,
			body = mapOf("identity_provider" to TOKENX, "target" to target, "user_token" to userToken),
		)

	private fun fetchToken(
		operation: ExternalOperation,
		endpoint: String,
		identityProvider: String,
		target: String,
		body: Map<String, String>,
	): String {
		val context = "for identity_provider=$identityProvider target=$target"
		return executeTexasCall(
			externalCalls = externalCalls,
			restClient = restClient,
			operation = operation,
			endpoint = endpoint,
			identityProvider = identityProvider,
			target = target,
			body = body,
			retryWait = retryWait,
			context = context,
		) { response ->
			val token = response?.get("access_token")
			if (token !is String || token.isBlank()) {
				throw InvalidTexasResponseException("Svaret fra Texas manglet access_token $context")
			}
			token
		}
	}

	private companion object {
		const val ENTRA_ID = "entra_id"
		const val TOKENX = "tokenx"
	}
}
