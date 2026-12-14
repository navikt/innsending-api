package no.nav.soknad.innsending.consumerapis.soknadsmottaker

import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.innsending.model.DokumentSoknadDto
import no.nav.soknad.innsending.model.VedleggDto
import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import org.springframework.resilience.annotation.Retryable

interface MottakerInterface {

	@Retryable(
		maxRetries = 3,
		delayString = "\${retry.soknadsmottaker.delay-ms:500}",
		multiplier = 2.0,
		jitter = 2
	)
	fun sendInnSoknad(
		soknadDto: DokumentSoknadDto,
		vedleggsListe: List<VedleggDto>,
		avsenderDto: AvsenderDto,
		brukerDto: BrukerDto? = null,
		grantUserDigitalAccess: Boolean? = null,
		authMode: AuthMode = AuthMode.AUTHENTICATED,
	)
}
