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
		if (ident.length != 11 || !ident.all { it in '0'..'9' }) {
			return false
		}

		val digits = IntArray(11) { ident[it] - '0' }
		val rawDay = digits[0] * 10 + digits[1]
		val rawMonth = digits[2] * 10 + digits[3]
		val yearTwoDigits = digits[4] * 10 + digits[5]
		val individualNumber = digits[6] * 100 + digits[7] * 10 + digits[8]

		val day = normalizeDay(rawDay) ?: return false
		val month = normalizeMonth(rawMonth) ?: return false

		if (!isValidCalendarDate(day, month, yearTwoDigits, individualNumber)) {
			return false
		}

		val expectedK1 = checkDigit(digits, WEIGHTS_K1) ?: return false
		if (digits[9] != expectedK1) {
			return false
		}

		val expectedK2 = checkDigit(digits, WEIGHTS_K2) ?: return false
		return digits[10] == expectedK2
	}

	private fun normalizeDay(rawDay: Int): Int? = when (rawDay) {
		in 1..31 -> rawDay
		in 41..71 -> rawDay - D_NUMBER_DAY_OFFSET
		else -> null
	}

	private fun normalizeMonth(rawMonth: Int): Int? = when (rawMonth) {
		in 1..12 -> rawMonth
		in 41..52 -> if (allowSynthetic) rawMonth - SYNTHETIC_MONTH_OFFSET_40 else null
		in 81..92 -> if (allowSynthetic) rawMonth - SYNTHETIC_MONTH_OFFSET_80 else null
		else -> null
	}

	private fun isValidCalendarDate(day: Int, month: Int, yearTwoDigits: Int, individualNumber: Int): Boolean {
		// 1900 was not a leap year whereas 2000 was; individual numbers below 500 denote the 1900s.
		val year = if (yearTwoDigits == 0 && individualNumber < 500) 1900 else 2000 + yearTwoDigits
		return try {
			LocalDate.of(year, month, day)
			true
		} catch (_: DateTimeException) {
			false
		}
	}

	private fun checkDigit(digits: IntArray, weights: IntArray): Int? {
		var sum = 0
		for (i in weights.indices) {
			sum += digits[i] * weights[i]
		}
		return when (val candidate = 11 - (sum % 11)) {
			11 -> 0
			10 -> null
			else -> candidate
		}
	}

	private companion object {
		const val D_NUMBER_DAY_OFFSET = 40
		const val SYNTHETIC_MONTH_OFFSET_40 = 40
		const val SYNTHETIC_MONTH_OFFSET_80 = 80

		val WEIGHTS_K1 = intArrayOf(3, 7, 6, 1, 8, 9, 4, 5, 2)
		val WEIGHTS_K2 = intArrayOf(5, 4, 3, 2, 7, 6, 5, 4, 3, 2)
	}
}
