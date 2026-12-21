package no.nav.soknad.innsending.service

import no.nav.soknad.innsending.config.RestConfig
import no.nav.soknad.innsending.consumerapis.external.ExternalIntegrationException
import no.nav.soknad.innsending.consumerapis.pdl.PdlInterface
import no.nav.soknad.innsending.consumerapis.token.TokenServiceUnavailableException
import no.nav.soknad.innsending.consumerapis.skjema.KodeverkSkjema
import no.nav.soknad.innsending.consumerapis.soknadsmottaker.MottakerInterface
import no.nav.soknad.innsending.exceptions.*
import no.nav.soknad.innsending.model.*
import no.nav.soknad.innsending.model.AvsenderDto.IdType
import no.nav.soknad.innsending.repository.domain.enums.HendelseType
import no.nav.soknad.innsending.repository.domain.enums.OpplastingsStatus
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import no.nav.soknad.innsending.repository.domain.models.FilDbData
import no.nav.soknad.innsending.repository.domain.models.VedleggDbData
import no.nav.soknad.innsending.supervision.InnsenderMetrics
import no.nav.soknad.innsending.supervision.InnsenderOperation
import no.nav.soknad.innsending.util.Constants
import no.nav.soknad.innsending.util.Constants.KVITTERINGS_NR
import no.nav.soknad.innsending.util.Constants.TRANSACTION_TIMEOUT
import no.nav.soknad.innsending.util.mapping.*
import no.nav.soknad.innsending.util.models.*
import no.nav.soknad.innsending.util.models.vedleggdto.isMissingAndRequired
import no.nav.soknad.innsending.util.models.vedleggdto.plus
import no.nav.soknad.innsending.util.stringextensions.toUUID
import no.nav.soknad.pdfutilities.AntallSider
import no.nav.soknad.pdfutilities.PdfGenerator
import no.nav.soknad.pdfutilities.Validerer
import org.slf4j.LoggerFactory
import org.springframework.core.io.ByteArrayResource
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.*

@Service
class InnsendingService(
	private val repo: RepositoryUtils,
	private val soknadService: SoknadService,
	private val filService: FilService,
	private val vedleggService: VedleggService,
	private val tilleggstonadService: TilleggsstonadService,
	private val soknadsmottakerAPI: MottakerInterface,
	private val restConfig: RestConfig,
	private val exceptionHelper: ExceptionHelper,
	private val ettersendingService: EttersendingService,
	private val innsenderMetrics: InnsenderMetrics,
	private val pdlInterface: PdlInterface,
	private val documentService: DocumentService,
) {

	private val logger = LoggerFactory.getLogger(javaClass)

	@Transactional(timeout=TRANSACTION_TIMEOUT)
	fun sendInnSoknadStart(innsendingsId: String, avsenderDto: AvsenderDto?, brukerDto: BrukerDto?): Pair<List<VedleggDto>, List<VedleggDto>> {

		// Anta at filene til et vedlegg allerede er konvertert til PDF ved lagring.
		// Eventuell varianter av hoveddokument skal være på annet format enn PDF, da formatet vil bli brukt for å mappe til arkivformat ved lagring, og for arkivformatet på variantene på et dokument må være ulike.
		// Det må valideres at en søknad har opplastet hoveddokument og at en ettersendingssøknad har opplastet vedlegg eller endring på et vedleggs opplastinsstatus.
		// Det må valideres på at totalstørrelsen på søknaden ikke overskrider maxFileSizeTotalSum
		// Dummy hoveddokument skal genereres og sendes inn for ettersendingssøknader
		// Kvittering skal genereres og sendes sammen med søknad/vedlegg

		// Etter vellykket innsending skal innsendingsdato settes og status for søknad/ettersendinngssøknad settes til INNSENDT.
		// Dato og opplastingsstatus settes på alle vedlegg som er endret
		// Merk at dersom det ikke er lastet opp filer på et obligatorisk vedlegg, skal status settes SENDES_SENERE. Dette vil trigge oppretting av ettersendingssøknad

		val eksisterendeSoknad = repo.hentSoknadDbForUpdate(innsendingsId)
		if (eksisterendeSoknad.status != SoknadsStatus.Opprettet && eksisterendeSoknad.status != SoknadsStatus.Utfylt) {
			logger.warn("$innsendingsId: Søknad allerede innsendt eller skal sendes inn, avbryter")
			throw IllegalActionException(
				message = "Søknaden er allerede sendt inn. Søknaden er innsendt og kan ikke sendes på nytt.",
				errorCode = ErrorCode.APPLICATION_SENT_IN_OR_DELETED
			)
		}

		val lagretSoknad = vedleggService.hentAlleVedlegg(
			repo.lagreSoknad(
				eksisterendeSoknad.copy(
					status = SoknadsStatus.KlarForInnsending,
					innsendtdato = LocalDateTime.now(),
					avsender = eksisterendeSoknad.avsender ?: avsenderDto,
					affecteduser = eksisterendeSoknad.affecteduser ?: if (eksisterendeSoknad.avsender == null) brukerDto else null,
				)
			)
		)

		val soknadDto = if (lagretSoknad.erEttersending) {
			addDummyHovedDokumentToSoknad(lagretSoknad).let { soknad ->
				// Temporary bugfix - should be removed when no attachments on ettersendinger has status KlarForInnsending in db
				soknad.copy(vedleggsListe = soknad.vedleggsListe.map { vedlegg ->
					if (vedlegg.opplastingsStatus == OpplastingsStatusDto.KlarForInnsending) {
						logger.info("${soknad.innsendingsId}: Bugfix - Endrer status på vedlegg ${vedlegg.id} fra KlarForInnsending til Innsendt")
						repo.updateVedleggStatus(soknad.innsendingsId!!, vedlegg.id!!, OpplastingsStatus.INNSENDT)
						vedlegg.copy(opplastingsStatus = OpplastingsStatusDto.Innsendt)
					} else {
						vedlegg
					}
				})
			}
		} else {

			if (tilleggstonadService.isTilleggsstonad(lagretSoknad)) {
				tilleggstonadService.addXmlDokumentvariantToSoknad(lagretSoknad)
			} else {
				lagretSoknad
			}
		}

		// Finn alle vedlegg med korrekt status i forhold til hva som skal sendes inn
		val alleVedlegg: List<VedleggDto> = filService.ferdigstillVedleggsFiler(soknadDto)

		val opplastedeVedlegg = alleVedlegg.filter { it.opplastingsStatus == OpplastingsStatusDto.LastetOpp }

		val missingRequiredVedlegg = alleVedlegg.filter { it.isMissingAndRequired() }

		validerAtSoknadHarEndringSomKanSendesInn(soknadDto, opplastedeVedlegg, alleVedlegg)

		// Verifiser at total størrelse på vedlegg som skal sendes inn ikke overskrider maxFileSizeSum
		Validerer().validerStorrelse(
			soknadDto.innsendingsId!!,
			filService.finnFilStorrelseSum(soknadDto, opplastedeVedlegg),
			0,
			restConfig.maxFileSizeSum.toLong(),
			ErrorCode.FILE_SIZE_SUM_TOO_LARGE,
		)

		logger.info("$innsendingsId: Opplastede vedlegg = ${opplastedeVedlegg.map { it.vedleggsnr + ':' + it.uuid + ':' + it.opprettetdato + ':' + it.document?.size }}")
		logger.info("$innsendingsId: Ikke opplastede påkrevde vedlegg = ${missingRequiredVedlegg.map { it.vedleggsnr + ':' + it.opprettetdato }}")

		val kvitteringForArkivering =
			lagInnsendingsKvitteringOgLagre(soknadDto, opplastedeVedlegg, missingRequiredVedlegg)

		val existingSoknad = soknadService.hentSoknad(soknadDto.innsendingsId!!)
		vedleggService.deleteVedleggNotRelevantAnymore(
			existingSoknad.innsendingsId!!,
			existingSoknad.vedleggsListeUtenHoveddokument
		)

		// oppdater vedleggstabellen med status og innsendingsdato for opplastede vedlegg.
		opplastedeVedlegg.forEach {
			repo.lagreVedlegg(
				mapTilVedleggDb(
					vedleggDto = it,
					soknadsId = soknadDto.id!!,
					url = it.skjemaurl,
					opplastingsStatus = OpplastingsStatus.KLAR_FOR_INNSENDING
				)
			)
		}
		repo.lagreVedlegg(
			mapTilVedleggDb(
				vedleggDto = kvitteringForArkivering,
				soknadsId = soknadDto.id!!,
				url = kvitteringForArkivering.skjemaurl,
				opplastingsStatus = OpplastingsStatus.KLAR_FOR_INNSENDING
			)
		)

		missingRequiredVedlegg.forEach {
			repo.updateVedleggStatus(
				innsendingsId = soknadDto.innsendingsId!!,
				vedleggsId = it.id!!,
				opplastingsStatus = OpplastingsStatus.SEND_SENERE
			)
		}


		return Pair(opplastedeVedlegg, missingRequiredVedlegg)
	}

	@Async
	@Transactional(timeout=TRANSACTION_TIMEOUT)
	fun sendInnForArkivering(
		innsendingsId: String
	) {
		val operation = InnsenderOperation.SEND_INN.name
		val soknadsDb = repo.hentSoknadDb(innsendingsId)
		if (soknadsDb.status != SoknadsStatus.KlarForInnsending) return
		val avsender = soknadsDb.avsender ?: AvsenderDto(id = soknadsDb.brukerid, idType = IdType.FNR)
		val bruker = soknadsDb.affecteduser ?: soknadsDb.brukerid
			?.takeIf { soknadsDb.avsender == null || soknadsDb.visningstype == VisningsType.nologin }
			?.let { BrukerDto(id = it, idType = BrukerDto.IdType.FNR) }

		val soknadDto = soknadService.hentSoknad(innsendingsId)
		val opplastedeVedlegg = soknadDto.vedleggsListe.filter{(it.erHoveddokument && it.opplastingsStatus != OpplastingsStatusDto.SendesIkke) || it.opplastingsStatus == OpplastingsStatusDto.KlarForInnsending }
		logger.info("$innsendingsId: Starter innsending av skjema ${soknadDto.skjemanr}")
		try {
			soknadsmottakerAPI.sendInnSoknad(soknadDto, opplastedeVedlegg, avsender, bruker, soknadsDb.grantuserdigitalaccess)
			innsenderMetrics.incSubmissionsCounter(soknadDto.visningsType)
		} catch (e: ExternalIntegrationException) {
			innsenderMetrics.incOperationsErrorCounter(operation, soknadDto.tema)
			logger.warn("${soknadDto.innsendingsId}: Sending av søknad til soknadsmottaker feilet: ${e.message}")
			return
		} catch (e: TokenServiceUnavailableException) {
			innsenderMetrics.incOperationsErrorCounter(operation, soknadDto.tema)
			logger.warn("${soknadDto.innsendingsId}: Sending av søknad til soknadsmottaker feilet: ${e.message}")
			return
		} catch (e: Exception) {
			innsenderMetrics.incOperationsErrorCounter(operation, soknadDto.tema)
			logger.error("${soknadDto.innsendingsId}: Feil ved sending av søknad til soknadsmottaker ${e.message}", e)
			return
		}

		try {
			val lagretSoknadDb = repo.updateStatusAvsenderAndAffecteduser(soknadsDb.copy(status=SoknadsStatus.Innsendt, avsender = avsender, affecteduser = bruker))
			logger.info("$innsendingsId: sendInnForArkivering, satt soknad.status=${lagretSoknadDb.status}")
		} catch (e: Exception) {
			innsenderMetrics.incOperationsErrorCounter(operation, soknadDto.tema)
			logger.error("${soknadDto.innsendingsId}: Feil ved oppdatering av status til Innsendt på innsending ${e.message}", e)
			return
		}
		innsenderMetrics.incOperationsCounter(operation, soknadDto.tema)

		logger.info(
			"$innsendingsId: Sendt inn soknad.\n"
				+ "${soknadDto.tittel}, ${soknadDto.skjemanr}, ${soknadDto.tema}, ${soknadDto.ettersendingsId}, ${soknadDto.visningsType}"
				+"InnsendteDokument=" + opplastedeVedlegg.map{"${if (it.vedleggsnr == "N6") "**Maskert**" else it.label}, ${it.vedleggsnr}, ${it.mimetype}\n"}
		)
	}

	private fun validerAtSoknadHarEndringSomKanSendesInn(
		soknadDto: DokumentSoknadDto,
		opplastedeVedlegg: List<VedleggDto>,
		alleVedlegg: List<VedleggDto>
	) {
		if (soknadDto.erEttersending) {
			validerAtDetErEndringSomKanSendesInnPaEttersending(soknadDto, opplastedeVedlegg, alleVedlegg)
		} else {
			validerAtSoknadKanSendesInn(opplastedeVedlegg)
		}
	}

	private fun validerAtDetErEndringSomKanSendesInnPaEttersending(
		soknadDto: DokumentSoknadDto,
		opplastedeVedlegg: List<VedleggDto>,
		alleVedlegg: List<VedleggDto>
	) {
		if (alleVedlegg.ikkeBesvarteVedlegg.isNotEmpty()) {
			throw IllegalActionException(
				message = "Innsending avbrutt da ikke alle vedlegg er ferdig behandlet",
				errorCode = ErrorCode.GENERAL_ERROR
			)
		}

		val ikkeSystemGenererteVedlegg = alleVedlegg.ikkeSystemGenererte

		if (ikkeSystemGenererteVedlegg.isEmpty()) {
			throw IllegalActionException(
				message = "Innsending avbrutt da det ikke er noen vedlegg spesifisert i denne ettersendingen. Søker skal ved ettersending, kunne laste opp ett eller flere vedlegg.",
				errorCode = ErrorCode.SEND_IN_ERROR_NO_CHANGE
			)
		}

		// For å sende inn en ettersendingssøknad må det være lastet opp minst ett vedlegg, eller vært gjort endring på opplastingsstatus på minst ett vedlegg.
		if ((opplastedeVedlegg.isEmpty() || opplastedeVedlegg.none { !(it.erHoveddokument || it.vedleggsnr == KVITTERINGS_NR) })) {
			// Ingen vedlegg lastet opp
			// Hvis det kun gjenstår utsatte vedleggsinnsendinger så avvises innsendingen
			val utsatteVedlegg = ikkeSystemGenererteVedlegg.utsattInnsending
			if (utsatteVedlegg.isNotEmpty() && ikkeSystemGenererteVedlegg.sokerSenderIkke.isEmpty()) {
				throw IllegalActionException(
					message = "Innsending avbrutt da det kun er vedlegg som er markert for utsatt innsending. Søker må sende inn søknaden for å kunne ettersende vedleggene som er markert for utsatt innsending",
					errorCode = ErrorCode.SEND_IN_ERROR_NO_CHANGE
				)
			}
			val separator = "\n"
			logger.info(
				"Søker har ikke lastet opp filer på ettersendingssøknad ${soknadDto.innsendingsId}. " +
					"Det er noen påkrevde vedlegg som enda ikke er ferdig behandlet, eller vedlegg som søker ikke vil behandle. Vedleggsstatus:\n" +
					soknadDto.vedleggsListe.joinToString(separator) { it.vedleggsnr + ", med status = " + it.opplastingsStatus + "\n" })
		}
	}

	private fun validerAtSoknadKanSendesInn(opplastedeVedlegg: List<VedleggDto>) {
		// For å sende inn en søknad må det være lastet opp en fil på hoveddokumentet
		if ((opplastedeVedlegg.isEmpty() || opplastedeVedlegg.none { it.erHoveddokument && !it.erVariant })) {
			throw IllegalActionException(
				message = "Innsending avbrutt da hoveddokument ikke finnes. Søker må ha lastet opp dokumenter til søknaden for at den skal kunne sendes inn",
				errorCode = ErrorCode.SEND_IN_ERROR_NO_APPLICATION
			)
		}
	}

	@Transactional(timeout = TRANSACTION_TIMEOUT)
	fun preSubmitApplication(
		soknad_: DokumentSoknadDto,
		mainDocumentContent: ByteArray,
		mainDocumentAltContent: ByteArray,
		attachments: List<AttachmentDto>?,
		avsender: AvsenderDto?,
		affectedUser: BrukerDto? = null,
		grantUserDigitalAccess: Boolean?,
	): Pair<ApplicationSubmissionResponse, EttersendingsId?> {
		val innsendingsId = soknad_.innsendingsId!!
		val allAttachments = attachments ?: emptyList()
		logger.info("$innsendingsId: Starter innsending av skjema ${soknad_.skjemanr}")

		if (affectedUser == null && avsender == null) {
			throw IllegalActionException(
				message = "Hverken bruker eller avsender er satt",
				errorCode = ErrorCode.PROPERTY_NOT_SET
			)
		}
		val soknad = soknadService.prepareSubmit(innsendingsId, affectedUser, avsender, grantUserDigitalAccess)
		logger.info("$innsendingsId: preSubmitApplication, satt soknad.status=${soknad.status}")
		if (soknad.erEttersending) {
			throw IllegalActionException(
				message = "Kan ikke sende inn ettersendingssøknad via denne funksjonen",
				errorCode = ErrorCode.ILLEGAL_ARGUMENT
			)
		}

		// validate attachments in request
		val (attachmentsWithUploads, attachmentsWithoutUploads) = allAttachments.partition { it.uploadStatus == OpplastingsStatusDto.LastetOpp }
		if (attachmentsWithUploads.any { attachment -> attachment.fileIds.isNullOrEmpty() }) {
			throw IllegalActionException(
				message = "$innsendingsId: Attachments with status '${OpplastingsStatusDto.LastetOpp}' should provide at least one file id",
				errorCode = ErrorCode.ILLEGAL_ARGUMENT
			)
		}
		if (attachmentsWithoutUploads.any { attachment -> !attachment.fileIds.isNullOrEmpty() }) {
			throw IllegalActionException(
				message = "$innsendingsId: Attachments with status other that '${OpplastingsStatusDto.LastetOpp}' should not provide file ids",
				errorCode = ErrorCode.ILLEGAL_ARGUMENT
			)
		}
		logger.info("$innsendingsId: ${attachmentsWithUploads.size} vedlegg har opplastede filer, ${attachmentsWithoutUploads.size} har ingen filer")

		logger.info("$innsendingsId: Skal lagre hoveddokument")
		val fileStorageNamespace = soknad.getFileStorageNamespace()
		val mainDocument = mainDocumentContent.let {
			val fileMetadata = documentService.saveMainDocument(
				fileStorageNamespace,
				innsendingsId.toUUID(),
				ByteArrayResource(it),
				soknad.skjemanr,
				Mimetype.applicationSlashPdf,
				soknad.spraak
			)
			vedleggService.oppdaterHoveddokument(
				soknad.id!!,
				false,
				Mimetype.applicationSlashPdf,
				fileMetadata.filId.toUUID(),
				OpplastingsStatus.LASTET_OPP,
				it
			)
		}

		val tilleggsstonad = tilleggstonadService.isTilleggsstonad(soknad)
		val mainDocumentAlt = if (tilleggsstonad) {
			// Bytt ut hoveddokument variant med XML variant for tilleggstønadssøknad
			logger.info("$innsendingsId: Skal konvertere hoveddokument-variant til XML")
			val (jsonObj, xml) = tilleggstonadService.convert(soknad, mainDocumentAltContent)
			val xmlFileMetadata = documentService.saveMainDocument(
				fileStorageNamespace,
				innsendingsId.toUUID(),
				ByteArrayResource(xml),
				soknad.skjemanr,
				Mimetype.applicationSlashXml,
				soknad.spraak
			)
			logger.info("$innsendingsId: Hovedokument-variant (xml) lagret med filId ${xmlFileMetadata.filId}")

			// Oppdater tema hvis aktuelt
			tilleggstonadService.sjekkOgOppdaterTema(jsonObj, soknad)

			val vedleggDtoXml = vedleggService.oppdaterHoveddokument(
				soknad.id!!,
				true,
				Mimetype.applicationSlashXml,
				xmlFileMetadata.filId.toUUID(),
				OpplastingsStatus.LASTET_OPP,
				xml,
			)

			// Lagre json-variant av hoveddokumentet som backup
			val jsonFileMetadata = documentService.saveMainDocument(
				fileStorageNamespace,
				innsendingsId.toUUID(),
				ByteArrayResource(mainDocumentAltContent),
				soknad.skjemanr,
				Mimetype.applicationSlashJson,
				soknad.spraak
			)
			logger.info("$innsendingsId: Tar vare på JSON-variant av hoveddokument (filId ${jsonFileMetadata.filId}) for tilleggstønadssøknad")
			repo.hentSoknadDb(soknad.id!!).let { soknadDb ->
				repo.lagreVedlegg(soknadDb.createMainDocument(true, OpplastingsStatus.SENDES_IKKE)).let { vedleggDb ->
					repo.saveFilDbData(
						innsendingsId, FilDbData(
							id = null,
							vedleggsid = vedleggDb.id!!,
							storrelse = mainDocumentAltContent.size,
							filnavn = jsonFileMetadata.filnavn,
							mimetype = Mimetype.applicationSlashJson.value,
							data = mainDocumentAltContent,
							opprettetdato = vedleggDb.opprettetdato,
							antallsider = 0,
						)
					)
				}
			}

			vedleggDtoXml
		} else {
			val jsonFileMetadata = documentService.saveMainDocument(
				fileStorageNamespace,
				innsendingsId.toUUID(),
				ByteArrayResource(mainDocumentAltContent),
				soknad.skjemanr,
				Mimetype.applicationSlashJson,
				soknad.spraak
			)
			logger.info("$innsendingsId: Hoveddokument-variant (json) lagret med filId ${jsonFileMetadata.filId}")
			vedleggService.oppdaterHoveddokument(
				soknad.id!!,
				true,
				Mimetype.applicationSlashJson,
				jsonFileMetadata.filId.toUUID(),
				OpplastingsStatus.LASTET_OPP,
				mainDocumentAltContent,
			)
		}

		// verify that all files exists in bucket and validate total size
		if (attachmentsWithUploads.isNotEmpty()) {
			val fileIds = attachmentsWithUploads.flatMap { it.fileIds ?: emptyList() }.distinct()
			logger.info("$innsendingsId: Skal validere ${attachmentsWithUploads.size} vedlegg som skal sendes inn, og henter metadata for totalt ${fileIds.size} fil(er)")
			val filesMetadata = documentService.getFileMetadata(fileStorageNamespace, innsendingsId.toUUID(), fileIds)
			if (fileIds.size != filesMetadata.size) {
				val missingFileIds = fileIds.toSet() - filesMetadata.map { it.filId }.toSet()
					.joinToString(", ")
					.ifEmpty { "unknown" }
				throw IllegalActionException(
					"$innsendingsId: Expected to find metadata for all uploaded files, but these were missing: $missingFileIds",
					errorCode = ErrorCode.NOT_FOUND
				)
			}
			val totalBytes = filesMetadata.sumOf { it.storrelse }
			if (totalBytes > (restConfig.maxFileSizeSum * 1024 * 1024)) {
				throw IllegalActionException(
					message = "$innsendingsId: Total size of uploaded files exceeds the limit of ${restConfig.maxFileSizeSum}MB",
					errorCode = ErrorCode.FILE_SIZE_SUM_TOO_LARGE
				)
			}
			// validate total file size grouped by attachmentCode
			val filesGroupedByAttachmentCode = filesMetadata.groupBy { it.vedleggId }
			filesGroupedByAttachmentCode.forEach { (attachmentCode, files) ->
				val totalSize = files.sumOf { it.storrelse }
				if (totalSize > (restConfig.maxFileSize * 1024 * 1024)) {
					throw IllegalActionException(
						message = "$innsendingsId: Total size for attachment '$attachmentCode' exceeds the limit of ${restConfig.maxFileSize}MB",
						errorCode = ErrorCode.VEDLEGG_FILE_SIZE_SUM_TOO_LARGE
					)
				}
			}
		}

		logger.info("$innsendingsId: Skal lagre ${allAttachments.size} vedlegg til db")
		val savedAttachments = vedleggService.insertAllAttachments(soknad.id!!, allAttachments)

		val uploadedAttachments = savedAttachments.filter { it.opplastingsStatus == OpplastingsStatusDto.LastetOpp }
		val filesForSubmission = mainDocument + mainDocumentAlt + uploadedAttachments

		val submittedSoknad = soknadService.prepareSubmitDokumenter(innsendingsId, filesForSubmission)
		val nologin = soknad.visningsType == VisningsType.nologin
		val ettersending = if (!nologin && attachmentsWithoutUploads.any { it.uploadStatus == OpplastingsStatusDto.SendSenere }) {
			ettersendingService.sjekkOgOpprettEttersendingsSoknad(submittedSoknad)
		} else null

		val summary = ApplicationSubmissionResponse(
			innsendingsId = innsendingsId.toUUID(),
			title = submittedSoknad.tittel,
			mainDocumentFileId = if (nologin) null else mainDocument.fileIds?.firstOrNull(),
			submittedAt = submittedSoknad.innsendtDato!!,
			subsequentSubmissionDeadline = beregnInnsendingsfrist(submittedSoknad),
			attachments = submittedSoknad.vedleggsListeUtenHoveddokument.map {
				AttachmentDto(
					attachmentCode = it.vedleggsnr!!,
					uploadStatus = if (OpplastingsStatusDto.KlarForInnsending==it.opplastingsStatus)  OpplastingsStatusDto.Innsendt else it.opplastingsStatus,
					label = it.label,
				 	fileIds = if (nologin) null else it.fileIds,
				)
			},
			ettersendingsId = ettersending?.innsendingsId?.toUUID()
		)
		logger.info("$innsendingsId: Ferdig preSubmitApplication, status= ${submittedSoknad.status}")
		return Pair(
			summary,
			ettersending?.innsendingsId?.toUUID(),
		)
	}

	@Transactional(timeout = TRANSACTION_TIMEOUT)
	fun forberedSoknadInnsending(soknadDtoInput: DokumentSoknadDto): Pair<KvitteringsDto, DokumentSoknadDto?> {
		val brukerId = soknadDtoInput.brukerId
		if (brukerId.isNullOrEmpty()) {
			throw IllegalActionException(
				message = "BrukerId er ikke satt, kan ikke sende inn",
				errorCode = ErrorCode.PROPERTY_NOT_SET
			)
		}
		val startSendInn = System.currentTimeMillis()

		try {
			val avsenderDto = AvsenderDto(id= brukerId, idType = IdType.FNR)
			val brukerDto = BrukerDto(id= brukerId, idType = BrukerDto.IdType.FNR)
			val (opplastet, manglende) = sendInnSoknadStart(soknadDtoInput.innsendingsId!!, avsenderDto, brukerDto)

			val innsendtSoknadDto = soknadService.hentSoknad(soknadDtoInput.innsendingsId!!)

			val ettersending = if (manglende.isNotEmpty())
				ettersendingService.sjekkOgOpprettEttersendingsSoknad(innsendtSoknadDto)
			else null

			val kvittering = lagKvittering(innsendtSoknadDto, opplastet, manglende)
			return Pair(kvittering, ettersending)

		} finally {
			logger.debug("${soknadDtoInput.innsendingsId}: Tid: sendInnSoknad = ${System.currentTimeMillis() - startSendInn}")
		}
	}


	@Transactional(timeout = TRANSACTION_TIMEOUT)
	fun forberedNoLoginSoknadInnsending(soknadDtoInput: DokumentSoknadDto, avsenderDto: AvsenderDto, brukerDto: BrukerDto?): KvitteringsDto {
		val startSendInn = System.currentTimeMillis()

		try {
			val (opplastet, manglende) = sendInnSoknadStart(soknadDtoInput.innsendingsId!!, avsenderDto, brukerDto)

			val innsendtSoknadDto = soknadService.hentSoknad(soknadDtoInput.innsendingsId!!)

			// For uinnlogget søknad skal det ikke opprettes ettersending, men vi skal rapportere i kvittering hvilke vedlegg som mangler

			val kvittering = lagKvittering(innsendtSoknadDto, opplastet, manglende)
			return kvittering

		} finally {
			logger.debug("${soknadDtoInput.innsendingsId}: Tid: sendInnSoknad = ${System.currentTimeMillis() - startSendInn}")
		}
	}

	private fun lagInnsendingsKvitteringOgLagre(
		soknadDto: DokumentSoknadDto,
		opplastedeVedlegg: List<VedleggDto>,
		manglendeVedlegg: List<VedleggDto>
	): VedleggDto {
		val person = soknadDto.brukerId?.let { if (it.isNotEmpty()) pdlInterface.hentPersonData(it) else null }
		val sammensattNavn = listOfNotNull(person?.fornavn, person?.mellomnavn, person?.etternavn).joinToString(" ")

		val kvittering =
			PdfGenerator().lagKvitteringsSide(soknadDto, sammensattNavn.ifBlank { "NN" }, opplastedeVedlegg, manglendeVedlegg)

		val kvitteringsVedleggDto = VedleggDto(
			id = null,
			uuid = UUID.randomUUID().toString(),
			vedleggsnr = KVITTERINGS_NR,
			tittel = "Innsendingskvittering",
			label = "Innsendingskvittering",
			beskrivelse = null,
			erHoveddokument = false,
			erVariant = false,
			erPdfa = true,
			erPakrevd = false,
			opplastingsStatus = OpplastingsStatusDto.LastetOpp,
			opprettetdato = OffsetDateTime.now(),
			innsendtdato = null,
			mimetype = Mimetype.applicationSlashPdf,
			document = null,
			skjemaurl = null
		)

		val kvitteringsVedlegg = repo.lagreVedlegg(
			mapTilVedleggDb(kvitteringsVedleggDto, soknadDto.id!!)
		)
		repo.saveFilDbData(
			soknadDto.innsendingsId!!,
			FilDbData(
				id = null, vedleggsid = kvitteringsVedlegg.id!!,
				filnavn = "kvittering.pdf", mimetype = Mimetype.applicationSlashPdf.value,
				storrelse = kvittering.size, antallsider = AntallSider().finnAntallSider(kvittering),
				data = kvittering, opprettetdato = kvitteringsVedlegg.opprettetdato
			)
		)

		// Oppdaterer kvitteringsvedlegget med ny id fra database
		return kvitteringsVedleggDto.copy(id = kvitteringsVedlegg.id)
	}

	private fun addDummyHovedDokumentToSoknad(soknadDto: DokumentSoknadDto): DokumentSoknadDto {
		val operation = InnsenderOperation.SEND_INN.name

		// Hvis ettersending, så må det genereres et dummy hoveddokument
		val dummySkjema = try {
			val person = soknadDto.brukerId?.let { if (it.isNotEmpty()) pdlInterface.hentPersonData(it) else null }
			val sammensattNavn = listOfNotNull(person?.fornavn, person?.mellomnavn, person?.etternavn).joinToString(" ")
			PdfGenerator().lagForsideEttersending(soknadDto, sammensattNavn)
		} catch (e: Exception) {
			exceptionHelper.reportException(e, operation, soknadDto.tema)
			throw BackendErrorException(
				message = "Feil ved generering av forside for ettersendingssøknad ${soknadDto.innsendingsId}",
				cause = e
			)
		}
		val hovedDokumentDto = soknadDto.vedleggsListe.firstOrNull { it.erHoveddokument && !it.erVariant }
			?: lagVedleggDto(
				vedleggService.opprettHovedddokumentVedlegg(
					mapTilSoknadDb(
						soknadDto, soknadDto.innsendingsId!!,
						mapTilSoknadsStatus(soknadDto.status, null)
					),
					KodeverkSkjema(
						tittel = soknadDto.tittel,
						skjemanummer = soknadDto.skjemanr,
						beskrivelse = soknadDto.tittel,
						tema = soknadDto.tema
					)
				), null
			)

		val hovedDokFil = repo.hentFilerTilVedlegg(soknadDto.innsendingsId!!, hovedDokumentDto.id!!)
		if (hovedDokFil.isNotEmpty() && hovedDokFil.first().data != null) {
			return soknadService.hentSoknad(soknadDto.id!!)
		}
		val oppdatertSoknad = soknadService.hentSoknad(soknadDto.id!!)
		filService.lagreFil(
			oppdatertSoknad, FilDto(
				vedleggsid = hovedDokumentDto.id!!,
				id = null,
				filnavn = hovedDokumentDto.vedleggsnr!!,
				mimetype = Mimetype.applicationSlashPdf,
				storrelse = dummySkjema.size,
				antallsider = 1,
				data = dummySkjema,
				opprettetdato = OffsetDateTime.now()
			),
			true
		)

		return soknadService.hentSoknad(soknadDto.innsendingsId!!)
	}

	private fun lagKvittering(
		innsendtSoknadDto: DokumentSoknadDto,
		opplastedeVedlegg: List<VedleggDto>, manglendePakrevdeVedlegg: List<VedleggDto>
	): KvitteringsDto {
		val hoveddokumentVedleggsId = innsendtSoknadDto.vedleggsListe.hovedDokument?.id
		val innsendingsId = innsendtSoknadDto.innsendingsId!!

		val hoveddokumentFilId = if (hoveddokumentVedleggsId != null && !innsendtSoknadDto.erEttersending && innsendtSoknadDto.visningsType != VisningsType.nologin) {
			repo.findAllByVedleggsid(innsendingsId, hoveddokumentVedleggsId).firstOrNull()?.id
		} else {
			null
		}

		val hovedDokumentRef = lenkeTilDokument(
			innsendingsId,
			hoveddokumentVedleggsId,
			hoveddokumentFilId
		)

		val innsendteVedlegg =
			opplastedeVedlegg.filter { !it.erHoveddokument }.map { InnsendtVedleggDto(it.vedleggsnr ?: "", it.label) }

		val skalSendesAvAndre = innsendtSoknadDto.vedleggsListe.skalSendesAvAndre
			.map {
				InnsendtVedleggDto(
					vedleggsnr = it.vedleggsnr ?: "",
					tittel = it.label,
					url = null,
					opplastingsValgKommentarLedetekst = it.opplastingsValgKommentarLedetekst,
					opplastingsValgKommentar = it.opplastingsValgKommentar
				)
			}

		val skalEtterSendes = manglendePakrevdeVedlegg.map {
			InnsendtVedleggDto(
				vedleggsnr = it.vedleggsnr ?: "",
				tittel = it.label,
				url = null,
				opplastingsValgKommentarLedetekst = it.opplastingsValgKommentarLedetekst,
				opplastingsValgKommentar = it.opplastingsValgKommentar
			)
		}

		val blirIkkeInnsendt = innsendtSoknadDto.vedleggsListe.sendesIkke
			.map {
				InnsendtVedleggDto(
					vedleggsnr = it.vedleggsnr ?: "",
					tittel = it.label,
					url = null,
					opplastingsValgKommentarLedetekst = it.opplastingsValgKommentarLedetekst,
					opplastingsValgKommentar = it.opplastingsValgKommentar
				)
			}

		val levertTidligere = (innsendteVedlegg(
			innsendtSoknadDto.opprettetDato, innsendtSoknadDto.vedleggsListe
		) + innsendtSoknadDto.vedleggsListe.tidligereLevert
			)
			.map {
				InnsendtVedleggDto(
					vedleggsnr = it.vedleggsnr ?: "",
					tittel = it.label,
					url = null,
					opplastingsValgKommentarLedetekst = it.opplastingsValgKommentarLedetekst,
					opplastingsValgKommentar = it.opplastingsValgKommentar
				)
			}

		val navKanInnhente = innsendtSoknadDto.vedleggsListe.navKanInnhente
			.map {
				InnsendtVedleggDto(
					vedleggsnr = it.vedleggsnr ?: "",
					tittel = it.label,
					url = null,
					opplastingsValgKommentarLedetekst = it.opplastingsValgKommentarLedetekst,
					opplastingsValgKommentar = it.opplastingsValgKommentar
				)
			}

		return KvitteringsDto(
			innsendingsId = innsendingsId,
			label = innsendtSoknadDto.tittel,
			mottattdato = innsendtSoknadDto.innsendtDato!!,
			hoveddokumentRef = hovedDokumentRef,
			innsendteVedlegg = innsendteVedlegg,
			skalEttersendes = skalEtterSendes,
			skalSendesAvAndre = skalSendesAvAndre,
			levertTidligere = levertTidligere,
			sendesIkkeInn = blirIkkeInnsendt,
			navKanInnhente = navKanInnhente,
			ettersendingsfrist = beregnInnsendingsfrist(innsendtSoknadDto)
		)
	}

	private fun beregnInnsendingsfrist(innsendtSoknadDto: DokumentSoknadDto): OffsetDateTime {
		return if (innsendtSoknadDto.erEttersending) {
			innsendtSoknadDto.forsteInnsendingsDato!!.plusDays(
				innsendtSoknadDto.fristForEttersendelse ?: Constants.DEFAULT_FRIST_FOR_ETTERSENDELSE
			)
		} else {
			innsendtSoknadDto.innsendtDato!!.plusDays(
				innsendtSoknadDto.fristForEttersendelse ?: Constants.DEFAULT_FRIST_FOR_ETTERSENDELSE
			)
		}
	}

	private fun lenkeTilDokument(innsendingsId: String, vedleggsId: Long?, filId: Long?) =
		if (filId == null) null else "frontend/v1/soknad/$innsendingsId/vedlegg/$vedleggsId/fil/$filId"

	fun getFiles(innsendingId: String, uuids: List<String>): List<SoknadFile> {
		logger.info("$innsendingId: Skal hente ${uuids.joinToString(",")}")

		// Sjekk om det er noen hendelser for søknaden
		val hendelseDbData = repo.hentHendelse(innsendingId)
		if (hendelseDbData.isEmpty()) {
			logger.info("$innsendingId: ikke funnet innslag for søknad i hendelsesloggen")
			return emptySoknadFilesWithStatus(uuids, SoknadFile.FileStatus.notfound)
		}

		// Sjekk om søknaden er arkivert
		val erArkivert = hendelseDbData.any { it.hendelsetype == HendelseType.Arkivert }
		if (erArkivert) {
			logger.info("$innsendingId: søknaden er allerede arkivert")
		}

		return fetchSoknadFiles(innsendingId, uuids, erArkivert)
	}

	private fun fetchSoknadFiles(innsendingId: String, uuids: List<String>, erArkivert: Boolean): List<SoknadFile> {
		try {
			val soknadDbData = repo.hentSoknadDb(innsendingId)
			val vedleggDbDatas = repo.hentAlleVedleggGittSoknadsid(soknadDbData.id!!)
			val soknadUuids = vedleggDbDatas.map { it.uuid }.toList()

			// Sjekk om alle vedlegg finnes for søknaden
			if (uuids.any { !soknadUuids.contains(it) }) {
				logger.warn("$innsendingId: Forsøk på henting av vedlegg som ikke eksisterer for angitt søknad")
				return emptySoknadFilesWithStatus(uuids, SoknadFile.FileStatus.notfound)
			}

			// Sjekk om alle vedlegg er lastet opp
			val mergedVedlegg = mergeOgReturnerVedlegg(innsendingId, uuids, vedleggDbDatas, soknadDbData.visningstype!!)
			if (mergedVedlegg.any { it.document == null }) {
				logger.warn(
					"$innsendingId: Følgende vedlegg mangler opplastet fil: ${
						mergedVedlegg.filter { it.document == null }.map { it.uuid }
					}. " +
						"Følgende vedlegg har opplastet fil: ${mergedVedlegg.filter { it.document != null }}"
				)
			}

			// Har uuids og matchende vedleggsliste med filene som skal returneres til soknadsarkiverer
			val idResult = mapToSoknadFiles(uuids, mergedVedlegg, erArkivert, innsendingId)

			val hentet = idResult.joinToString(",") { it.id + "-" + it.fileStatus + ": size=" + it.content?.size }
			logger.info("$innsendingId: Hentet $hentet")
			return idResult

		} catch (e: ResourceNotFoundException) {
			logger.info("$innsendingId: søknaden er slettet")
			return emptySoknadFilesWithStatus(uuids, SoknadFile.FileStatus.deleted)
		}
	}

	private fun emptySoknadFilesWithStatus(
		uuids: List<String>,
		fileStatus: SoknadFile.FileStatus
	): List<SoknadFile> {
		return uuids.map {
			SoknadFile(
				id = it,
				content = null,
				createdAt = null,
				fileStatus = fileStatus
			)
		}
			.toList()
	}

	private fun mapToSoknadFiles(
		vedleggUuids: List<String>,
		mergedVedlegg: List<VedleggDto>,
		erArkivert: Boolean,
		innsendingId: String
	): List<SoknadFile> {
		val idResult = vedleggUuids
			.map { uuid ->
				mergedVedlegg.firstOrNull { it.uuid == uuid } ?: VedleggDto(
					tittel = "",
					label = "",
					erHoveddokument = false,
					uuid = uuid,
					erVariant = false,
					erPdfa = false,
					erPakrevd = false,
					opplastingsStatus = OpplastingsStatusDto.IkkeValgt,
					opprettetdato = OffsetDateTime.now(),
					document = null
				)
			}
			.map {
				SoknadFile(
					id = it.uuid!!,
					fileStatus = if (it.document != null && it.document!!.isNotEmpty()) SoknadFile.FileStatus.ok else if (erArkivert) SoknadFile.FileStatus.deleted else SoknadFile.FileStatus.notfound,
					content = it.document,
					createdAt = it.innsendtdato
				)
			}
			.onEach {
				if (it.fileStatus != SoknadFile.FileStatus.ok) {
					logger.info("$innsendingId: Failed to find vedlegg with uuid '${it.id}' in database")
				}
			}
		return idResult
	}

	private fun mergeOgReturnerVedlegg(
		innsendingId: String,
		vedleggsUuids: List<String>,
		soknadVedlegg: List<VedleggDbData>,
		visningsType: VisningsType,
	): List<VedleggDto> {
		val fetchFromBucket = soknadVedlegg.any { it.fileIds?.isNotEmpty() == true }
		return if (fetchFromBucket) {
			vedleggsUuids.map { vedleggUuid ->
				val vedleggDto = soknadVedlegg.first { it.uuid == vedleggUuid }
				val document = if (vedleggDto.fileIds.isNullOrEmpty()) null else {
					logger.info("$innsendingId: Henter filer for vedlegg med uuid $vedleggUuid, filIds: ${vedleggDto.fileIds}")
					val namespace = visningsType.getFileStorageNamespace()
					documentService.mergeFiles(namespace, innsendingId.toUUID(), vedleggDto.fileIds!!)
				}
				vedleggDto.toDto(document)
			}
		} else {
			filService.hentOgMergeVedleggsFiler(
				innsendingId,
				soknadVedlegg.filter { vedleggsUuids.contains(it.uuid) }
			)
		}
	}

}

typealias EttersendingsId = UUID
