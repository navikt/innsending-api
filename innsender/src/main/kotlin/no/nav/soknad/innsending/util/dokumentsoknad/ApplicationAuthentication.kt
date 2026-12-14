package no.nav.soknad.innsending.util.dokumentsoknad

import no.nav.soknad.innsending.repository.domain.enums.AuthMode
import no.nav.soknad.innsending.safselvbetjening.generated.enums.Kanal

fun AuthMode?.isUnauthenticatedSubmission() = this == AuthMode.UNAUTHENTICATED

// The archive channel remains available after the local application has been deleted.
fun Kanal?.isUnauthenticatedSubmission() = this == Kanal.NAV_NO_UINNLOGGET
