package no.nav.soknad.innsending.exceptions

import nl.altindag.log.LogCaptor
import no.nav.soknad.innsending.security.TokenValidationOutcome
import no.nav.soknad.innsending.security.TokenValidationResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.security.authorization.AuthorizationDeniedException
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Avvisning fra @PreAuthorize skal gi samme svar som token-support (#461, steg 3g)
class AccessDeniedResponseTest {

	private lateinit var mockMvc: MockMvc
	private lateinit var logCaptor: LogCaptor

	@BeforeEach
	fun setUp() {
		mockMvc = MockMvcBuilders
			.standaloneSetup(DenyingController())
			.setControllerAdvice(RestExceptionHandler())
			.build()
		logCaptor = LogCaptor.forClass(RestExceptionHandler::class.java)
	}

	@AfterEach
	fun tearDown() = logCaptor.close()

	@Test
	fun `denied access gives 403 forbidden`() {
		mockMvc.get("/avvist").andExpect {
			status { isForbidden() }
			jsonPath("$.errorCode") { value("errorCode.forbidden") }
			jsonPath("$.message") { value("Autorisering feilet") }
		}
	}

	@Test
	fun `denied access logs client identity from outcome without request data`() {
		val outcome = TokenValidationOutcome(TokenValidationResult.FORBIDDEN, "azure", "prod-gcp:flex:sykepengesoknad-backend")

		mockMvc.get("/avvist") {
			requestAttr(TokenValidationOutcome.ATTRIBUTE, outcome)
			contentType = MediaType.APPLICATION_JSON
			content = """{"brukerId":"12345678901"}"""
		}.andExpect {
			status { isForbidden() }
		}

		assertEquals(
			listOf(
				"Autorisering feilet ved kall til /avvist: AuthorizationDeniedException " +
					"(result=forbidden, issuer=azure, client=prod-gcp:flex:sykepengesoknad-backend)"
			),
			logCaptor.warnLogs,
		)
	}

	@Test
	fun `missing authentication also gives 403 forbidden`() {
		mockMvc.get("/uautentisert").andExpect {
			status { isForbidden() }
			jsonPath("$.errorCode") { value("errorCode.forbidden") }
		}
		assertTrue(logCaptor.errorLogs.isEmpty())
	}

	@RestController
	private class DenyingController {
		@GetMapping("/avvist", produces = [MediaType.APPLICATION_JSON_VALUE])
		fun deniedEndpoint(): String = throw AuthorizationDeniedException("Access Denied")

		@GetMapping("/uautentisert", produces = [MediaType.APPLICATION_JSON_VALUE])
		fun unauthenticatedEndpoint(): String = throw AuthenticationCredentialsNotFoundException("Ingen autentisering")
	}
}
