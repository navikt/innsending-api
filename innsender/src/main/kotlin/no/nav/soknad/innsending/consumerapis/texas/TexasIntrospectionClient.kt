package no.nav.soknad.innsending.consumerapis.texas

import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.consumerapis.token.IntrospectionResult
import no.nav.soknad.innsending.consumerapis.token.TokenIntrospector
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.security.TokenIssuer
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * Validerer innkommende token hos Texas-sidecaren via NAIS_TOKEN_INTROSPECTION_ENDPOINT (#461).
 *
 * Texas svarer `active: true` med claimene når tokenet er gyldig for appen, og `active: false` med en feilmelding
 * ellers. Feilmeldingen tas ikke vare på, fordi vi ikke kontrollerer hva den inneholder. Feil i kallet blir
 * [TokenServiceUnavailableException] uten respons-body og uten cause, slik at tokenet aldri havner i logger.
 * Ved forbigående feil prøver klienten én gang til gjennom [ExternalCalls].
 */
class TexasIntrospectionClient(
	private val restClient: RestClient,
	private val introspectionEndpoint: String,
	private val externalCalls: ExternalCalls,
	private val retryWait: Duration = ExternalCalls.DEFAULT_RETRY_WAIT,
) : TokenIntrospector {

	override fun introspect(issuer: TokenIssuer, token: String): IntrospectionResult {
		val identityProvider = identityProvider(issuer)
		val description = "identity_provider=$identityProvider"
		return executeTexasCall(
			externalCalls = externalCalls,
			restClient = restClient,
			operation = ExternalOperation.TEXAS_INTROSPECT,
			endpoint = introspectionEndpoint,
			identityProvider = identityProvider,
			body = mapOf("identity_provider" to identityProvider, "token" to token),
			retryWait = retryWait,
			context = "på introspeksjon for $description",
		) { response ->
			if (response == null) {
				throw InvalidTexasResponseException("Tomt svar fra Texas på introspeksjon for $description")
			}
			val claims = response.entries.associate { (name, value) -> name.toString() to value }
			when (claims["active"]) {
				true -> IntrospectionResult(active = true, claims = claims - setOf("active", "error"))
				false -> IntrospectionResult(active = false, claims = emptyMap())
				else -> throw InvalidTexasResponseException("Svaret fra Texas manglet active for $description")
			}
		}
	}

	// Texas sitt navn på utstederen
	private fun identityProvider(issuer: TokenIssuer) = when (issuer) {
		TokenIssuer.TOKENX -> "tokenx"
		TokenIssuer.AZURE -> "entra_id"
	}
}
