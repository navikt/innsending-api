package no.nav.soknad.innsending.util.mapping

import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.innsending.model.SubmitApplicationRequest
import no.nav.soknad.innsending.model.SoknadsStatusDto
import no.nav.soknad.innsending.model.VisningsType
import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import no.nav.soknad.innsending.repository.domain.models.ApplicationOwner
import no.nav.soknad.innsending.service.fillager.FileStorageNamespace
import no.nav.soknad.innsending.utils.builders.DokumentSoknadDtoTestBuilder
import no.nav.soknad.innsending.utils.builders.VedleggDtoTestBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SoknadMappingTest {
	@Test
	fun `maps a verified digital owner without changing the legacy user`() {
		val application = DokumentSoknadDtoTestBuilder(brukerId = "12345678901", id = 1).build()
		val owner = ApplicationOwner.person("10987654321")

		val storedApplication = mapTilSoknadDb(application, java.util.UUID.randomUUID().toString(), owner = owner)

		assertEquals(owner, storedApplication.owner)
		assertEquals(AuthMode.AUTHENTICATED, storedApplication.authMode)
		assertEquals(application.brukerId, storedApplication.brukerid)
		assertEquals(application.brukerId, lagDokumentSoknadDto(storedApplication, emptyList()).brukerId)
	}

	@Test
	fun `forwards grant user digital access and maps channel from auth mode`() {
		val soknad = DokumentSoknadDtoTestBuilder(status = SoknadsStatusDto.Opprettet, visningsType = VisningsType.fyllUt).build()
		val hoveddokument = VedleggDtoTestBuilder().asHovedDokument().build()
		val avsender = AvsenderDto(id = "12345678901", idType = AvsenderDto.IdType.FNR)
		val bruker = BrukerDto(id = "12345678901", idType = BrukerDto.IdType.FNR)

		val authenticated = translate(soknad, listOf(hoveddokument), avsender, bruker, true, AuthMode.AUTHENTICATED)
		assertEquals(true, authenticated.grantUserDigitalAccess)
		assertEquals("NAV_NO", authenticated.kanal)
		assertEquals(null, translate(soknad, listOf(hoveddokument), avsender, bruker, false, AuthMode.AUTHENTICATED).grantUserDigitalAccess)
		assertEquals(null, translate(soknad, listOf(hoveddokument), avsender, bruker, null, AuthMode.AUTHENTICATED).grantUserDigitalAccess)

		val unauthenticated = translate(soknad, listOf(hoveddokument), avsender, bruker, null, AuthMode.UNAUTHENTICATED)
		assertEquals("NAV_NO_UINNLOGGET", unauthenticated.kanal)
		assertEquals(FileStorageNamespace.DIGITAL, AuthMode.AUTHENTICATED.getFileStorageNamespace())
		assertEquals(FileStorageNamespace.NOLOGIN, AuthMode.UNAUTHENTICATED.getFileStorageNamespace())
	}

	@Test
	fun `stores grant user digital access from submit application request`() {
		val request = SubmitApplicationRequest(
			formNumber = "NAV 00-00.00",
			title = "Test application",
			tema = "BIL",
			language = "nb",
			mainDocument = byteArrayOf(),
			mainDocumentAlt = byteArrayOf(),
			grantUserDigitalAccess = true,
			bruker = "12345678901",
		)

		val storedApplication = request.toDokumentSoknadDto(java.util.UUID.randomUUID(), "test")
		assertEquals(true, storedApplication.grantuserdigitalaccess)
		assertEquals(null, storedApplication.owner)
		assertEquals(AuthMode.UNAUTHENTICATED, storedApplication.authMode)
		assertEquals(VisningsType.fyllUt, storedApplication.visningstype)
		assertEquals(request.bruker, storedApplication.brukerid)
	}

	@Test
	fun `keeps nologin owner absent when the request has no user`() {
		val request = SubmitApplicationRequest(
			formNumber = "NAV 00-00.00",
			title = "Test application",
			tema = "BIL",
			language = "nb",
			mainDocument = byteArrayOf(),
			mainDocumentAlt = byteArrayOf(),
		)

		val storedApplication = request.toDokumentSoknadDto(java.util.UUID.randomUUID(), "test")
		assertEquals(null, storedApplication.owner)
		assertEquals(AuthMode.UNAUTHENTICATED, storedApplication.authMode)
		assertEquals(VisningsType.fyllUt, storedApplication.visningstype)
		assertEquals(null, storedApplication.brukerid)
	}
}
