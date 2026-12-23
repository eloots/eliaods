# Extra CLI-functies

[English](cli-extras.md) | Nederlands

De command line tool heeft opties die `eliaods --help` niet toont, omdat je ze bij normaal
gebruik niet nodig hebt. `eliaods --full-help` toont ze wel, gemarkeerd met `(hidden)`.

## Gaten in de cache opsporen en opvullen

```bash
$ eliaods -dfg                       # of --detect-and-fill-in-gaps
$ eliaods -dfg -sd 20261201          # alleen de dagen vanaf 2026-12-01
```

In normale omstandigheden heb je deze optie niet nodig. De cache bewaart alleen dagen die
volledig zijn, en de webapplicatie vult hem elke dag met de recente dagen (zie [De cache
elke dag vullen](web-app.nl.md#de-cache-elke-dag-vullen)). De optie is een herstelmiddel:
ze zoekt dagen in de cache met gaten, en haalt die opnieuw op om de gaten op te vullen
waar de bron de gegevens nu wel heeft.

### Wat is een gat

De optie leest elk bestand in de cache en zoekt naar een waarde die ontbreekt:

| Cachebestanden | Een gat is een kwartier (of prijsperiode) zonder |
|---|---|
| PV, wind en productie (`v2/<region>/`) | de PV- of windmeting, of productiegegevens voor een of meer brandstoftypes (voor dagen die met productie in de cache staan) |
| Productie van voor oktober 2020 (`v2/<region>/production/`) | productiegegevens voor een of meer brandstoftypes |
| Grensoverschrijdende stromen (`v2/cross-border/`) | de stroom over een grens die op die dag bestond |
| Day-aheadprijzen (`prices-v1/BE/`) | een prijs |

Een bestand dat niet gelezen kan worden, telt ook als gat. Een PV-meting die 's nachts
ontbreekt (als de voorspelling 0 is), is geen gat: in de historiek van Elia ontbreekt op
veel dagen de meting van 23:45, wanneer zonnepanelen toch niets produceren, en de command
line tool rapporteert ze als 0.

### Hoe een gat wordt opgevuld

Elke dag met gaten wordt opnieuw opgehaald bij Elia of ENTSO-E, in een tijdelijke map
naast de cache. Het bestand in de cache wordt alleen vervangen als de opnieuw opgehaalde
dag minder gaten heeft, zodat er nooit gegevens verloren gaan. Anders blijft het zoals het
is, met de reden: de bron heeft geen extra gegevens, of de opnieuw opgehaalde dag is nog
niet volledig. Het bestand wordt atomair vervangen, zodat de webapplicatie intussen kan
blijven draaien.

`-sd` en `-ed` beperken de dagen die worden doorzocht; met alleen `-sd` worden de dagen
vanaf die dag doorzocht. `-par` bepaalt hoeveel dagen tegelijk bij Elia worden opgehaald.
Gaten in prijzen worden alleen opgevuld met een ENTSO-E API-sleutel (`ENTSOE_API_KEY` of
`-ak`); zonder sleutel worden ze alleen gemeld.

Elk gevonden gat en wat ermee gebeurde, wordt naar stdout geschreven, gevolgd door een
samenvatting:

```
Scanning the cache in /Users/me/Library/Caches/org.eloots.eliaods for gaps.
PV, wind and production: 2273 days in the cache, 1 with gaps
  Gap detected on 2021-10-31: wind at 02:00+02:00–02:00+01:00 (4 quarter hours)
  2021-10-31: gap not filled: Elia has no more data for it
production: 281 days in the cache, 0 with gaps
cross-border flows: 4366 days in the cache, 0 with gaps
prices: 4371 days in the cache, 0 with gaps
Done: 11291 cache files scanned, 1 with gaps: 0 filled, 0 partly filled, 1 not filled, 0 failed.
```

Op de dagen waarop de zomertijd begint of eindigt, krijgen tijden hun UTC-offset: in het
voorbeeld is het ontbrekende uur het eerste van de twee uren van 02:00 tot 03:00. De
exitstatus is 0, tenzij het ophalen van een dag of het vervangen van zijn bestand
mislukte.

### Wanneer gebruik je ze

- **Eenmaal, na een upgrade van een versie van voor deze optie.** Die versies zetten een
  dag met productiegegevens in de cache zodra de PV- en windgegevens volledig waren,
  zonder de productiegegevens te controleren, die Elia later publiceert. Zo kon een dag
  met gaten in de productiegegevens in de cache komen; de webapplicatie toont die als
  gaten in de productiegrafieken. Nu komt een dag pas in de cache als ook de
  productiegegevens volledig zijn. Voer de optie eenmaal uit op elke machine met een
  cache, zoals de server waarop de webapplicatie draait.
- **Als een grafiek een gat toont op een dag in het verleden.** Beperk de scan met `-sd`
  en `-ed` tot die periode. Voor één dag haalt `-rc` die ook opnieuw op, maar vervangt het
  bestand in de cache met wat het ook krijgt; `-dfg` vervangt het alleen als dat gaten
  opvult.

Ze is niet bedoeld om regelmatig uit te voeren. De historiek van Elia heeft gaten die
nooit opgevuld zullen worden (zoals de wind op 2021-10-31 hierboven, of productiegegevens
die voor sommige kwartieren ontbreken): elke run vindt ze en haalt die dagen opnieuw op,
voor niets. Een scan van de hele cache duurt zo'n 15 seconden; het zijn de dagen met gaten
die requests kosten.
