package no.nav.soknad.innsending.repository.domain.enums

enum class AuthMode(val dbValue: String) {
	AUTHENTICATED("authenticated"),
	UNAUTHENTICATED("unauthenticated");

	companion object {
		fun fromDbValue(value: String): AuthMode =
			entries.firstOrNull { it.dbValue == value }
				?: throw IllegalArgumentException("Unknown auth_mode: $value")
	}
}
