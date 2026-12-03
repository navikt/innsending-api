package no.nav.soknad.innsending

import no.nav.soknad.innsending.config.RestConfig
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Duration

@TestConfiguration
class TestWebTestClientConfig(
	@Value("\${server.port}") private val port: Int,
	private val restConfig: RestConfig
) {

	@Bean
	fun webTestClient(): WebTestClient =
		WebTestClient.bindToServer()
			.baseUrl("http://localhost:$port")
			// Standard 5 s er for kort for første kall mot /v3/api-docs når Surefire kjører flere JVM-er parallelt
			.responseTimeout(Duration.ofSeconds(30))
			.codecs { it.defaultCodecs().maxInMemorySize(restConfig.maxFileSize * 1024 * 1024) }
			.build()
}
