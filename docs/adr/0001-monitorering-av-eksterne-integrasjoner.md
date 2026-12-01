# 0001 Monitorering av kall mot eksterne applikasjoner

Status: vedtatt, desember 2026. Sak: #555.

## Kontekst

Feil mot eksterne applikasjoner ble logget ulikt. Samme feil kunne gi flere linjer på nivået `error`, og noen feil ble ikke logget. Slack varslet om enkeltlinjer, så korte nettverksfeil mot PDL og Arena ga varsler som ingen trengte å følge opp. Ingen metrikk viste feilrate per integrasjon.

## Beslutning

Kall mot eksterne applikasjoner går gjennom `ExternalCalls.call` eller `ExternalCalls.callSuspend`, med en verdi fra `ExternalApp` og et fast operasjonsnavn.

`ExternalCalls` klassifiserer feilen og logger den én gang. Linjene har disse feltene:

| Felt | Verdi |
|---|---|
| `error_category` | `external_integration` |
| `external_app` | Appnavnet i Nais, for eksempel `pdl-api` |
| `external_operation` | For eksempel `hent-maalgrupper`. Mangler på linjer om nye forsøk når klienten ikke vet operasjonen, som i PDL-klienten |
| `failure_type` | `connection`, `timeout`, `http_4xx`, `http_5xx`, `graphql_error` eller `unknown` |
| `http_status` | Statuskoden, når appen svarte |

Nivåene følger utfallet:

- Et forsøk som skal prøves på nytt, logges som WARN med `attempt` og `max_attempts`. Klienten kaller `ExternalCalls.retrying`.
- Et kall vi gir opp, logges som ERROR.
- Statusene 400, 404, 409 og 422 betyr at appen svarte, men ikke hadde data. De logges som WARN med utfallet `client_error`. Det samme gjelder GraphQL-feil der alle kodene er `not_found` eller `bad_request`.
- Et GraphQL-svar med `errors` eller uten `data` er et feilet kall. Klienten sjekker svaret inne i `ExternalCalls`, så det ikke telles som vellykket.
- Feilsvaret fra appen logges ikke, fordi det kan inneholde personopplysninger. Ved ukjente feil og feil i avkodingen av svaret logger vi bare unntakstypene. Ved GraphQL-feil logger vi bare feilkodene, og bare når de har et fast format. Et brudd mens svaret leses, kan få typen `unknown` hvis det kommer innpakket i en avkodingsfeil.

`ExternalCalls` kaster `ExternalIntegrationException`. Den som kaller, bestemmer om vi skal bruke en reserveløsning. Når unntaket når `RestExceptionHandler`, logger vi WARN. Vi svarer 503 ved utfallet `failure` og 500 ved `client_error`.

Tokenfeil gjelder Texas og ikke appen vi kaller. De går videre uendret.

Metrikkene teller logiske kall, med nye forsøk inkludert:

- `innsendingapi_external_call_seconds{external_app, operation, outcome, failure_type}`
- `innsendingapi_external_call_retries_total{external_app, failure_type}`

Varsler for integrasjoner bygger på metrikkene og ikke på enkeltlinjer. Varselet for enkeltlinjer på nivået `error` filtrerer bort `error_category="external_integration"`.

## Konsekvenser

- Nye integrasjoner og endringer i eksisterende integrasjoner skal bruke `ExternalCalls`. PDL og Arena følger standarden fra første versjon. De andre integrasjonene flyttes over i egne saker.
- Vi bruker ikke en interceptor i HTTP-klientene. En interceptor ser bare enkeltforsøk, og OpenTelemetry-metrikken `http_client_request_duration_seconds` dekker det allerede.
