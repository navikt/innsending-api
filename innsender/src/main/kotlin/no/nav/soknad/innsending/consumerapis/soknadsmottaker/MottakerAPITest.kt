package no.nav.soknad.innsending.consumerapis.soknadsmottaker

import no.nav.soknad.innsending.consumerapis.HealthRequestInterface
import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.innsending.model.DokumentSoknadDto
import no.nav.soknad.innsending.model.VedleggDto
import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import no.nav.soknad.innsending.util.mapping.translate
import no.nav.soknad.innsending.util.maskerFnr
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service

@Service
@Profile("local | test | docker")
@Qualifier("mottaker")
class MottakerAPITest : MottakerInterface, HealthRequestInterface {

	private val logger = LoggerFactory.getLogger(javaClass)

	override fun ping(): String {
		return "pong"
	}

	override fun isReady(): String {
		return "ok"
	}

	override fun isAlive(): String {
		return "ok"
	}

	override fun sendInnSoknad(
		soknadDto: DokumentSoknadDto,
		vedleggsListe: List<VedleggDto>,
		avsenderDto: AvsenderDto,
		brukerDto: BrukerDto?,
		grantUserDigitalAccess: Boolean?,
		authMode: AuthMode,
	) {
		val innsending = translate(soknadDto, vedleggsListe, avsenderDto, brukerDto, grantUserDigitalAccess, authMode)
		if (authMode == AuthMode.UNAUTHENTICATED) {
			logger.info("${soknadDto.innsendingsId}: klar til å sende inn (nologin)\n${maskerFnr(innsending)}")
		} else {
			logger.info("${soknadDto.innsendingsId}: klar til å sende inn\n${maskerFnr(innsending)}")
		}
	}

}
