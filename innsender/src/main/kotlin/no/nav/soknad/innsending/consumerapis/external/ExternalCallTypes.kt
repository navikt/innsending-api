package no.nav.soknad.innsending.consumerapis.external

// Verdiene brukes som labels i metrikker og som felter i loggen. Se docs/adr/0001-monitorering-av-eksterne-integrasjoner.md
enum class ExternalApp(val tag: String) {
	PDL("pdl-api"),
	ARENA("arena-api"),
}

enum class ExternalCallOutcome(val tag: String) {
	SUCCESS("success"),

	// Forventet 4xx-svar, for eksempel at personen ikke finnes. Skal ikke gi varsel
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

// Kastes når et GraphQL-svar har errors eller mangler data. Bærer bare feilkodene, ikke meldingene, som kan inneholde personopplysninger
class ExternalGraphQLErrorException(
	codes: List<String>,
	val dataMissing: Boolean,
) : RuntimeException() {
	// Kodene kommer fra appen vi kaller. Vi beholder bare korte koder i fast format, så meldingen ikke kan bære andre verdier
	val codes: List<String> = codes.map { if (validCode.matches(it)) it else "annen" }.distinct().take(5)

	override val message: String
		get() = "GraphQL-svar med feil (koder: ${codes.ifEmpty { listOf("ingen") }.joinToString()}, data mangler: $dataMissing)"

	private companion object {
		val validCode = Regex("^[a-z_]{1,40}$")
	}
}
