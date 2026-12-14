package no.nav.soknad.innsending.util.validators

import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.DateTimeException
import java.time.LocalDate

@Component
class PersonIdentValidator(
	@Value("\${personident.allow-synthetic:false}")
	private val allowSynthetic: Boolean = false,
) {
	fun requireValid(ident: String, fieldName: String = "brukerId") {
		if (!isValid(ident)) {
			throw IllegalActionException(
				message = "$fieldName må være et gyldig fødselsnummer eller D-nummer",
				errorCode = ErrorCode.ILLEGAL_ARGUMENT,
			)
		}
	}

	fun isValid(ident: String): Boolean {
		if (!ident.matches(ELEVEN_DIGITS)) {
			return false
		}

		var date = ident.substring(0, 6)

		if (isDNumber(ident)) {
			date = (date[0].digitToInt() - D_NUMBER_DAY_DIGIT_OFFSET).toString() + date.substring(1)
		}

		if (allowSynthetic) {
			date = removeSyntheticMonthOffset(date)
		}

		return isValidDate(date) && hasValidCheckDigits(ident)
	}

	private fun isDNumber(ident: String): Boolean = ident[0].digitToInt() in D_NUMBER_FIRST_DIGITS

	private fun removeSyntheticMonthOffset(date: String): String {
		val monthDigit = date[2].digitToInt()
		val offset = when (monthDigit) {
			in NAV_SYNTHETIC_MONTH_DIGITS -> NAV_SYNTHETIC_MONTH_DIGIT_OFFSET
			in SKATTEETATEN_SYNTHETIC_MONTH_DIGITS -> SKATTEETATEN_SYNTHETIC_MONTH_DIGIT_OFFSET
			else -> 0
		}
		return date.substring(0, 2) + (monthDigit - offset) + date.substring(3)
	}

	private fun isValidDate(date: String): Boolean {
		val day = date.substring(0, 2).toInt()
		val month = date.substring(2, 4).toInt()
		val year = ASSUMED_CENTURY + date.substring(4, 6).toInt()
		return try {
			LocalDate.of(year, month, day)
			true
		} catch (_: DateTimeException) {
			false
		}
	}

	private fun hasValidCheckDigits(ident: String): Boolean {
		val digits = ident.map { it.digitToInt() }

		val weightedK1 = WEIGHTS_K1.indices.sumOf { digits[it] * WEIGHTS_K1[it] }
		if ((weightedK1 + digits[9]) % 11 !in VALID_K1_REMAINDERS) {
			return false
		}

		val weightedK2 = WEIGHTS_K2.indices.sumOf { digits[it] * WEIGHTS_K2[it] }
		return (weightedK2 + digits[10]) % 11 == VALID_K2_REMAINDER
	}

	private companion object {
		val ELEVEN_DIGITS = Regex("^\\d{11}$")

		val D_NUMBER_FIRST_DIGITS = 4..7
		const val D_NUMBER_DAY_DIGIT_OFFSET = 4

		val NAV_SYNTHETIC_MONTH_DIGITS = 4..5
		const val NAV_SYNTHETIC_MONTH_DIGIT_OFFSET = 4
		val SKATTEETATEN_SYNTHETIC_MONTH_DIGITS = 8..9
		const val SKATTEETATEN_SYNTHETIC_MONTH_DIGIT_OFFSET = 8

		const val ASSUMED_CENTURY = 2000

		val WEIGHTS_K1 = intArrayOf(3, 7, 6, 1, 8, 9, 4, 5, 2)
		val WEIGHTS_K2 = intArrayOf(5, 4, 3, 2, 7, 6, 5, 4, 3, 2)
		val VALID_K1_REMAINDERS = 0..3
		const val VALID_K2_REMAINDER = 0
	}
}
