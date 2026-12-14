package no.nav.soknad.innsending.security

import no.nav.soknad.innsending.security.Access.AZURE
import no.nav.soknad.innsending.security.Access.AZURE_ADMIN
import no.nav.soknad.innsending.security.Access.AZURE_NOLOGIN
import no.nav.soknad.innsending.security.Access.AZURE_OPPGAVE
import no.nav.soknad.innsending.security.Access.CITIZEN
import no.nav.soknad.innsending.security.Access.TOKENX
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

// Reglene er de samme som @ProtectedWithClaims i token-support håndhevet før migreringen (#461)
class AccessTest {

	// Identitet er med som standard, så testene under handler om acr
	private fun tokenX(vararg claims: Pair<String, Any?>) =
		Access.authoritiesFor(TokenIssuer.TOKENX, mapOf("pid" to "12345678901") + mapOf(*claims))
	private fun azure(vararg claims: Pair<String, Any?>) = Access.authoritiesFor(TokenIssuer.AZURE, mapOf(*claims))

	@Test
	fun `TokenX with a high level gives citizen access`() {
		assertEquals(setOf(TOKENX, CITIZEN), tokenX("acr" to "Level4"))
		assertEquals(setOf(TOKENX, CITIZEN), tokenX("acr" to "idporten-loa-high"))
	}

	@Test
	fun `TokenX without a high level gives no citizen access`() {
		assertEquals(setOf(TOKENX), tokenX("acr" to "idporten-loa-substantial"))
		assertEquals(setOf(TOKENX), tokenX("acr" to "Level3"))
		assertEquals(setOf(TOKENX), tokenX())
		assertEquals(setOf(TOKENX), tokenX("acr" to null))
		// Store og små bokstaver teller, som i token-support
		assertEquals(setOf(TOKENX), tokenX("acr" to "level4"))
	}

	@Test
	fun `TokenX without both pid and sub gives no citizen access`() {
		assertEquals(setOf(TOKENX), tokenX("acr" to "Level4", "pid" to null))
		assertEquals(setOf(TOKENX, CITIZEN), tokenX("acr" to "Level4", "pid" to null, "sub" to "12345678901"))
		// Feil type på pid avvises senere med 401 av identitetsoppslaget, som før migreringen
		assertEquals(setOf(TOKENX, CITIZEN), tokenX("acr" to "Level4", "pid" to listOf("12345678901")))
	}

	@Test
	fun `TokenX claims never give Azure authorities`() {
		assertEquals(
			setOf(TOKENX, CITIZEN),
			tokenX(
				"acr" to "Level4",
				"scp" to "admin-access defaultaccess",
				"roles" to listOf("nologin-access", "oppgave-access"),
				"idtyp" to "app",
			),
		)
		assertEquals(
			setOf(TOKENX, CITIZEN),
			tokenX("acr" to "Level4", "roles" to listOf("oppgave-access"), "idtyp" to "app"),
		)
	}

	@Test
	fun `Azure gives admin only with the exact scope string`() {
		assertEquals(setOf(AZURE, AZURE_ADMIN), azure("scp" to "admin-access defaultaccess"))
		assertEquals(setOf(AZURE), azure("scp" to "defaultaccess admin-access"))
		assertEquals(setOf(AZURE), azure("scp" to "admin-access defaultaccess annet"))
		assertEquals(setOf(AZURE), azure("scp" to "defaultaccess"))
		assertEquals(setOf(AZURE), azure())
	}

	@Test
	fun `Azure gives nologin only for app tokens with the nologin role and no scp`() {
		assertEquals(setOf(AZURE, AZURE_NOLOGIN), azure("idtyp" to "app", "roles" to listOf("nologin-access")))
		assertEquals(setOf(AZURE, AZURE_NOLOGIN), azure("idtyp" to "app", "roles" to listOf("annen", "nologin-access")))
		assertEquals(setOf(AZURE, AZURE_NOLOGIN), azure("idtyp" to "app", "roles" to "nologin-access"))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to listOf("annen")))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to emptyList<String>()))
		assertEquals(setOf(AZURE), azure("roles" to listOf("nologin-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to "user", "roles" to listOf("nologin-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to listOf("nologin-access"), "scp" to "defaultaccess"))
	}

	@Test
	fun `Azure gives oppgave only for app tokens with the oppgave role and no scp`() {
		assertEquals(setOf(AZURE, AZURE_OPPGAVE), azure("idtyp" to "app", "roles" to listOf("oppgave-access")))
		assertEquals(setOf(AZURE, AZURE_OPPGAVE), azure("idtyp" to "app", "roles" to listOf("annen", "oppgave-access")))
		assertEquals(setOf(AZURE, AZURE_OPPGAVE), azure("idtyp" to "app", "roles" to "oppgave-access"))
		assertEquals(setOf(AZURE, AZURE_OPPGAVE), azure("idtyp" to "app", "roles" to listOf("oppgave-access"), "scp" to null))
	}

	@Test
	fun `Azure denies oppgave when role is missing or token is delegated`() {
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to listOf("annen")))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to emptyList<String>()))
		assertEquals(setOf(AZURE), azure("idtyp" to "app"))
		assertEquals(setOf(AZURE), azure("roles" to listOf("oppgave-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to "user", "roles" to listOf("oppgave-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to "APP", "roles" to listOf("oppgave-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to listOf("app"), "roles" to listOf("oppgave-access")))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to listOf("oppgave-access"), "scp" to "defaultaccess"))
		assertEquals(setOf(AZURE), azure("idtyp" to "app", "roles" to listOf("oppgave-access"), "scp" to ""))
	}

	@Test
	fun `Azure claims never give citizen access`() {
		assertEquals(setOf(AZURE), azure("acr" to "Level4"))
	}
}
