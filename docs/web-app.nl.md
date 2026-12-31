# Webapplicatie: configuratie en technische opmerkingen

[English](web-app.md) | Nederlands

Wat de pagina toont, staat in de [README](../README.nl.md#webapplicatie-apache-echarts);
deze pagina beschrijft hoe de applicatie haar gegevens ophaalt, haar configuratie, haar
JSON-API en hoe je ze in productie draait. De configuratie staat in
[`web/conf/application.conf`](../web/conf/application.conf).

Een overzicht van wat er gebeurt na **Show** staat in het
[request/response-diagram](request-flow.pdf): de requests van de browser naar de server,
hoe de server antwoordt uit het geheugen (de dagen die nog veranderen), uit de cache of
via Elia en ENTSO-E, de achtergrondtaken die het geheugen bijwerken en de cache vullen, en
de optionele status- en request-LED op een ledstrip. Het diagram is in het Engels.

## Uitvoeren

```
sbt web/run
```

start de applicatie in ontwikkelmodus op <http://localhost:9000>. Start ze met de
omgevingsvariabele `ENTSOE_API_KEY` om day-aheadprijzen te tonen (zie
[Day-aheadprijzen](#day-aheadprijzen)).

## Gegevens van Elia ophalen

De pagina haalt een periode dag per dag op, zodat dagen in de cache hergebruikt worden
(zie [Cache](../README.nl.md#cache) in de README): eerst de gegevens van PV en wind, dan
de productiegegevens, die 12 requests naar Elia per dag kosten, en de grensoverschrijdende
stromen, één request per dag. Productiegegevens en grensoverschrijdende stromen worden
tegelijk opgehaald en delen samen `eliaods.parallelism` requests. Een dag die niet
opgehaald kan worden, wordt met een waarschuwing overgeslagen en als gat getoond. De dagen
waarvan de gegevens nog veranderen (gisteren, vandaag en de dagen erna), worden niet voor
elke request bij Elia opgehaald, maar met een interval: zie [Recente dagen: met een
interval opgehaald](#recente-dagen-met-een-interval-opgehaald). Een request die de browser
annuleert voordat er een antwoord komt (alleen gezien in headless Chrome), wordt opnieuw
gedaan, hoogstens twee keer.

Elia ververst zijn bijna-realtime datasets om de paar minuten. Gedurende een twintigtal
seconden ontbreken vandaag en de dagen erna dan, of zijn ze onvolledig. Zo'n dag wordt om
de 5 seconden opnieuw opgevraagd, gedurende hoogstens 30 seconden per dataset, zodat het
laden iets langer kan duren.

De bronnen beginnen op verschillende datums. Dagen vóór de eerste dag van een bron worden
niet opgevraagd, en de beschikbaarheidstijdlijn toont ze als niet beschikbaar. Geen
periode kan vóór `eliaods.earliest-date` beginnen, of vóór de eerste dag van alle bronnen
als die later valt (prijzen tellen alleen mee met een ENTSO-E API-sleutel).

| Instelling | Standaard | |
|---|---|---|
| `eliaods.parallelism` | 4 | Aantal dagen dat tegelijk opgehaald wordt (1 = één dag tegelijk); ook de omgevingsvariabele `ELIAODS_PARALLELISM` |
| `eliaods.max-period-days` | 31 | Maximaal aantal dagen van een periode |
| `eliaods.earliest-date` | 2015-01-01 | De eerste dag waarop een periode kan beginnen, als een bron dan al gegevens heeft |
| `eliaods.data-start.production` | 2020-01-01 | De eerste dag van de productiegegevens (Elia-dataset ods201) |
| `eliaods.data-start.pv-wind` | 2020-10-01 | De eerste dag van de gegevens van PV en wind |
| `eliaods.data-start.prices` | 2015-01-05 | De eerste dag van de day-aheadprijzen |
| `eliaods.data-start.cross-border` | 2015-01-01 | De eerste dag van de grensoverschrijdende stromen (Elia-datasets ods026 en ods160) |

De requests naar Elia gebruiken een blokkerende HTTP-client en draaien daarom op een eigen
threadpool, `elia-dispatcher`, in plaats van op de standaard execution context van Play.
Houd de `fixed-pool-size` (8) minstens zo groot als `eliaods.parallelism`, zodat de dagen
van een periode parallel opgehaald worden.

## Voorspellingen

De pagina kan dagen na vandaag tonen (alleen voorspellingen), tot `eliaods.forecast-days`
(standaard 5) dagen vooruit. Elia publiceert PV-voorspellingen ongeveer 10 dagen vooruit
en windvoorspellingen ongeveer 6 dagen vooruit: een dag zonder windvoorspelling wordt met
een waarschuwing overgeslagen.

## Day-aheadprijzen

De pagina toont day-aheadprijzen als de server een ENTSO-E API-sleutel heeft: start hem
met de omgevingsvariabele `ENTSOE_API_KEY` (configuratiesleutel `eliaods.entsoe-api-key`).
Zet de sleutel nooit in het configuratiebestand; [Een ENTSO-E API-sleutel
aanvragen](../README.nl.md#een-entso-e-api-sleutel-aanvragen-en-beschikbaar-maken-voor-eliaods)
in de README toont hoe je hem bewaart in een bestand dat alleen jij kunt lezen. Zonder
sleutel toont de pagina geen prijzen en antwoordt `/api/prices` met 503.

ENTSO-E doet 10 tot 20 seconden over een request, ongeacht de lengte ervan, dus de prijzen
van een periode worden in één request opgehaald, naast de gegevens van Elia, en getoond
zodra ze binnenkomen. Dagen in de cache worden niet opnieuw opgevraagd, en morgen wordt
nooit voor de pagina opgevraagd: de server haalt de prijzen van morgen zelf op zodra ze
gepubliceerd zijn (zie [Recente dagen](#recente-dagen-met-een-interval-opgehaald)). De
requests naar ENTSO-E draaien op een eigen threadpool, `entsoe-dispatcher` (4 threads),
zodat ze de requests naar Elia nooit ophouden. Dagen tot en met morgen zonder prijzen (bv.
morgen vóór ongeveer 14:00) worden in de statusregel genoemd; dagen na morgen niet, omdat
hun prijzen nog niet gepubliceerd kunnen zijn.

## JSON-API

De pagina haalt haar gegevens op bij vier endpoints, die je ook rechtstreeks kunt
gebruiken:

- `GET /api/day?date=yyyy-MM-dd`: de gegevens van PV en wind voor een dag, per kwartier.
  De gemeten wind staat er als totaal in en opgesplitst in wind op zee en op land; die
  opsplitsing is null voor dagen in de cache van een versie die ze nog niet bewaarde
  (`&refresh=true` haalt ze op, als de server dat toelaat: zie hieronder)
- `GET /api/production?date=yyyy-MM-dd`: de productie per energiebron voor een dag, per
  kwartier
- `GET /api/cross-border?date=yyyy-MM-dd`: de fysieke grensoverschrijdende stromen voor
  een dag, per kwartier, in MW: één array per grens (`netherlands`, `germany`,
  `luxembourg`, `france`, `unitedKingdom`) en hun som, `net`. Positief is export,
  negatief import. Een grens die op die dag nog geen interconnectie had, heeft geen array;
  een stroom die Elia (nog) niet gepubliceerd heeft, is null, en `net` dan ook. Een dag
  komt in de cache zodra hij meer dan 7 dagen oud is; dagen na vandaag antwoorden met 404
- `GET /api/prices?start=yyyy-MM-dd&end=yyyy-MM-dd`: de day-aheadprijzen van een periode,
  per dag

Een dag die nog verandert (zie [Recente dagen](#recente-dagen-met-een-interval-opgehaald))
komt uit het geheugen van de server, en zijn antwoord heeft `retrievedAt`: wanneer de
server hem bij Elia opgehaald heeft (ISO 8601, bv. `2026-12-30T12:48:03+01:00`).

`refresh=true` laat de server de dag (of periode) opnieuw bij Elia of ENTSO-E ophalen en
de cache bijwerken. Iedereen die de server kan bereiken, zou daarmee requests naar Elia en
ENTSO-E kunnen doen, dus het wordt genegeerd tenzij `eliaods.allow-refresh` true is
(omgevingsvariabele `ELIAODS_ALLOW_REFRESH`). Herstel een dag in de cache liever met de
command line tool (`-rc`, of `-dfg`, zie [Extra CLI-functies](cli-extras.nl.md)). Dagen
die nog veranderen, komen altijd uit het geheugen.

`GET /health` antwoordt met 200 en `OK` zolang de server requests afhandelt; het doet
verder niets en doet geen requests. De [status-LED](#status-led-op-een-ledstrip) gebruikt
het.

Vóór de eerste dag waarop een periode kan beginnen (zie [Gegevens van Elia
ophalen](#gegevens-van-elia-ophalen)) antwoorden ze met 400. Daarna, maar vóór de eerste
dag van hun bron, antwoorden `/api/day`, `/api/production` en `/api/cross-border` met 404,
en geeft `/api/prices` voor elke dag zonder prijzen de reden.

## Bijna-realtime grensoverschrijdende stromen samplen

Elia publiceert de grensoverschrijdende stromen in twee datasets: ods160 bevat de stromen
van vandaag in bijna realtime, ods026 de gevalideerde stromen tot gisteren. Maar ods160
houdt alleen die van vandaag bij, en de gevalideerde stromen van een grens kunnen
achterlopen: die over de Duitse grens komen een dag later dan de andere. Zodra een dag
voorbij is, zouden zijn stromen over die grens, en daarmee de netto-export en het totale
verbruik, dus een dag ontbreken.

Om dat gat te vullen, samplet de server ods160 elke 15 minuten, als achtergrondtaak die
met Pekko gepland wordt (`services.NearRealTimeSampler`, gestart door
`services.TasksModule`). Hij voegt de stromen toe aan de eerder gesamplede in de cache
(`v2/cross-border-sampled/<yyyy-MM-dd>.json`), waarbij een nieuwere waarde een oudere
vervangt. De grensoverschrijdende stromen van een dag zijn dan de gevalideerde, aangevuld
met de samples waar ods026 nog geen waarde heeft. Na middernacht houdt ods160 de stromen
van gisteren nog 25 tot 50 minuten bij, en dan komen ook de laatste kwartieren van de dag
binnen: in het eerste uur van de dag samplet de server elke 5 minuten, gisteren zowel als
vandaag. Elke run stemt ook af: hij gooit de samples van een eerdere dag weg zodra ods026
elke grens ervan heeft, of wanneer de dag meer dan 7 dagen oud is. Alleen de gevalideerde
stromen worden blijvend in de cache bewaard.

- De samples zijn niet gevalideerd: ze tonen de stromen zoals Elia ze in bijna realtime
  gemeten heeft, tot de gevalideerde ze vervangen.
- Dagen worden alleen gesampled terwijl de server draait: een dag waarop de server niet
  draaide, houdt zijn gaten tot ods026 ze vult.
- De command line tool samplet niets, maar gebruikt de samples in de gedeelde cache.

## Bijna-realtime PV- en windgegevens samplen

Elia publiceert ook PV- en windgegevens in telkens twee datasets: een bijna-realtime met
vandaag en de komende dagen (PV ods210, wind ods086), en een historische (ods209, ods031).
Enkele uren na middernacht verplaatst Elia de afgelopen dag van de eerste naar de tweede,
en een tijdlang zit die dag in geen van beide: wind verdwijnt om middernacht uit ods086 en
komt rond 06:00 in ods031, en PV verdwijnt rond 05:15 uit ods210 en krijgt enkele uren
later zijn waarden in ods209. Zonder samples tonen de grafieken van die dag gaten voor die
uren.

Dezelfde taak samplet daarom de PV- en windgegevens van vandaag voor heel België, en
bewaart ze in `v2/pv-wind-sampled/<yyyy-MM-dd>.json`. Een meting die Elia nu heeft,
vervangt de gesamplede. Voor de 7 dagen vóór vandaag krijgt een kwartier zonder PV- of
windmeting bij Elia de gesamplede. In het eerste uur na middernacht wordt ook gisteren
gesampled. Elke run gooit de samples van een eerdere dag weg zodra de historische datasets
van Elia elke meting ervan hebben, of wanneer de dag meer dan 7 dagen oud is. Een dag die
met samples aangevuld is, komt niet in de cache: de cache bevat alleen de historische
gegevens van Elia.

- De samples zijn bijna-realtime metingen: de historische waarden van Elia kunnen licht
  verschillen (PV ods209 heeft opgeschaalde metingen).
- Net als bij de grensoverschrijdende stromen worden alleen dagen gesampled waarop de
  server draaide, en gebruikt de command line tool de samples in de gedeelde cache.

| Instelling | Standaard | |
|---|---|---|
| `eliaods.sampling.cross-border` | true | De bijna-realtime grensoverschrijdende stromen samplen |
| `eliaods.sampling.pv-wind` | true | De bijna-realtime PV- en windgegevens samplen |
| `eliaods.sampling.interval` | 15 minutes | Tijd tussen het einde van een run en het begin van de volgende |
| `eliaods.sampling.midnight-interval` | 5 minutes | Hetzelfde, in het eerste uur na middernacht |
| `eliaods.sampling.initial-delay` | 10 seconds | Tijd tussen de start van de server en de eerste run |

De taak draait op `elia-dispatcher`, kost enkele requests naar Elia per run en bron, en
logt op niveau `INFO` wanneer ze start en wanneer ze de samples van een dag weggooit
(logger `services`).

## Recente dagen: met een interval opgehaald

De gegevens van de dagen die nog veranderen, komen niet in de cache: Elia vult ze nog aan.
Als de server ze voor elke request bij Elia ophaalde, zou elke bezoeker, en elke keer dat
de pagina opnieuw geladen wordt, zo'n 40 requests naar Elia doen voor de weergave -3d/+4d.
In plaats daarvan haalt de server die dagen met een interval op, houdt ze in het geheugen
(`services.LiveData`), en antwoordt uit het geheugen tot de volgende keer. Het aantal
requests naar Elia en ENTSO-E hangt dan niet meer af van het aantal bezoekers. De
keerzijde: de pagina toont misschien niet de meest recente gegevens die Elia heeft, met
hoogstens één interval achterstand. De statusregel zegt wanneer de gegevens van de recente
dagen opgehaald zijn, bv. "Recent days as retrieved from Elia: PV and wind at 12:48,
production at 12:03, cross-border flows at 12:03".

| Gegevens | Dagen | Hoe vaak |
|---|---|---|
| PV en wind | vandaag | de samples van de bijna-realtime gegevens, om de 15 minuten (zie hierboven): geen eigen requests |
| PV en wind | gisteren | om de 15 minuten, tot elke meting er is |
| PV en wind | de voorspelde dagen | elk uur |
| Productie | gisteren en vandaag | elk uur (12 requests per dag); gisteren tot elk kwartier er is |
| Grensoverschrijdende stromen | vandaag | de samples van de bijna-realtime stromen (zie hierboven) |
| Grensoverschrijdende stromen | de 7 dagen voor vandaag | om de 6 uur, tot ze in de cache zitten |
| Day-aheadprijzen | morgen | vanaf 14:00 tot ze gepubliceerd zijn, daarna in de cache |

- De runs volgen de Belgische klok, 3 minuten na elk interval sinds middernacht (00:03,
  00:18, ... bij 15 minuten; 00:03, 06:03, ... bij 6 uur), kort nadat Elia een kwartier
  publiceert.
- Zonder samples (sampling uit, of net na middernacht) wordt vandaag opgehaald zoals
  gisteren.
- Het geheugen blijft niet bewaard na een herstart. Een dag die nog niet in het geheugen
  zit, na een start of een nieuwe voorspelde dag na middernacht, wordt opgehaald wanneer
  hij voor het eerst gevraagd wordt, één keer, hoeveel requests er ook tegelijk om vragen.
  Mislukt dat, dan is de fout een minuut lang het antwoord; daarna wordt de dag opnieuw
  opgehaald wanneer erom gevraagd wordt. Een mislukte run behoudt de gegevens die ervoor
  opgehaald waren.
- De day-aheadprijzen van morgen worden om 14:00 opgehaald, en wanneer de server na 14:00
  start zonder ze te hebben. Tot ENTSO-E ze gepubliceerd heeft, worden ze opnieuw
  geprobeerd met de exponentiële backoff van Pekko (`org.apache.pekko.pattern.retry`): na
  5 tot 6 minuten, 10 tot 12, en dan elke 12,5 tot 15 minuten, uiterlijk tot middernacht.
  Eenmaal gepubliceerd komen ze in de cache en toont de pagina ze. Tot dan zegt de pagina
  dat ze nog niet gepubliceerd zijn, zonder het aan ENTSO-E te vragen.
- De command line tool verandert niet: die haalt deze dagen elke keer bij Elia op.

Samen zijn dat zo'n 600 requests per dag naar Elia, de meeste voor de productiegegevens en
de voorspellingen, en één of enkele naar ENTSO-E, naast die van de samplingtaak en van het
vullen van de cache.

| Instelling | Standaard | |
|---|---|---|
| `eliaods.live-data.recent-interval` | 15 minutes | PV en wind van gisteren (en vandaag zonder samples) |
| `eliaods.live-data.forecast-interval` | 1 hour | Voorspellingen van PV en wind: de dagen na vandaag |
| `eliaods.live-data.production-interval` | 1 hour | Productie van gisteren en vandaag |
| `eliaods.live-data.cross-border-interval` | 6 hours | Grensoverschrijdende stromen van de 7 dagen voor vandaag |
| `eliaods.live-data.offset` | 3 minutes | Tijd na elk interval sinds middernacht waarop een run start |
| `eliaods.live-data.initial-delay` | 20 seconds | Tijd tussen de start van de server en de eerste runs |
| `eliaods.live-data.retry-failure-after` | 1 minute | Tijd waarna een mislukte dag opnieuw opgehaald wordt als erom gevraagd wordt |
| `eliaods.live-data.prices.time-of-day` | 14:00 | Wanneer de prijzen van morgen voor het eerst opgehaald worden (Belgische tijd) |
| `eliaods.live-data.prices.min-backoff` | 150 seconds | De eerste pauze is het dubbele hiervan; elke volgende verdubbelt |
| `eliaods.live-data.prices.max-backoff` | 12.5 minutes | De langste pauze, vóór de willekeurige factor |
| `eliaods.live-data.prices.random-factor` | 0.2 | Maakt elke pauze tot deze fractie (20%) langer, ook de langste: tot 15 minuten |
| `eliaods.allow-refresh` | false | `refresh=true` in de JSON-API uitvoeren; ook `ELIAODS_ALLOW_REFRESH` |

De runs gebruiken `elia-dispatcher` en `entsoe-dispatcher`. Ze loggen op niveau `INFO`
(logger `services`):

- bij de start van de server, de intervallen;
- per run, de opgehaalde dagen en hoe lang dat duurde, of dat er niets op te halen was
  (vandaag uit de samples, gisteren volledig, of een dag die net op request opgehaald
  werd: een run slaat een dag over die minder dan een half interval ervoor opgehaald
  werd);
- één keer na de start, wanneer elk soort gegevens voor het eerst opgehaald is: hoe lang
  dat duurde en het aantal dagen in het geheugen per soort;
- een dag die op request opgehaald werd, omdat hij nog niet in het geheugen zat;
- de day-aheadprijzen van morgen: wanneer ze opgehaald worden, elke poging die ze nog niet
  gepubliceerd vindt, en wanneer ze opgehaald zijn of tegen middernacht niet gepubliceerd.

Een dag die niet opgehaald kan worden, wordt gelogd op niveau `WARN`.

## De cache elke dag vullen

Een tweede taak houdt de cache gevuld met de recente dagen, zodat die al in de cache
zitten voordat iemand erom vraagt: op een server die weinig bezocht wordt, komt een dag
anders pas in de cache wanneer iemand hem voor het eerst toont. Eén keer per dag, en kort
na de start van de server, doet ze wat `-pp` van de command line tool doet (zie [De cache
vullen](../README.nl.md#de-cache-vullen)), voor de 14 dagen tot 2 dagen geleden: de PV-,
wind- en productiegegevens van Elia, de grensoverschrijdende stromen (die vanaf 8 dagen
geleden in de cache komen) en, met een API-sleutel van ENTSO-E, de day-aheadprijzen.
Latere dagen komen sowieso niet in de cache. Dagen die al in de cache zitten, worden
overgeslagen: een run doet dus alleen requests voor dagen die nog niet in de cache zitten,
en probeert de dagen opnieuw die bij een vorige run nog niet volledig waren. Een dag
Elia-gegevens kost ongeveer 14 requests, de meeste voor de productiegegevens.

| Instelling | Standaard | |
|---|---|---|
| `eliaods.cache-filling.enabled` | true | De cache elke dag vullen |
| `eliaods.cache-filling.days` | 14 | Aantal dagen dat gevuld wordt, tot 2 dagen geleden |
| `eliaods.cache-filling.time-of-day` | 13:00 | Tijdstip van de dagelijkse run (Belgische tijd) |
| `eliaods.cache-filling.run-at-start` | true | Ook kort na de start van de server een run doen |
| `eliaods.cache-filling.initial-delay` | 2 minutes | Tijd tussen de start van de server en die run |
| `eliaods.cache-filling.parallelism` | 2 | Aantal dagen dat tegelijk opgehaald wordt |
| `eliaods.cache-filling.pacing-interval` | 1 second | Pauze na elk blok van 31 dagen waarvoor gegevens opgehaald werden |

De taak draait op `elia-dispatcher`, en logt op niveau `INFO` wanneer ze start, en per run
wanneer de run begint, een regel zoals `-pp` die toont, en hoe lang de run duurde, met het
aantal dagen dat nog niet in de cache zit (logger `services`). Om ook oudere dagen in de
cache te zetten, run je `-pp` van de command line tool één keer met dezelfde cache.

## Status-LED op een ledstrip

De server kan op een LED van een WS2812B-ledstrip tonen dat hij draait. De ledstrip wordt
aangestuurd door de LED-server van het project rpi5LedStrip (op een Raspberry Pi), die de
webapplicatie via HTTP bereikt met zijn Scala-client, `ledclient` (de jars in `web/lib`).

- **Groen knipperend**: de server draait en stuurt heartbeats, elke 5 seconden.
- **Rood**: de server is normaal gestopt (meteen), of is gecrasht, hangt of heeft geen
  netwerk meer (na 3 heartbeat-intervallen zonder heartbeat, 15 seconden), of is nog niet
  gestart sinds de LED-server startte.

Voor elke heartbeat vraagt de server zijn eigen `GET /health` op, op `localhost` op zijn
HTTP-poort, en wacht hij hoogstens 2 seconden op het antwoord. Zonder antwoord gaat er
geen heartbeat: een server waarvan het proces nog draait, maar die geen requests meer
beantwoordt, maakt de LED dus ook rood. De eerste heartbeat na de start komt daardoor
5 seconden later, zodra de server luistert.

De indicator staat standaard uit, zodat ontwikkelruns en CI de LED-server niet nodig
hebben: de server stuurt geen heartbeats tenzij `ELIAODS_LED_ENABLED` true is (of
`eliaods.led-indicator.enabled` in een configuratiebestand), ook niet met een API-sleutel.

| Instelling | Omgevingsvariabele | Standaard | |
|---|---|---|---|
| `eliaods.led-indicator.enabled` | `ELIAODS_LED_ENABLED` | false | Heartbeats sturen |
| `eliaods.led-indicator.server-url` | `ELIAODS_LED_SERVER_URL` | `http://rpi5-2.local:8080` | De LED-server |
| `eliaods.led-indicator.api-key` | `ELIAODS_LED_API_KEY` | geen | API-sleutel van de LED-server |
| `eliaods.led-indicator.led` | | `eliaodsStatus` | De LED: zijn index op de ledstrip, of zijn naam |
| `eliaods.led-indicator.heartbeat` | | 5 seconds | Interval tussen de heartbeats |
| `eliaods.led-indicator.health-check.enabled` | | true | Voor elke heartbeat `GET /health` opvragen |
| `eliaods.led-indicator.health-check.url` | `ELIAODS_LED_HEALTH_URL` | `http://localhost:<poort>/health` | Als de server niet op `localhost` op zijn HTTP-poort bereikbaar is |
| `eliaods.led-indicator.health-check.timeout` | | 2 seconds | Korter dan het heartbeat-interval |

Zet de API-sleutel alleen in de omgeving, nooit in een configuratiebestand in git, en houd
hem uit logs en command lines, net als de ENTSO-E-sleutel. Staat de indicator aan zonder
sleutel, dan logt de server een waarschuwing en draait hij zonder indicator.

De server logt op niveau `INFO` dat de indicator uit staat, of wanneer de heartbeats
starten, en wanneer de LED voor het eerst toont dat de server draait. Hij logt een
waarschuwing wanneer een heartbeat mislukt (de LED-server is niet bereikbaar, of weigert
de sleutel), wanneer `/health` niet meer antwoordt, of wanneer het in de eerste minuut na
de start niet geantwoord heeft (controleer `health-check.url`), en een regel op niveau
`INFO` wanneer ze weer werken: alleen veranderingen, niet elke heartbeat (logger
`services`). De LED-server kan de webapplicatie niet beïnvloeden: is hij niet bereikbaar,
dan draait de server gewoon door.

Om het te controleren, kijk je naar de LED en het log van de LED-server terwijl je de
server start (de LED knippert binnen 5 seconden groen), normaal stopt (meteen rood) en
stopt met `kill -9` (binnen 15 seconden rood).

## Request-LED en request-statistieken

Een tweede LED op de ledstrip kan de requests naar de JSON-API tonen (`/api/...`: niet de
pagina, haar scripts en stijlen, of `/health`). Eén keer **Show** doet één request per dag
en bron, in een burst:

| Show | Requests | Ritme over 2 seconden |
|---|---|---|
| 1 dag | 4 | 2/s |
| 3 dagen | 10 | 5/s |
| 1 week | 22 | 11/s |
| 1 maand | 94 | ongeveer 47/s |

- **Korte groene flitsen**: bij een laag ritme flitst de LED bij elke request 20 ms groen.
- **Groen**: vanaf 6 requests per seconde hebben flitsen weinig zin; de LED toont dan een
  vaste kleur, groen zolang de server niet druk bezig is. Een Show van hoogstens 3 dagen
  geeft één flits; een week, of meerdere bezoekers tegelijk, een vaste kleur.
- **Oranje, rood**: de requests houden de server bezig: oranje vanaf 50 %, rood vanaf 80 %
  van zijn capaciteit. Ook bij een laag ritme, bv. een paar requests voor dagen die bij
  Elia opgehaald worden.

Hoe druk de server is, is niet het ritme van de requests, maar het aantal requests dat
loopt, gemiddeld over de laatste 2 seconden: volgens de wet van Little het ritme maal de
gemiddelde antwoordtijd. Duizend requests per seconde van elk 1 ms houden 1 request bezig;
vijf per seconde van 2 seconden houden er 10 bezig. De drukte wordt getoond als deel van
de capaciteit: het aantal requests dat de server tegelijk afhandelt (standaard 4: gemeten
op een Raspberry Pi 5, zie hieronder). Een kleur blijft tot 20 % onder haar drempel, en de
LED gaat pas terug naar flitsen onder 4,8 requests per seconde, eens hij groen is, zodat
hij niet flikkert rond een drempel.

Om de drempels te controleren, logt de server de requests van elke minuut waarin er waren
(logger `services`), ook zonder LED (één regel in het log, hier afgebroken):

```
Requests to the JSON API in the last 1.0 min: 130 started, 129 finished; response time
average 14 ms, longest 1.9 s; at most 9 in progress; over 2 seconds at most 12.5
requests/s and busyness 2.80 (70%); average busyness 0.03 (1%) of capacity 4
```

De standaardcapaciteit komt uit een belastingstest op de Raspberry Pi 5 waarop de server
draait, met `hey` vanaf een andere computer, op een dag die in de cache zit (zodat de test
geen requests naar Elia doet), met een stijgend aantal requests tegelijk (`-c`):

```
for c in 1 2 4 6 8 12; do
  hey -z 10s -c $c "http://<server>:9000/api/day?date=2025-12-26" | grep -E 'Requests/sec|Average|95%'
done
```

| Tegelijk | Requests/s | Gemiddeld | 95 % |
|---|---|---|---|
| 1 | 352 | 2,8 ms | 3,3 ms |
| 2 | 614 | 3,3 ms | 4,2 ms |
| 4 | 863 | 4,6 ms | 7,0 ms |
| 6 | 934 | 6,4 ms | 10,1 ms |
| 8 | 965 | 8,3 ms | 13,8 ms |
| 12 | 968 | 12,4 ms | 20,1 ms |

Tot 4 tegelijk blijft de doorvoer stijgen en groeien de antwoordtijden nauwelijks; vanaf 6
stijgt de doorvoer nauwelijks nog en wachten de requests alleen langer. Met capaciteit 4
wordt de LED oranje bij 4 requests tegelijk en rood bij 6, waar de server zijn grens
bereikt. De server telt minder tijd dan `hey` meet (niet het netwerk), dus zijn drukte is
lager dan het aantal requests dat `hey` openhoudt. Doe op een andere server dezelfde test
en kies de capaciteit zo dat oranje en rood komen waar de doorvoer niet meer stijgt.

Requests die op Elia wachten, gebruiken nauwelijks processortijd, maar tellen ook als
lopend: een paar dagen die tegelijk bij Elia opgehaald worden, kunnen de LED oranje maken.

Elke verandering van wat de LED toont, wordt gelogd op niveau `INFO` (logger `services`),
met de drukte, de capaciteit waarvan ze een deel is, het ritme en de lopende requests, ook
wanneer de LED-server niet antwoordt. Flitsen heet in het log "Low load":

```
Request LED Low load -> Green
Request LED Green -> Orange
Request LED Orange -> Red
Request LED Red -> Orange
Request LED Orange -> Green
Request LED Green -> Low load
```

Bijvoorbeeld (één regel in het log, hier afgebroken):

```
Request LED Green -> Orange: busyness 2.40 (60% of eliaods.requests.capacity = 4),
25.5 requests/s over 2 seconds, 3 in progress
```

"Low load -> Green" en terug komen bij elke Show van meer dan 3 dagen, of bij een paar
bezoekers tegelijk.

De request-filter werkt alleen tellers bij: hij maakt een request niet merkbaar trager. De
LED wordt bijgewerkt vanuit een eigen thread: flitsen die komen terwijl er een verstuurd
wordt, worden er één, en met een vaste kleur krijgt de LED-server alleen een request
wanneer de kleur verandert. Net als de status-LED staat hij standaard uit, gebruikt hij de
LED-server en API-sleutel van de status-LED (`server-url`, `api-key`), en kan hij de
webapplicatie niet beïnvloeden. Bij een normale stop gaat de LED uit.

| Instelling | Standaard | |
|---|---|---|
| `eliaods.led-indicator.requests.enabled` | false | De requests op een LED tonen (`ELIAODS_LED_REQUESTS_ENABLED`) |
| `eliaods.led-indicator.requests.led` | `eliaodsRequests` | De LED: zijn index op de ledstrip, of zijn naam |
| `eliaods.led-indicator.requests.flash` | 20 milliseconds | Hoe lang een flits duurt |
| `eliaods.led-indicator.requests.flash-max-rate` | 6 | Requests per seconde vanaf wanneer de LED een vaste kleur toont |
| `eliaods.led-indicator.requests.orange-from` | 0.5 | Drukte, als deel van de capaciteit, vanaf wanneer hij oranje is |
| `eliaods.led-indicator.requests.red-from` | 0.8 | Idem, rood |
| `eliaods.led-indicator.requests.hysteresis` | 0.2 | Hoeveel lager een kleur of de vaste kleur blijft (20 %) |
| `eliaods.led-indicator.requests.check-interval` | 100 milliseconds | Hoe vaak de kleur gecontroleerd wordt, ook tussen requests |
| `eliaods.requests.window` | 2 seconds | Het ritme en de drukte zijn er het gemiddelde over |
| `eliaods.requests.capacity` | 4 | Requests die de server tegelijk afhandelt |
| `eliaods.requests.statistics.enabled` | true | De requests elk interval loggen (`ELIAODS_REQUEST_STATISTICS`) |
| `eliaods.requests.statistics.interval` | 1 minute | |

De LED-server heeft de naam van de LED nodig (`eliaodsRequests`), of zet `led` op zijn
index.

## In productie

```
sbt web/stage
```

en voer daarna `web/target/universal/stage/bin/eliaods-web` uit met de omgevingsvariabele
`APPLICATION_SECRET` (minstens 32 bytes, bv. `openssl rand -base64 48`), en
`ENTSOE_API_KEY` voor de prijzen. Elke release op GitHub bevat de applicatie ook als zip
(`eliaods-web-<versie>.zip`), met startscripts voor Unix en Windows; ze draait op Java 25.

De server logt naar de console en naar `logs/application.log` in de map van de applicatie
(naast `bin` en `lib`), of in de map die de omgevingsvariabele `ELIAODS_LOG_DIR` aangeeft.
Elke dag krijgt een eigen bestand, `application.<yyyy-MM-dd>.log`; de bestanden worden 30
dagen bewaard, samen hoogstens 100 MB. De logging wordt ingesteld in
`web/conf/logback.xml`.

## Schermafbeeldingen

De schermafbeeldingen in de README worden gemaakt met [`screenshots.py`](screenshots.py):
headless Chrome, aangestuurd via het DevTools-protocol met alleen de standaardbibliotheek
van Python. Terwijl de applicatie met prijzen draait:

```
python3 docs/screenshots.py http://localhost:9000 docs/images
```

Chrome wordt op de standaardlocatie van macOS verwacht; stel de omgevingsvariabele
`CHROME` in om een andere te gebruiken. Alle schermafbeeldingen tonen 9 tot 16 december
2025, behalve de weergave met voorspellingen en de beschikbaarheidstijdlijn, die de dagen
tonen rond de dag waarop ze gemaakt worden.
