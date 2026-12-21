package no.nav.soknad.innsending.consumerapis.external

enum class ExternalApp(
	val tag: String,
	val redactExceptionMessages: Boolean = false,
	val expectedClientErrors: Set<Int> = DEFAULT_EXPECTED_CLIENT_ERRORS,
) {
	PDL("pdl-api"),
	ARENA("arena-api"),
	KODEVERK("kodeverk-api"),
	KONTOREGISTER("sokos-kontoregister-person"),
	SAF_SELVBETJENING("safselvbetjening"),
	SOKNADSMOTTAKER("soknadsmottaker"),
	UPLOAD_CONVERT_TO_PDF("upload-convert-to-pdf"),
	TEXAS("texas", redactExceptionMessages = true, expectedClientErrors = emptySet()),
}

internal val DEFAULT_EXPECTED_CLIENT_ERRORS = setOf(400, 404, 409, 422)

enum class ExternalOperation(val app: ExternalApp, val tag: String) {
	PDL_HENT_PERSON(ExternalApp.PDL, "hent-person"),
	PDL_HENT_IDENTER(ExternalApp.PDL, "hent-identer"),
	PDL_HENT_PREFILL_DATA(ExternalApp.PDL, "hent-prefill-data"),
	ARENA_HENT_MAALGRUPPER(ExternalApp.ARENA, "hent-maalgrupper"),
	ARENA_HENT_AKTIVITETER(ExternalApp.ARENA, "hent-aktiviteter"),
	ARENA_HENT_AKTIVITETER_DAGLIGREISE(ExternalApp.ARENA, "hent-aktiviteter-dagligreise"),
	KODEVERK_HENT_BETYDNINGER(ExternalApp.KODEVERK, "hent-betydninger"),
	KONTOREGISTER_HENT_AKTIV_KONTO(ExternalApp.KONTOREGISTER, "hent-aktiv-konto"),
	SAF_SELVBETJENING_HENT_DOKUMENTOVERSIKT(ExternalApp.SAF_SELVBETJENING, "hent-dokumentoversikt"),
	SOKNADSMOTTAKER_SEND_SOKNAD(ExternalApp.SOKNADSMOTTAKER, "send-soknad"),
	SOKNADSMOTTAKER_OPPRETT_BRUKERNOTIFIKASJON(ExternalApp.SOKNADSMOTTAKER, "opprett-brukernotifikasjon"),
	SOKNADSMOTTAKER_AVSLUTT_BRUKERNOTIFIKASJON(ExternalApp.SOKNADSMOTTAKER, "avslutt-brukernotifikasjon"),
	UPLOAD_CONVERT_TO_PDF_KONVERTER_TIL_PDF(ExternalApp.UPLOAD_CONVERT_TO_PDF, "konverter-til-pdf"),
	UPLOAD_CONVERT_TO_PDF_MERGE_PDF(ExternalApp.UPLOAD_CONVERT_TO_PDF, "merge-pdf"),
	TEXAS_TOKEN(ExternalApp.TEXAS, "token"),
	TEXAS_EXCHANGE(ExternalApp.TEXAS, "exchange"),
	TEXAS_INTROSPECT(ExternalApp.TEXAS, "introspect"),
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
	val operation: ExternalOperation,
	val outcome: ExternalCallOutcome,
	val failureType: ExternalFailureType,
	val httpStatus: Int?,
	cause: Throwable?,
) : RuntimeException(
	"Kall til ${operation.app.tag} feilet: ${operation.tag} (${failureType.tag}${httpStatus?.let { ", $it" } ?: ""})",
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

class ExternalRetriesExhaustedException(
	val retries: Long,
	override val cause: Throwable,
) : RuntimeException(cause)
