package no.nav.soknad.innsending.config

import no.nav.soknad.innsending.consumerapis.token.AccessTokenProvider
import no.nav.soknad.innsending.security.UserTokenSource
import no.nav.soknad.innsending.security.SubjectHandlerInterface
import no.nav.soknad.innsending.security.requireUserToken
import no.nav.soknad.innsending.util.Constants
import no.nav.soknad.innsending.util.Constants.NAV_CONSUMER_ID
import no.nav.soknad.innsending.util.MDCUtil
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpRequest
import org.springframework.http.client.*
import org.springframework.web.client.RestClient
import java.time.Duration

@Configuration
class RestClientOAuthConfig(
	@Value("\${spring.application.name}") private val applicationName: String,
) {

	val logger: Logger = LoggerFactory.getLogger(javaClass)

	private val defaultReadTimeout: Long = 1 // minutes
	private val defaultConnectTimeout: Long = 20 // seconds
	private val defaultExchangeTimeout: Long = 2 // minutes
	private val kontoregisterReadTimeout: Duration = Duration.ofSeconds(30)

	@Bean
	@Qualifier("antivirusRestClient")
	fun antivirusRestClient(restConfig: RestConfig): RestClient {
		return RestClient.builder()
			.baseUrl(restConfig.antivirusUrl)
			.requestFactory(timeouts(readTimeout = Duration.ofMinutes(2)))
			.build()
	}

	@Bean
	@Profile("prod | dev")
	@Qualifier("arenaApiRestClient")
	fun arenaApiClient(
		restConfig: RestConfig,
		accessTokenProvider: AccessTokenProvider,
		userTokenSource: UserTokenSource,
		@Value("\${texas.target.arena}") target: String,
		subjectHandler: SubjectHandlerInterface
	): RestClient = restClientWithToken(
		restConfig.arenaUrl,
		{ accessTokenProvider.exchangeUserToken(target, userTokenSource.requireUserToken(target)) },
		subjectHandler
	)

	@Bean
	@Profile("!(prod | dev)")
	@Qualifier("arenaApiRestClient")
	fun arenaApiClientWithoutAuth(restConfig: RestConfig) = RestClient.builder().baseUrl(restConfig.arenaUrl).build()


	@Bean
	@Profile("prod | dev")
	@Qualifier("kodeverkApiClient")
	fun kodeverkApiClient(
		restConfig: RestConfig,
		accessTokenProvider: AccessTokenProvider,
		@Value("\${texas.target.kodeverk}") target: String,
		subjectHandler: SubjectHandlerInterface
	): RestClient = restClientWithToken(restConfig.kodeverkUrl, { accessTokenProvider.getMachineToken(target) }, subjectHandler)

	@Bean
	@Profile("!(prod | dev)")
	@Qualifier("kodeverkApiClient")
	fun kodeverkApiClientWithoutAuth(
		restConfig: RestConfig
	): RestClient {
		return RestClient.builder()
			.baseUrl(restConfig.kodeverkUrl)
			.requestFactory(timeouts())
			.build()
	}

	@Bean
	@Profile("prod | dev")
	@Qualifier("kontoregisterApiRestClient")
	fun kontoregisterApiClient(
		restConfig: RestConfig,
		accessTokenProvider: AccessTokenProvider,
		userTokenSource: UserTokenSource,
		@Value("\${texas.target.kontoregister}") target: String
	): RestClient = restClientWithToken(
		restConfig.kontoregisterUrl + "/api/borger",
		{ accessTokenProvider.exchangeUserToken(target, userTokenSource.requireUserToken(target)) },
		readTimeout = kontoregisterReadTimeout
	)

	@Bean
	@Profile("!(prod | dev)")
	@Qualifier("kontoregisterApiRestClient")
	fun kontoregisterApiClientWithoutAuth(restConfig: RestConfig): RestClient =
		RestClient.builder()
			.baseUrl(restConfig.kontoregisterUrl + "/api/borger")
			.requestFactory(timeouts(readTimeout = kontoregisterReadTimeout))
			.build()


	@Bean
	@Profile("prod | dev")
	@Qualifier("soknadsmottakerRestClient")
	fun soknadsmottakerRestClient(
		restConfig: RestConfig,
		accessTokenProvider: AccessTokenProvider,
		@Value("\${texas.target.soknadsmottaker}") target: String
	) = restClientWithToken(restConfig.soknadsMottakerHost, { accessTokenProvider.getMachineToken(target) })

	@Bean
	@Profile("!(prod | dev)")
	@Qualifier("soknadsmottakerRestClient")
	fun soknadsmottakerClientWithoutOAuth(restConfig: RestConfig) =
		RestClient.builder()
			.baseUrl(restConfig.soknadsMottakerHost)
			.requestFactory(timeouts())
			.build()

	private fun timeouts(
		readTimeout: Duration = Duration.ofMinutes(defaultReadTimeout),
		connectTimeoutSeconds: Long = defaultConnectTimeout
	): ClientHttpRequestFactory {
		val factory =
			SimpleClientHttpRequestFactory()  // MERK: støtter ikke http.patch bruk eventuelt JdkClientHttpRequestFactory
		factory.setReadTimeout(readTimeout)
		factory.setConnectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
		return factory
	}

	private fun restClientWithToken(
		baseUrl: String,
		tokenSupplier: () -> String?,
		subjectHandler: SubjectHandlerInterface? = null,
		readTimeout: Duration = Duration.ofMinutes(defaultReadTimeout),
	): RestClient = RestClient.builder()
		.baseUrl(baseUrl)
		.requestFactory(timeouts(readTimeout = readTimeout))
		.requestInterceptor(RequestHeaderInterceptor(tokenSupplier, applicationName, subjectHandler))
		.build()

	class RequestHeaderInterceptor(
		private val tokenSupplier: () -> String?,
		val applicationName: String,
		val subjectHandler: SubjectHandlerInterface? = null
	) :
		ClientHttpRequestInterceptor {

		val logger: Logger = LoggerFactory.getLogger(javaClass)

		override fun intercept(
			request: HttpRequest,
			body: ByteArray,
			execution: ClientHttpRequestExecution
		): ClientHttpResponse {
			val token = tokenSupplier()
			val callId = MDCUtil.callIdOrNew()

			logger.info("Kaller service med callId: $callId")

			request.headers.setBearerAuth(token ?: "")
			request.headers.set(Constants.HEADER_CALL_ID, callId)
			request.headers.set(NAV_CONSUMER_ID, applicationName)
			request.headers.set(Constants.HEADER_INNSENDINGSID, MDC.get(Constants.MDC_INNSENDINGS_ID) ?: "")

			try {
				if (subjectHandler?.getUserIdFromToken() != null) {
					request.headers.set(Constants.NAV_PERSON_IDENT, subjectHandler.getUserIdFromToken())
				}
			} catch (ex: Exception) {
				logger.info("Ingen user funnet i token for callId $callId: $ex")
			}

			return execution.execute(request, body)
		}
	}


}
