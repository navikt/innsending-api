package no.nav.soknad.innsending.repository.domain.utils

import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter
import no.nav.soknad.innsending.repository.domain.enums.AuthMode

@Converter(autoApply = true)
class AuthModeAttributeConverter : AttributeConverter<AuthMode, String> {
	override fun convertToDatabaseColumn(attribute: AuthMode?): String =
		requireNotNull(attribute) { "auth_mode cannot be null" }.dbValue

	override fun convertToEntityAttribute(dbData: String?): AuthMode =
		AuthMode.fromDbValue(requireNotNull(dbData) { "auth_mode cannot be null" })
}
