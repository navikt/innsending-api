package no.nav.soknad.innsending.util.validators

import no.nav.soknad.innsending.exceptions.ErrorCode
import no.nav.soknad.innsending.exceptions.IllegalActionException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource

class PersonIdentValidatorTest {

	private val prodValidator = PersonIdentValidator(allowSynthetic = false)
	private val devValidator = PersonIdentValidator(allowSynthetic = true)

	private fun ident(day: String, month: String, year: String, individual: String, checkDigits: String): String =
		"$day$month$year$individual$checkDigits"

	@Test
	fun `accepts valid national identity numbers and D-numbers in both prod and dev`() {
		val validIdents = listOf(
			ident("15", "06", "99", "500", "32"), // FNR 15.06.1899
			ident("29", "02", "96", "500", "37"), // FNR leap day 29.02.1896
			ident("29", "02", "00", "500", "88"), // FNR leap day 29.02.2000
			ident("55", "06", "99", "500", "26"), // D-number 15.06.1899
		)

		validIdents.forEach { candidate ->
			assertTrue(prodValidator.isValid(candidate), "Prod validator must accept valid FNR/DNR")
			assertTrue(devValidator.isValid(candidate), "Dev validator must accept valid FNR/DNR")
		}
	}

	@Test
	fun `accepts 2032-type check digits in both prod and dev`() {
		val validIdents = listOf(
			ident("15", "06", "99", "500", "40"), // k1 remainder 1
			ident("15", "06", "99", "500", "59"), // k1 remainder 2
			ident("15", "06", "99", "500", "67"), // k1 remainder 3
			ident("55", "06", "99", "500", "34"), // D-number, k1 remainder 1
			ident("55", "06", "99", "500", "42"), // D-number, k1 remainder 2
			ident("55", "06", "99", "500", "50"), // D-number, k1 remainder 3
		)

		validIdents.forEach { candidate ->
			assertTrue(prodValidator.isValid(candidate), "Prod validator must accept 2032-type check digits")
			assertTrue(devValidator.isValid(candidate), "Dev validator must accept 2032-type check digits")
		}
	}

	@Test
	fun `assumes the 2000s for leap day because 2032-type identities do not encode the century`() {
		val leapDayWithIndividualNumberFrom1900s = ident("29", "02", "00", "100", "27")

		assertTrue(prodValidator.isValid(leapDayWithIndividualNumberFrom1900s))
		assertTrue(devValidator.isValid(leapDayWithIndividualNumberFrom1900s))
	}

	@Test
	fun `accepts synthetic test identities in dev and rejects them in prod`() {
		val syntheticIdents = listOf(
			ident("19", "87", "68", "981", "04"), // Skatteetaten synthetic +80 month, k1 = 0
			ident("15", "86", "90", "501", "10"), // Skatteetaten synthetic +80 month, k2 = 0
			ident("55", "86", "90", "500", "23"), // Skatteetaten synthetic +80 D-number
			ident("15", "46", "90", "500", "57"), // NAV synthetic +40 month
			ident("55", "46", "90", "500", "40"), // NAV synthetic +40 D-number
			ident("15", "92", "90", "500", "18"), // Skatteetaten synthetic +80 month 92, December
		)

		syntheticIdents.forEach { candidate ->
			assertTrue(devValidator.isValid(candidate), "Dev validator must accept synthetic identity")
			assertFalse(prodValidator.isValid(candidate), "Prod validator must reject synthetic identity")
		}
	}

	@ParameterizedTest
	@ValueSource(
		strings = [
			"",
			"1234567890",      // 10 digits
			"123456789012",    // 12 digits
			"1234567890123",   // 13-digit actor ID
			" 19876898104",    // leading space
			"19876898104 ",    // trailing space
			"198768 9810",     // internal space
			"1987689810a",     // non-digit
			"١٩٨٧٦٨٩٨١٠٤",     // non-ASCII digits
			"15069950031",     // wrong k2
			"15069950075",     // k1 remainder 4, outside the 2032 range 0-3
			"15069950024",     // k1 remainder 10, outside the 2032 range 0-3
			"31049950058",     // 31 April (valid mod11, invalid calendar date)
			"30029650086",     // 30 February (valid mod11, invalid calendar date)
			"29029550016",     // 29 February 1895 (non-leap year, valid mod11)
			"31849050055",     // 31 April with +80 synthetic month (valid mod11, invalid date)
			"15219050000",     // NPID month 21 (valid mod11, unsupported)
			"00019950026",     // day 00
			"32019950017",     // day 32
			"40019950281",     // day 40 (below D-number range)
			"72019950000",     // day 72 (above D-number range)
			"15009950092",     // month 00
			"15139950000",     // month 13
			"15409050007",     // NAV synthetic month 40 gives month 00
			"15539050025",     // NAV synthetic month 53 gives month 13
			"15939050008",     // Skatteetaten synthetic month 93 gives month 13
		],
	)
	fun `rejects invalid person identities in both prod and dev`(invalidIdent: String) {
		assertFalse(prodValidator.isValid(invalidIdent))
		assertFalse(devValidator.isValid(invalidIdent))
	}

	@Test
	fun `requireValid throws IllegalActionException without leaking submitted value`() {
		val invalid = "12345678901"

		val exception = assertThrows<IllegalActionException> {
			prodValidator.requireValid(invalid)
		}

		assertEquals(ErrorCode.ILLEGAL_ARGUMENT, exception.errorCode)
		assertFalse(exception.message.contains(invalid), "Error message must never echo submitted identity")
	}

	@Test
	fun `application yaml disables synthetic person identities in prod and enables them in dev and test`() {
		assertEquals(false, resolveAllowSyntheticForProfile("prod"))
		assertEquals(true, resolveAllowSyntheticForProfile("dev"))
		assertEquals(true, resolveAllowSyntheticForProfile("test"))
		assertEquals(true, resolveAllowSyntheticForProfile("local"))
		assertEquals(true, resolveAllowSyntheticForProfile("endtoend"))
	}

	private fun resolveAllowSyntheticForProfile(profile: String): Boolean {
		val loader = YamlPropertySourceLoader()
		val sources = loader.load("application", ClassPathResource("application.yml"))
		val env = StandardEnvironment()
		env.setActiveProfiles(profile)
		// Apply matching documents in declaration order so later profile-specific sections override defaults.
		sources.forEach { source ->
			val activation = source.getProperty("spring.config.activate.on-profile") as? String
			if (activation == null || env.acceptsProfiles(org.springframework.core.env.Profiles.of(activation))) {
				env.propertySources.addFirst(source)
			}
		}
		return env.getRequiredProperty("personident.allow-synthetic", Boolean::class.java)
	}
}
