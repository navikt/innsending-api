# 0001 Monitorering av kall mot eksterne applikasjoner

Status: vedtatt, desember 2026. Sak: #555.

## Kontekst

Feil mot eksterne applikasjoner ble logget ulikt. Samme feil kunne gi flere feillinjer, og noen feil ble ikke logget. Slack varslet om enkeltlinjer, så korte nettverksfeil mot PDL og Arena ga varsler som ingen trengte å følge opp. Ingen metrikk viste feilrate per integrasjon.

## Beslutning

Vi samler logging, feilklassifisering og metrikker for kall mot eksterne applikasjoner i et felles lag som omslutter hele det logiske kallet, inkludert nye forsøk.

- Hvert feilet kall logges én gang med faste strukturerte felt. Vi logger ikke response body fra den eksterne appen, fordi den kan inneholde personopplysninger.
- Feil fra eksterne applikasjoner eksponeres gjennom et felles unntak, så den som kaller selv bestemmer om vi skal bruke en reserveløsning.
- Tokenfeil gjelder Texas og ikke appen vi kaller, så de holdes utenfor integrasjonsovervåkingen og går videre uendret.
- Metrikkene måler logiske kall og nye forsøk. Varsler for eksterne integrasjoner bygger på disse metrikkene og ikke på enkeltlinjer i loggen.

Se [logging av kall mot eksterne applikasjoner](../logging.md#kall-mot-eksterne-applikasjoner) for hvordan løsningen brukes og hvilke loggfelt, feilkategorier og metrikker som gjelder.

## Alternativer vi valgte bort

Vi valgte bort en interceptor i HTTP-klientene. En interceptor ser bare enkeltforsøk, ikke det samlede logiske kallet med nye forsøk. Standard HTTP-klientmetrikker fra OpenTelemetry dekker allerede enkeltforsøk.

## Konsekvenser

- Nye integrasjoner og endringer i eksisterende integrasjoner skal bruke det felles laget for eksterne kall.
- Overvåking og varsling for integrasjoner settes opp på metrikkene, ikke på enkeltlinjer i loggen.
