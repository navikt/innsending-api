# Logging

## Kall mot eksterne applikasjoner

Alle kall mot eksterne applikasjoner går gjennom `ExternalCalls`, med en verdi fra `ExternalOperation`. Hver operasjon hører til en verdi i `ExternalApp`.

### Loggfelt

`ExternalCalls` klassifiserer feilen og logger den én gang med disse feltene:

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

- `ExternalCalls` logger forsøk som skal prøves på nytt som `WARN`.
- `ExternalCalls` logger et kall vi gir opp som `ERROR`. Når klienten har gjort nye forsøk, pakker den feilen i `ExternalRetriesExhaustedException` så `ExternalCalls` kan sette `attempts`.
- Statusene 400, 404, 409 og 422 betyr normalt at appen svarte, men ikke hadde data. `ExternalCalls` logger dem som `WARN` med utfallet `client_error`. Det samme gjelder GraphQL-feil der alle kodene er `not_found` eller `bad_request`. For `texas` er alle 4xx-svar uventede feil og logges som `ERROR` med utfallet `failure`.
- En GraphQL-response med `errors` eller uten `data` er et feilet kall.

### Unntakshåndtering

`ExternalCalls` kaster `ExternalIntegrationException`. Den som kaller, bestemmer om vi skal bruke en reserveløsning. Når unntaket når `RestExceptionHandler`, logger vi `WARN` og returnerer 503 ved `failure` og 500 ved `client_error`.

Kall mot `texas` (maskintoken, tokenutveksling og introspeksjon) går også gjennom `ExternalCalls`. Klientene oversetter feil til `TokenServiceUnavailableException` uten `cause` eller responsinnhold, og legger på trygge diagnostikkfelt (`identity_provider`, `target`, `exception_types` og `http_status` også når svaret var 200 men tolkningen feilet). For `texas` logger `ExternalCalls` bare unntakstypene, aldri rå feilmeldinger. Når `TokenServiceUnavailableException` oppstår under et kall mot en annen ekstern app, sender den ytre `ExternalCalls` unntaket videre uendret så feilen bare teller mot `texas`. I `RestExceptionHandler` logger `TokenServiceUnavailableException` som `WARN` og returnerer 503.

### Metrikker og varsler

Metrikkene teller logiske kall, med nye forsøk inkludert:

- `innsendingapi_external_call_seconds{external_app, operation, outcome, failure_type}`
- `innsendingapi_external_call_retries_total{external_app, failure_type}`

Alle gyldige kombinasjoner av labels starter på 0 ved oppstart. Ellers gir `increase()` 0 for den første feilen i en ny serie.

Varsler for integrasjoner bygger på metrikkene. Varselet for enkeltlinjer på nivået `error` filtrerer bort `error_category="external_integration"`.

### Hvorfor det er løst slik

Tidligere logget vi feil mot eksterne applikasjoner ulikt. Samme feil kunne gi flere linjer på nivået `error`, noen feil ble ikke logget, og ingen metrikk viste feilrate per integrasjon. Fordi Slack varslet om enkeltlinjer, ga korte nettverksfeil mot PDL og Arena varsler som ingen trengte å følge opp.

Vi la logging og metrikker i `ExternalCalls` rundt hele det logiske kallet i stedet for i en HTTP-interceptor. En interceptor ser bare enkeltforsøk, og OpenTelemetry-metrikken `http_client_request_duration_seconds` dekker allerede enkeltforsøk.
