package no.nav.soknad.innsending.consumerapis.kontoregister

import no.nav.soknad.innsending.consumerapis.external.ExternalCalls
import no.nav.soknad.innsending.consumerapis.external.ExternalOperation
import no.nav.soknad.innsending.kontoregisterborger.api.KontoregisterV1Api
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient

@Service
@Profile("test | dev | prod")
class KontoregisterService(
	@Qualifier("kontoregisterApiRestClient") kontoregisterApiClient: RestClient,
	private val externalCalls: ExternalCalls,
) : KontoregisterInterface {

	private val kontoregisterApi = KontoregisterV1Api(kontoregisterApiClient)

	override fun getKontonummer(): String =
		externalCalls.callWithRetry(ExternalOperation.KONTOREGISTER_HENT_AKTIV_KONTO) {
			kontoregisterApi.kontooppslagMedGet().kontonummer
		}
}
