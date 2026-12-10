package no.nav.soknad.innsending.consumerapis.antivirus

data class ScanResult(
	val filename: String,
	val result: ClamAvResult,
	val virus: String? = null,
	val error: String? = null,
)

enum class ClamAvResult {
	FOUND, OK, ERROR
}
