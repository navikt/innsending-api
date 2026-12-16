# Logging

## Kall mot eksterne applikasjoner

Kall mot eksterne applikasjoner skal logges, klassifiseres og måles på samme måte i `innsending-api`.

### Slik bruker du ExternalCalls

Kall mot eksterne applikasjoner går gjennom `ExternalCalls.call` eller `ExternalCalls.callSuspend`, med en verdi fra `ExternalOperation`. Hver operasjon hører til en verdi i `ExternalApp`.

### Loggfelt

`ExternalCalls` klassifiserer feilen og logger den én gang. Logglinjene har disse feltene:

| Felt | Verdi |
| --- | --- |
| `error_category` | `external_integration` |
| `external_app` | Appnavnet i Nais, for eksempel `pdl-api` |
| `external_operation` | For eksempel `hent-maalgrupper`. Mangler på linjer om nye forsøk |
| `failure_type` | `connection`, `timeout`, `http_4xx`, `http_5xx`, `graphql_error` eller `unknown` |
| `http_status` | Statuskoden, når appen svarte |
| `attempts` | Totalt antall forsøk, når kallet feiler etter nye forsøk |

Vi logger ikke response body fra appen, fordi den kan inneholde personopplysninger. Ved ukjente feil og decoding-feil logger vi bare unntakstypene. Ved GraphQL-feil logger vi bare feilkodene.

### Loggnivå og feilklassifisering

Loggnivået følger utfallet av kallet:

- Et forsøk som skal prøves på nytt, logges som `WARN`. Klienten kaller `ExternalCalls.retrying`.
- Et kall vi gir opp, logges som `ERROR`. Når klienten har gjort nye forsøk, pakker den feilen i `ExternalRetriesExhaustedException`, slik at totalt antall forsøk logges i `attempts`.
- Statusene 400, 404, 409 og 422 betyr at appen svarte, men ikke hadde data. De logges som `WARN` med utfallet `client_error`. Det samme gjelder GraphQL-feil der alle kodene er `not_found` eller `bad_request`.
- En GraphQL-response med `errors` eller uten `data` er et feilet kall.

### Unntakshåndtering

`ExternalCalls` kaster `ExternalIntegrationException`. Den som kaller, bestemmer om vi skal bruke en reserveløsning. Når unntaket når `RestExceptionHandler`, logger vi `WARN`. Vi svarer 503 ved utfallet `failure` og 500 ved `client_error`.

Tokenfeil gjelder Texas og ikke appen vi kaller. De går videre uendret.

### Metrikker og varsler

Metrikkene teller logiske kall, med nye forsøk inkludert:

- `innsendingapi_external_call_seconds{external_app, operation, outcome, failure_type}`
- `innsendingapi_external_call_retries_total{external_app, failure_type}`

Alle gyldige kombinasjoner av labels starter på 0 ved oppstart. Ellers gir `increase()` 0 for den første feilen i en ny serie.

Varsler for integrasjoner bygger på metrikkene og ikke på enkeltlinjer. Varselet for enkeltlinjer på nivået `error` filtrerer bort `error_category="external_integration"`.
