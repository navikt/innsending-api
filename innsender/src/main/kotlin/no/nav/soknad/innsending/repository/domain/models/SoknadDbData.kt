package no.nav.soknad.innsending.repository.domain.models

import jakarta.persistence.*
import no.nav.soknad.innsending.model.AvsenderDto
import no.nav.soknad.innsending.model.BrukerDto
import no.nav.soknad.innsending.model.VisningsType
import no.nav.soknad.innsending.repository.domain.enums.ArkiveringsStatus
import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import no.nav.soknad.innsending.repository.domain.utils.ApplicationOwnerConverter
import no.nav.soknad.innsending.repository.domain.utils.AvsenderDtoConverter
import no.nav.soknad.innsending.repository.domain.utils.BrukerDtoConverter
import no.nav.soknad.innsending.util.Constants
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.LocalDateTime
import java.time.OffsetDateTime

@Entity
@Table(name = "soknad")
data class SoknadDbData(
	@Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(name = "id") val id: Long?,
	@Column(name = "innsendingsid") val innsendingsid: String,
	@Column(name = "tittel", columnDefinition = "varchar") val tittel: String,
	@Column(name = "skjemanr", columnDefinition = "varchar") val skjemanr: String,
	@Column(name = "tema", columnDefinition = "varchar") val tema: String,
	@Column(name = "spraak", columnDefinition = "varchar") val spraak: String?,
	@Column(name = "status", columnDefinition = "varchar") val status: SoknadsStatus,
	@Column(name = "brukerid", columnDefinition = "varchar") val brukerid: String?,
	@Column(name = "ettersendingsid", columnDefinition = "varchar") val ettersendingsid: String?,
	@Column(name = "opprettetdato", columnDefinition = "TIMESTAMP WITH TIME ZONE") val opprettetdato: LocalDateTime,
	@Column(name = "endretdato", columnDefinition = "TIMESTAMP WITH TIME ZONE") val endretdato: LocalDateTime?,
	@Column(name = "innsendtdato", columnDefinition = "TIMESTAMP WITH TIME ZONE") val innsendtdato: LocalDateTime?,
	@Column(name = "visningssteg", columnDefinition = "long") val visningssteg: Long? = 0,
	@Column(
		name = "visningstype",
		columnDefinition = "varchar"
	) val visningstype: VisningsType? = if (ettersendingsid != null) VisningsType.ettersending else VisningsType.dokumentinnsending,
	@Column(name = "kanlasteoppannet", columnDefinition = "boolean") val kanlasteoppannet: Boolean? = true,
	@Column(
		name = "forsteinnsendingsdato",
		columnDefinition = "TIMESTAMP WITH TIME ZONE"
	) val forsteinnsendingsdato: LocalDateTime?,
	@Column(
		name = "ettersendingsfrist",
		columnDefinition = "int"
	) val ettersendingsfrist: Long? = Constants.DEFAULT_FRIST_FOR_ETTERSENDELSE,
	@Column(name = "arkiveringsstatus", columnDefinition = "varchar") val arkiveringsstatus: ArkiveringsStatus,
	@Column(name = "applikasjon", columnDefinition = "varchar") val applikasjon: String?,
	@Column(name = "skalslettesdato", columnDefinition = "TIMESTAMP WITH TIME ZONE") val skalslettesdato: OffsetDateTime,
	@Column(name = "ernavopprettet", columnDefinition = "boolean") val ernavopprettet: Boolean? = false,
	@Column(name = "brukertype", columnDefinition = "varchar") val brukertype: BrukerDto.IdType?,
	@Convert(converter = AvsenderDtoConverter::class)
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "avsender", columnDefinition = "jsonb") val avsender: AvsenderDto? = null,
	@Convert(converter = BrukerDtoConverter::class)
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "affecteduser", columnDefinition = "jsonb") val affecteduser: BrukerDto? = null,
	@Column(name = "grantuserdigitalaccess", columnDefinition = "boolean") val grantuserdigitalaccess: Boolean? = null,
	@Convert(converter = ApplicationOwnerConverter::class)
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "owner", columnDefinition = "jsonb", updatable = false) val owner: ApplicationOwner? = null,
	@Column(name = "auth_mode", columnDefinition = "varchar", nullable = false, updatable = false) val authMode: AuthMode = AuthMode.AUTHENTICATED,

	)
