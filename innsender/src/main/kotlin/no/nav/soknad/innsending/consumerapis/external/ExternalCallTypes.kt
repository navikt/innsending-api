package no.nav.soknad.innsending.consumerapis.external

enum class ExternalApp(val tag: String) {
	PDL("pdl-api"),
	ARENA("arena-api"),
}

enum class ExternalCallOutcome(val tag: String) {
	SUCCESS("success"),
	CLIENT_ERROR("client_error"),
	FAILURE("failure"),
}

enum class ExternalFailureType(val tag: String) {
	NONE("none"),
	CONNECTION("connection"),
	TIMEOUT("timeout"),
	HTTP_4XX("http_4xx"),
	HTTP_5XX("http_5xx"),
	GRAPHQL_ERROR("graphql_error"),
	UNKNOWN("unknown"),
}

class ExternalIntegrationException(
	val app: ExternalApp,
	val operation: String,
	val outcome: ExternalCallOutcome,
	val failureType: ExternalFailureType,
	val httpStatus: Int?,
	cause: Throwable?,
) : RuntimeException(
	"Kall til ${app.tag} feilet: $operation (${failureType.tag}${httpStatus?.let { ", $it" } ?: ""})",
	cause
)

// Bærer bare feilkoder i fast format, fordi meldingene fra appen kan inneholde personopplysninger
class ExternalGraphQLErrorException(
	codes: List<String>,
	val dataMissing: Boolean,
) : RuntimeException() {
	val codes: List<String> = codes.map { if (validCode.matches(it)) it else "annen" }.distinct().take(5)

	override val message: String
		get() = "GraphQL-svar med feil (koder: ${codes.ifEmpty { listOf("ingen") }.joinToString()}, data mangler: $dataMissing)"

	private companion object {
		val validCode = Regex("^[a-z_]{1,40}$")
	}
}
