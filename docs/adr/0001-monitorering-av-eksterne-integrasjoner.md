# 0001 Monitorering av kall mot eksterne applikasjoner

Status: vedtatt, desember 2026. Sak: #555.

## Kontekst

Feil mot eksterne applikasjoner ble logget ulikt. Samme feil kunne gi flere linjer på nivået `error`, og noen feil ble ikke logget. Slack varslet om enkeltlinjer, så korte nettverksfeil mot PDL og Arena ga varsler som ingen trengte å følge opp. Ingen metrikk viste feilrate per integrasjon.

## Beslutning

Kall mot eksterne applikasjoner går gjennom `ExternalCalls.call` eller `ExternalCalls.callSuspend`, med en verdi fra `ExternalOperation`. Hver operasjon hører til en verdi i `ExternalApp`.

`ExternalCalls` klassifiserer feilen og logger den én gang. Linjene har disse feltene:

| Felt | Verdi |
|---|---|
| `error_category` | `external_integration` |
| `external_app` | Appnavnet i Nais, for eksempel `pdl-api` |
| `external_operation` | For eksempel `hent-maalgrupper`. Mangler på linjer om nye forsøk |
| `failure_type` | `connection`, `timeout`, `http_4xx`, `http_5xx`, `graphql_error` eller `unknown` |
| `http_status` | Statuskoden, når appen svarte |
| `attempts` | Totalt antall forsøk, når kallet feiler etter nye forsøk |

Nivåene følger utfallet:

- Et forsøk som skal prøves på nytt, logges som WARN. Klienten kaller `ExternalCalls.retrying`.
- Et kall vi gir opp, logges som ERROR. Når klienten har gjort nye forsøk, pakker den feilen i `ExternalRetriesExhaustedException`, slik at totalt antall forsøk logges i `attempts`.
- Statusene 400, 404, 409 og 422 betyr at appen svarte, men ikke hadde data. De logges som WARN med utfallet `client_error`. Det samme gjelder GraphQL-feil der alle kodene er `not_found` eller `bad_request`.
- Et GraphQL-svar med `errors` eller uten `data` er et feilet kall.
- Feilsvaret fra appen logges ikke, fordi det kan inneholde personopplysninger. Ved ukjente feil og decoding-feil logger vi bare unntakstypene. Ved GraphQL-feil logger vi bare feilkodene.

`ExternalCalls` kaster `ExternalIntegrationException`. Den som kaller, bestemmer om vi skal bruke en reserveløsning. Når unntaket når `RestExceptionHandler`, logger vi WARN. Vi svarer 503 ved utfallet `failure` og 500 ved `client_error`.

Tokenfeil gjelder Texas og ikke appen vi kaller. De går videre uendret.

Metrikkene teller logiske kall, med nye forsøk inkludert:

- `innsendingapi_external_call_seconds{external_app, operation, outcome, failure_type}`
- `innsendingapi_external_call_retries_total{external_app, failure_type}`

Alle gyldige kombinasjoner av labels starter på 0 ved oppstart. Ellers gir `increase()` 0 for den første feilen i en ny serie.

Varsler for integrasjoner bygger på metrikkene og ikke på enkeltlinjer. Varselet for enkeltlinjer på nivået `error` filtrerer bort `error_category="external_integration"`.

## Konsekvenser

- Nye integrasjoner og endringer i eksisterende integrasjoner skal bruke `ExternalCalls`.
- Vi bruker ikke en interceptor i HTTP-klientene. En interceptor ser bare enkeltforsøk, og OpenTelemetry-metrikken `http_client_request_duration_seconds` dekker det allerede.
