package no.nav.soknad.innsending.config

import org.junit.jupiter.api.Test
import org.springframework.boot.bootstrap.DefaultBootstrapContext
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.DefaultResourceLoader
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileConfigurationTest {

	@Test
	fun `dev profile imports nais config and keeps dev-specific pool size and preprod urls`() {
		val env = loadEnvironment(
			profiles = listOf("dev"),
			props = naisEnvVars("https://www.intern.dev.nav.no/sendinn", "https://fyllut-preprod.intern.dev.nav.no/fyllut"),
		)

		assertEquals("3", env.getProperty("spring.datasource.hikari.maximum-pool-size"))
		assertEquals("20000", env.getProperty("spring.datasource.hikari.connection-timeout"))
		assertEquals("https://texas.local/introspect", env.getProperty("texas.introspection-endpoint"))

		val restConfig = bind<RestConfig>(env, "restconfig")
		assertTrue("preprodIntern" in restConfig.sendinn.urls)
		assertTrue("preprodIntern" in restConfig.fyllut.urls)
		assertEquals("https://www.intern.dev.nav.no/sendinn", restConfig.sendinn.urls["default"])
		assertCommonConfigBindings(env)
	}

	@Test
	fun `prod profile imports nais config with prod pool size and only default urls`() {
		val env = loadEnvironment(
			profiles = listOf("prod"),
			props = naisEnvVars("https://www.nav.no/sendinn", "https://www.nav.no/fyllut"),
		)

		assertEquals("12", env.getProperty("spring.datasource.hikari.maximum-pool-size"))
		assertEquals("https://texas.local/introspect", env.getProperty("texas.introspection-endpoint"))

		val restConfig = bind<RestConfig>(env, "restconfig")
		assertEquals(setOf("default"), restConfig.sendinn.urls.keys)
		assertEquals(setOf("default"), restConfig.fyllut.urls.keys)
		assertEquals("https://www.nav.no/sendinn", restConfig.sendinn.urls["default"])
		assertCommonConfigBindings(env)
	}

	@Test
	fun `local and docker profiles bind cleanly with datasource only in docker`() {
		val localEnv = loadEnvironment(profiles = listOf("local"))
		assertNull(localEnv.getProperty("spring.datasource.url"))
		assertCommonConfigBindings(localEnv)

		val dockerEnv = loadEnvironment(
			profiles = listOf("docker"),
			props = mapOf("DATABASE_HOST" to "db", "DATABASE_PORT" to "5432"),
		)
		assertEquals("jdbc:postgresql://db:5432/postgres?user=postgres&password=postgres", dockerEnv.getProperty("spring.datasource.url"))
		assertCommonConfigBindings(dockerEnv)
	}

	@Test
	fun `endtoend profile disables kafka security and supports endtoend-auth add-on`() {
		val e2eEnv = loadEnvironment(profiles = listOf("endtoend"))
		assertNull(e2eEnv.getProperty("texas.introspection-endpoint"))
		assertEquals("false", bind<KafkaConfig>(e2eEnv, "kafka").security.enabled)
		assertCommonConfigBindings(e2eEnv)

		val authEnv = loadEnvironment(
			profiles = listOf("endtoend", "endtoend-auth"),
			props = mapOf(
				"NAIS_TOKEN_INTROSPECTION_ENDPOINT" to "http://texas/introspect",
				"TOKEN_X_ISSUER" to "http://oauth/tokenx",
				"AZURE_OPENID_CONFIG_ISSUER" to "http://oauth/azure",
			),
		)
		assertEquals("http://texas/introspect", authEnv.getProperty("texas.introspection-endpoint"))
		assertEquals("http://oauth/tokenx", authEnv.getProperty("texas.incoming.issuer.tokenx"))
		assertEquals("http://oauth/azure", authEnv.getProperty("texas.incoming.issuer.azure"))
	}

	private fun loadEnvironment(profiles: List<String>, props: Map<String, Any> = emptyMap()): StandardEnvironment {
		val env = StandardEnvironment()
		if (props.isNotEmpty()) env.propertySources.addFirst(MapPropertySource("test-env", props))
		env.setActiveProfiles(*profiles.toTypedArray())
		ConfigDataEnvironmentPostProcessor.applyTo(env, DefaultResourceLoader(), DefaultBootstrapContext(), profiles)
		return env
	}

	private inline fun <reified T : Any> bind(env: StandardEnvironment, prefix: String): T =
		Binder.get(env).bind(prefix, T::class.java).get()

	private fun assertCommonConfigBindings(env: StandardEnvironment) {
		assertNotNull(bind<RestConfig>(env, "restconfig"))
		assertNotNull(bind<KafkaConfig>(env, "kafka"))
		assertNotNull(bind<BrukerNotifikasjonConfig>(env, "brukernotifikasjonconfig"))
		assertNotNull(bind<CloudStorageConfig>(env, "gcp.buckets"))
	}

	private fun naisEnvVars(sendInnUrl: String, fyllUtUrl: String): Map<String, Any> = mapOf(
		"MAX_FILE_SIZE" to "150",
		"MAX_FILE_SIZE_SUM" to "300",
		"MAX_NUMBER_OF_PAGES" to "1000",
		"PUBLISERE_BRUKERNOTIFIKASJONER" to "true",
		"NAIS_TOKEN_INTROSPECTION_ENDPOINT" to "https://texas.local/introspect",
		"SEND_INN_URL" to sendInnUrl,
		"FYLL_UT_URL" to fyllUtUrl,
	)
}
