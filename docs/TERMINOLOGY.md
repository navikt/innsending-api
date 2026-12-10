# Norwegian-to-English terminology

Use this dictionary when naming variables, types, functions, API values, and other concepts in new code. It lists
Norwegian domain terms where several English translations are possible, so that new code uses the same name for the
same concept. It follows the
[terminology in skjemabygging-formio](https://github.com/navikt/skjemabygging-formio/blob/main/docs/TERMINOLOGY.md).

Choose names based on the role a concept has in the specific context.

| Norwegian             | Preferred English              | Guidance                                                                                               |
| --------------------- | ------------------------------ | ------------------------------------------------------------------------------------------------------ |
| avsender              | sender                         | The sender may be the user or someone acting on the user's behalf.                                     |
| bruker                | user                           |                                                                                                        |
| ettersendelsesfrist   | subsequent submission deadline |                                                                                                        |
| ettersending          | subsequent submission          | A separate submission that adds documentation to an earlier application.                               |
| hoveddokument         | main document                  |                                                                                                        |
| innlogget innsending  | authenticated submission       | Matches `AuthMode.AUTHENTICATED`.                                                                      |
| innsending            | submission                     |                                                                                                        |
| innsendings-ID        | submission ID                  | Prefer `submissionId` internally. Keep `innsendingsId` in existing API fields, URLs, and the database. |
| legitimasjon          | identity document              | The identity document has the attachment code K2.                                                      |
| søknad                | application                    |                                                                                                        |
| tilleggsstønad        | supplementary benefits         |                                                                                                        |
| uinnlogget innsending | unauthenticated submission     | Matches `AuthMode.UNAUTHENTICATED`.                                                                    |
| vedlegg               | attachment                     |                                                                                                        |
| vedleggskode          | attachment code                | Prefer `attachmentCode` in code. Existing code also uses `vedleggsnr`.                                 |

## Existing names

Do not rename existing API fields, enum values, database columns, or Kafka fields solely to follow this dictionary.
This includes `innsendingsId`, `ettersendingsId`, `tema`, and `VisningsType.ettersending`. Map them to the preferred
English terms where new code uses them.
