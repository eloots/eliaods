# Productiestatistieken en prijsgegevens van elektriciteit voor de Belgische markt

[English](README.md) | Nederlands

`eliaods` bestaat uit een CLI-applicatie en een webapplicatie.

Met de CLI-applicatie kun je:

- Productiegegevens van wind en fotovoltaïsche zonne-energie ophalen uit de Open
  Data-datasets van Elia. Deze datasets bevatten gegevens over de elektriciteitsmarkt in
  België.
- Productiegegevens van andere energiebronnen (kernenergie, batterijopslag, waterkracht,
  ...) ophalen, eveneens uit de Open Data-datasets van Elia.
- De fysieke grensoverschrijdende stromen tussen België en zijn buurlanden (Nederland,
  Duitsland, Luxemburg, Frankrijk en het Verenigd Koninkrijk) ophalen, eveneens uit de
  Open Data-datasets van Elia.
- EPEX SPOT-elektriciteitsprijzen ophalen van de website van ENTSO-E. ENTSO-E publiceert
  deze informatie op Europees niveau. Deze applicatie gebruikt alleen de gegevens voor de
  Belgische markt.

De gegevensbronnen:

- Fotovoltaïsche zonne-energie:
  - [ods032 - Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data up to 25/10/2026](https://opendata.elia.be/explore/dataset/ods032/information/)
  - [ods209 - Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data as of 26/10/2026](https://opendata.elia.be/explore/dataset/ods209/information/)
  - [ods210 - Photovoltaic power production estimation and forecast on Belgian grid (Near real-time)](https://opendata.elia.be/explore/dataset/ods210/information/)
- Wind:
  - [ods086 - Wind power production estimation and forecast on Belgian grid (Near real-time)](https://opendata.elia.be/explore/dataset/ods086/information/)
  - [ods031 - Wind power production estimation and forecast on Belgian grid (Historical)](https://opendata.elia.be/explore/dataset/ods031/information/)
- Productie per brandstoftype:
  - [ods201 - Total generation - aggregated by fuel type](https://opendata.elia.be/explore/dataset/ods201/information/)
- Grensoverschrijdende stromen:
  - [ods026 - Physical flow - by border](https://opendata.elia.be/explore/dataset/ods026/information/)
  - [ods160 - Physical flow - by border (Near real-time)](https://opendata.elia.be/explore/dataset/ods160/information/)
- ENTSO-E-prijzen:
  - [ENTSO-E EPEX SPOT pricing Belgian zone](https://transparency.entsoe.eu/market/energyPrices?appState=%7B%22sa%22%3A%5B%22BZN%7C10YBE----------2%22%5D%2C%22st%22%3A%22BZN%22%2C%22mm%22%3Atrue%2C%22ma%22%3Afalse%2C%22sp%22%3A%22HALF%22%2C%22dt%22%3A%22TABLE%22%2C%22df%22%3A%222026-12-22%22%2C%22ii%22%3Anull%2C%22ps%22%3Anull%2C%22tz%22%3A%22CET%22%7D)

Opgehaalde gegevens worden op schijf bewaard (de cache) voor periodes waarin de gegevens
niet meer veranderen. Volgende requests voor gegevens in de cache zijn snel, omdat ze niet
opnieuw online opgehaald moeten worden. Zie [Cache](#cache).

Met de webapplicatie kun je de productie- en prijsgegevens eenvoudig opvragen en in
verschillende grafieken bekijken.

## De applicaties installeren en uitvoeren

### Een ENTSO-E API-sleutel aanvragen en beschikbaar maken voor `eliaods`

Om de prijsgegevens van de ENTSO-E-webservice op te halen, heeft de applicatie een
API-sleutel nodig. De sleutel is alleen nodig voor de day-aheadprijzen: de optie `-pr` van
de CLI en de prijsgrafieken in de webapplicatie. Zonder sleutel werken beide, maar zonder
prijzen.

Registreer je eerst op de website van ENTSO-E en vraag een API-sleutel aan. De instructies
vind je hier: [Getting an API key for the ENTSO-E transparency
platform](https://transparencyplatform.zendesk.com/hc/en-us/articles/12845911031188-How-to-get-security-token)

Maak de API-sleutel daarna beschikbaar via een omgevingsvariabele. Zet de sleutel eerst in
een bestand dat alleen jij kunt lezen.

Dat doe je met de volgende stappen (macOS/Linux). Ze zijn geschreven voor zsh, de
standaardshell van macOS; voor bash, zie de opmerking hieronder.

```bash
$ mkdir -p ~/.config/entsoe

$ read -rs "key?ENTSO-E API key: " && printf 'export ENTSOE_API_KEY=%s\n' "$key" > ~/.config/entsoe/env && unset key

$ chmod 600 ~/.config/entsoe/env
```

Voeg tot slot de volgende regel toe aan `~/.zshrc`:

```bash
[ -f ~/.config/entsoe/env ] && source ~/.config/entsoe/env
```

Vanaf nu hebben nieuwe shells de omgevingsvariabele `ENTSOE_API_KEY` met de API-sleutel.

Met bash lees je de sleutel in met `read -rsp "ENTSO-E API key: " key`, en voeg je de
regel toe aan `~/.bashrc`.

### De `eliaods` CLI uitvoeren

Download de juiste versie (Linux/Windows/macOS) van de `eliaods`-applicatie van de
[releases](https://github.com/eloots/eliaods/releases)-pagina op GitHub. Het is een native
uitvoerbaar bestand: het heeft geen Java of sbt nodig.

Geef het gedownloade bestand op macOS en Linux de naam `eliaods` en maak het uitvoerbaar.
Verwijder op macOS ook de quarantainemarkering die de browser heeft gezet: macOS weigert
een gedownload programma uit te voeren dat niet ondertekend is.

```bash
$ mv ~/Downloads/eliaods-arm64-apple-darwin eliaods      # of eliaods-x86_64-pc-linux
$ chmod +x eliaods
$ xattr -d com.apple.quarantine eliaods                  # alleen macOS
```

Geef op Windows `eliaods-x86_64-pc-win32.exe` de naam `eliaods.exe`. Zet het uitvoerbare
bestand in een map die in je `PATH` staat, zodat je het overal kunt uitvoeren.

Test de CLI door de hulptekst te tonen (`eliaods -v` toont de versie, die van de git-tag
van de release komt):

```bash
$ ./eliaods --help
Usage: eliaods [options]

Help options:
  --usage                                        Print usage and exit
  -h, -help, --help                              Print help message and exit
  -help-full, -full-help, --help-full, --full-help  Print help message, including hidden options, and exit

Other options:
  -sd, --start-date yyyyMMdd      Start date, default today (Belgian time). At the earliest 20201001, for prices (-pr) 20150105, for cross-border flows (-cb) 20150101
  -ed, --end-date yyyyMMdd        End date, included; default the start date. A period has at most 31 days
  -nh, --no-header                No header
  -ap, --add-production-data      Report overall production by source
  -pr, --prices                   Report day-ahead prices (EUR/MWh) for Belgium from ENTSO-E instead, as a separate CSV. Needs an API key
  -cb, --cross-border             Report the physical cross-border flows (MW) per neighbouring country and their net sum instead, as a separate CSV: positive is export, negative import
  -ak, --api-key key              ENTSO-E API key for -pr and -pp, default the environment variable ENTSOE_API_KEY (preferred)
  -rc, --refresh-cache            Ignore cached data: retrieve it again and update the cache
  -par, --parallelism days        Number of days of Elia data retrieved in parallel, default 4 (prices are retrieved in one request)
  -pp, --prepopulate              Fill the cache: retrieve every day not cached yet, newest first, up to 2 days ago (cross-border flows up to 8 days ago), from 20150101. -sd and -ed limit the period; -pr and/or -cb fill only prices and/or cross-border flows, otherwise every source is filled
  -pi, --pacing-interval seconds  With -pp: pause after each chunk of 31 days for which data was retrieved, default 1 second
  -v, --version                   Print the version and exit
```

Opties voor ongewone situaties staan niet in de hulptekst; `--full-help` toont ze ook. Ze
worden beschreven in [Extra CLI-functies](docs/cli-extras.nl.md).

### De `eliaods` webapplicatie uitvoeren

De webapplicatie heeft Java (versie 25) nodig. Je kunt ze uitvoeren vanaf een release,
waarvoor je verder niets nodig hebt, of vanaf de broncode, waarvoor je ook een kloon van
deze repository en [sbt](https://www.scala-sbt.org) (Scala Build Tool) nodig hebt. Start
ze vanuit een shell met de omgevingsvariabele `ENTSOE_API_KEY` om prijzen te zien.

#### Java installeren

Java installeer je het makkelijkst met een pakketbeheerder zoals
[SDKMAN](https://sdkman.io/install/). Volg gewoon de instructies op de site.

Na de installatie van SDKMAN installeer je Java 25 eenvoudig met `sdk install java` en een
Java 25-versie: elke versie is goed. `sdk list java` toont de beschikbare versies;
bijvoorbeeld voor Temurin 25.0.5.1+2:

```bash
$ sdk install java 25.0.5.1+2-tem
```

Controleer de geïnstalleerde Java-versie (de eerste regel moet versie 25 tonen):

```bash
$ java -version
openjdk version "25.0.5.1" 2026-11-17 LTS
OpenJDK Runtime Environment Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS)
OpenJDK 64-Bit Server VM Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS, mixed mode, sharing)
```

#### Vanaf een release

Download `eliaods-web-<versie>.zip` van de
[releases](https://github.com/eloots/eliaods/releases)-pagina, pak het uit en start de
applicatie met een eigen geheim (minstens 32 bytes; zonder geheim weigert de applicatie te
starten):

```bash
$ unzip eliaods-web-0.3.0.zip && cd eliaods-web-0.3.0
$ export APPLICATION_SECRET=$(openssl rand -base64 48)
$ bin/eliaods-web
```

Op Windows stel je `APPLICATION_SECRET` in en voer je `bin\eliaods-web.bat` uit. Open
daarna `localhost:9000` in een webbrowser.

#### Vanaf de broncode

Kloon deze repository: als je dit leest, kun je dat vast wel.

Installeer sbt: met SDKMAN, dat je in de vorige stap hebt geïnstalleerd, is dat eenvoudig.
Voer gewoon `sdk install sbt` uit.

Ga naar de hoofdmap van de gekloonde repository en voer `sbt web/run` uit. Open daarna
`localhost:9000` in een webbrowser en begin de gegevens te verkennen.

## Command line tool

### Periodes

`-sd` en `-ed` (beide `yyyyMMdd`, de einddatum inbegrepen) kiezen een periode van
hoogstens 31 dagen, bv.

```
eliaods -sd 20261124 -ed 20261130 -ap
```

Een periode wordt dag per dag opgehaald, zodat dagen in de cache hergebruikt worden;
standaard worden 4 dagen tegelijk opgehaald (`-par 1` haalt één dag tegelijk op). Als de
gegevens van een dag niet opgehaald kunnen worden, faalt het commando en noemt het die
dag. Elia ververst de gegevens van vandaag en later om de paar minuten, en gedurende een
twintigtal seconden ontbreken er dan dagen of zijn ze onvolledig: het commando vraagt zo'n
dag opnieuw op, gedurende hoogstens 30 seconden per dataset.

Een periode begint ten vroegste op 1 oktober 2020, de eerste dag van Elia's gegevens van
PV en wind, ook met `-ap`: de productiegegevens beginnen op 1 januari 2020, maar worden
samen met PV en wind getoond. Ze eindigt hoogstens 5 dagen na vandaag (voorspellingen),
met `-ap` vandaag. Andere datums worden geweigerd, zonder Elia te contacteren. De
day-aheadprijzen hebben [hun eigen grenzen](#day-aheadprijzen).

### Day-aheadprijzen

`-pr` toont in de plaats daarvan de EPEX SPOT-day-aheadprijzen voor de Belgische biedzone,
van het [ENTSO-E Transparency Platform](https://transparency.entsoe.eu), als een aparte
CSV:

```
eliaods -pr -sd 20250928 -ed 20251001
DateTime;DateTime UTC;Day-ahead price (EUR/MWh)
2025-09-28 00:00;2025-09-27T22:00:00Z;87.61
...
```

Elke prijs geldt vanaf zijn tijdstip tot het volgende: tot 29 september 2025 zijn de
prijzen per uur, vanaf 30 september 2025 per kwartier, en ze worden in die resolutie
getoond. De eerste kolom is Belgische tijd, de tweede UTC.

`-pr` heeft een ENTSO-E API-sleutel nodig: zie [Een ENTSO-E API-sleutel
aanvragen](#een-entso-e-api-sleutel-aanvragen-en-beschikbaar-maken-voor-eliaods). Met
`-ak` geef je de sleutel op de command line mee, maar dan komt hij in de geschiedenis van
je shell terecht.

De prijzen beginnen op 5 januari 2015. De prijzen voor morgen worden rond 14:00
gepubliceerd; de periode kan hoogstens morgen eindigen. ENTSO-E doet 10 tot 20 seconden
over een request, ongeacht de lengte ervan, dus alle dagen van een periode die niet in de
cache zitten, worden in één request opgehaald. `-pr` kan niet gecombineerd worden met
`-ap`.

### Grensoverschrijdende stromen

`-cb` toont in plaats daarvan de fysieke stromen over de Belgische grenzen, per kwartier
en in MW, als een aparte CSV: één kolom per buurland en hun nettosom. Een positieve waarde
is export uit België, een negatieve waarde import naar België:

```
eliaods -cb -sd 20261217
DateTime;DateTime UTC;Netherlands (MW);Germany (MW);Luxembourg (MW);France (MW);United Kingdom (MW);Net (MW)
2026-12-17 00:00;2026-12-17T00:00:00+01:00;-1835.203;-996.276;46.963;864.114;1026.128;-894.274
...
```

De stromen komen uit twee datasets van Elia:
[ods026](https://opendata.elia.be/explore/dataset/ods026) bevat de gevalideerde stromen
tot gisteren, en [ods160](https://opendata.elia.be/explore/dataset/ods160) alleen de
bijna-realtime stromen van vandaag, zo'n 15 minuten achter. De gevalideerde stromen van
een grens kunnen achterlopen: die over de Duitse grens publiceert Elia een dag later dan
de andere. Terwijl de webapplicatie draait, samplet ze de bijna-realtime stromen van
vandaag elke 15 minuten en bewaart ze in de cache, waar ze aanvullen wat ods026 nog niet
heeft, ook voor de command line tool (zie de
[documentatie](docs/web-app.nl.md#bijna-realtime-grensoverschrijdende-stromen-samplen) van
de webapplicatie). Eén request per dag haalt de stromen van alle grenzen op.

De stromen beginnen op 1 januari 2015, en de periode kan hoogstens vandaag eindigen. Niet
elke grens bestond toen al: Luxemburg begint op 1 oktober 2017, het Verenigd Koninkrijk
(Nemo Link) op 1 december 2018 en Duitsland (ALEGrO) op 21 september 2020. Vóór die datums
is de kolom van de grens 0. Een stroom die Elia (nog) niet gepubliceerd heeft, is `nan`,
en de nettosom dan ook: zonder samples kan de Duitse kolom van gisteren nog `nan` zijn.
`-cb` kan niet gecombineerd worden met `-ap` of `-pr`.

### Metingen die (nog) niet gepubliceerd zijn

Elia publiceert voorspellingen vóór metingen: voor de rest van vandaag en voor dagen in de
toekomst (PV ongeveer 10 dagen vooruit, wind ongeveer 6 dagen vooruit) zijn er alleen
voorspellingen. Metingen die niet gepubliceerd zijn, worden in de CSV-uitvoer als `nan`
getoond (`-sd` mag een datum in de toekomst zijn; met `-ap` faalt zo'n dag, omdat er geen
productiegegevens zijn). De geschiedenis van Elia bevat ook metingen die nooit
gepubliceerd werden (bv. PV om 23:45 op 2024-10-15). Een ontbrekende PV-meting van een
afgelopen kwartier 's nachts wordt als 0 getoond, omdat zonnepanelen dan niets produceren;
de nacht begint hier een uur na zonsondergang en eindigt een uur voor zonsopgang in
België. Andere ontbrekende metingen worden als `nan` getoond. Een dag met zulke metingen
komt pas in de cache als hij meer dan 7 dagen oud is: dan is een ontbrekende meting een
blijvend gat.

Enkele uren na middernacht verplaatst Elia de afgelopen dag van zijn bijna-realtime PV- en
winddatasets naar zijn historische, en een tijdlang zit die dag in geen van beide: eerst
wind, dan PV. Een dag zonder windgegevens wordt getoond met `nan` in de windkolommen.
Terwijl de webapplicatie draait, samplet ze de PV- en windgegevens van vandaag elke 15
minuten, en die samples vullen de metingen aan die Elia niet heeft, ook voor de command
line tool (zie de
[documentatie](docs/web-app.nl.md#bijna-realtime-pv--en-windgegevens-samplen) van de
webapplicatie).

### Omgaan met gaten in de productiegegevens

In de productiegegevens van Elia (`-ap`) ontbreken af en toe enkele kwartieren voor alle
energiebronnen. Zulke kwartieren worden in de productiekolommen van de CSV-uitvoer als
`nan` getoond, in plaats van weggelaten of op 0 gezet te worden. Een grafiek die op basis
van de CSV gemaakt wordt, kan dan een gat tonen waar gegevens ontbreken, in plaats van een
lijn die er recht overheen loopt of een val naar nul. Zo leest
[pgfplots](https://ctan.org/pkg/pgfplots), een LaTeX-pakket om gegevens in documenten te
plotten, de CSV-uitvoer rechtstreeks in (`\addplot table [col sep=semicolon]`); met de
asoptie `unbounded coords=jump` onderbreekt het de lijn bij elke `nan`. De webapplicatie
toont ze als gaten in de productiegrafieken; de productiemix vult ze op met het gemeten
vermogen van wind en zon, als dat beschikbaar is.

## Webapplicatie (Apache ECharts)

Het subproject `web` is een Play-applicatie die dezelfde gegevens als interactieve
grafieken toont: PV, wind en PV + wind (gemeten tegenover voorspeld), load factors, de
productiemix per energiebron en de day-aheadprijzen.

Start ze zoals beschreven in [De `eliaods` webapplicatie
uitvoeren](#de-eliaods-webapplicatie-uitvoeren) en surf naar <http://localhost:9000>. De
periode (van/tot, hoogstens 31 dagen) staat in de URL (bv.
`/?date=2026-11-24&end=2026-11-30`), zodat je een weergave als bladwijzer kunt bewaren.
Een periode begint ten vroegste op 1 januari 2015, de eerste dag met grensoverschrijdende
stromen.

![De bovenkant van de pagina voor 9 tot 16 december 2025: de periodekeuze, de statusregel, de samenvattende tegels en de grafieken voor fotovoltaïsche energie en wind](docs/images/overview.png)

Onder de titel staat de periodekeuze: de datums, ‹ en › om de periode met haar eigen
lengte te verschuiven, -1M/+1M en -1Y/+1Y om ze een maand of een jaar te verschuiven, en
-3d/+4d voor de dagen rond vandaag. De statusregel noemt de periode en wat ontbreekt,
zoals dagen die niet opgehaald konden worden, en wanneer de server de gegevens van de
recente dagen opgehaald heeft. De tegels vatten de periode samen: op de eerste rij de
energie per bron met haar piek en voorspelling, en de totale productie; op de tweede de
batterijopslag, de grensoverschrijdende uitwisseling en de gemiddelde day-aheadprijs. Elke
tegel houdt zijn plaats: terwijl zijn bron laadt, toont hij "loading…", en als zijn bron
geen gegevens voor de periode heeft, "no data for this period". De tegel "Cross-border"
geeft de netto-uitwisseling van België, de som van de stromen met alle buurlanden
(positief is een netto-export, negatief een netto-import), en de uitwisseling met elk
buurland. Kwartieren waarin een grens nog niet gepubliceerd is, tellen niet mee, en de
tegel vermeldt dat. Elia publiceert PV en wind vrijwel in real time, de productie per
brandstoftype enkele uren achteraf: voor een periode die vandaag eindigt, vermeldt de
tegel "Total production" tot wanneer de productie bekend is, en kan hij dus minder tonen
dan de tegel "PV + wind energy". Daaronder geeft hij een schatting tot de laatste meting
van PV en wind: de gemeten PV + wind, plus de andere brandstoffen aan hun laatst
gepubliceerde waarde. Het info-driehoekje rechts van het label opent een korte uitleg; Esc
of een klik erbuiten sluit die.

### Beschikbaarheid van de gegevens

De bronnen beginnen op verschillende datums: de productie per energiebron op 1 januari
2020, PV en wind op 1 oktober 2020, de grensoverschrijdende stromen op 1 januari 2015 en
de day-aheadprijzen op 5 januari 2015. Ze eindigen ook verschillend: de productiegegevens
en de grensoverschrijdende stromen stoppen bij het laatste kwartier dat Elia gepubliceerd
heeft, de prijzen bij morgen (gepubliceerd rond 14:00), en PV en wind gaan verder met
voorspellingen. De pagina toont elke bron waar ze gegevens heeft: vóór 2020 alleen de
grensoverschrijdende stromen en de prijzen.

Boven de tegels toont een beschikbaarheidstijdlijn (de kaart "Data availability") per
bron waar in de periode haar gegevens beschikbaar zijn, alleen voorspeld (gestreept) of
niet beschikbaar. Een bron zonder gegevens in de periode heeft geen grafieken, en de
beschikbaarheidstijdlijn toont waarom. Beweeg je er met de muis over, dan zie je voor elke
bron de toestand op dat moment en hoe lang die duurt:

![De beschikbaarheid van de gegevens in de weergave -3d/+4d: PV en wind gemeten tot vandaag en daarna voorspeld, productiegegevens tot vandaag, prijzen tot en met de laatste gepubliceerde dag](docs/images/availability.png)

### Grafieken

De verticale as van elke grafiek vermeldt de grootheid en de eenheid, zoals "Power (MW)"
of "Price (€/MWh)". De grafieken van een periode kun je samen in- en uitzoomen (met de
schuifbalk, of door in een grafiek te scrollen). Als je met de muis over een grafiek
beweegt, verschijnt de tijdlijn met haar waarden in alle grafieken:

![De muis op zaterdag 13 december 12:45 in de grafiek van fotovoltaïsche energie toont de tijdlijn en de waarden van dat moment ook in de grafieken voor wind, fotovoltaïsche energie + wind en de load factors](docs/images/linked-time.png)

De productiegegevens van Elia verschijnen in de grafieken "All renewables + nuclear",
"Fossil gas and oil" en "Production mix", en in de tegels voor de totale productie en de
batterijopslag. Ze kosten 12 requests naar Elia per dag, dus ze worden na de gegevens van
PV en wind opgehaald, en hun grafieken vullen zich zodra ze binnenkomen. De productiemix
stapelt het opgewekte vermogen per energiebron. Opslag toont alleen het ontladen (Elia
publiceert het laden niet); batterijopslag is gearceerd om ze te onderscheiden van de
pompcentrales. Een gestreepte lijn toont productie − netto-export (het totale verbruik):
de productie van België min zijn netto-export (negatief bij import, zoals in de grafiek
van de grensoverschrijdende stromen), de elektriciteit die in België verbruikt wordt (voor
zover de productiegegevens van Elia volledig zijn). Waar de lijn boven de stapel loopt,
importeert België het verschil; waar ze onder de top van de stapel loopt, wordt het deel
boven de lijn geëxporteerd. Als er prijzen getoond worden, geeft een paneel onder de mix
de day-aheadprijs (€/MWh) op dezelfde tijdas: in- en uitzoomen en de muis erover bewegen
werken op beide:

![De productiemix van 9 tot 16 december 2025, gestapeld per energiebron, met productie − netto-export en de day-aheadprijs in een paneel eronder](docs/images/production-mix.png)

Elia publiceert productiegegevens uren later dan zijn metingen van PV en wind. Waar er
(nog) geen productiegegevens zijn, loopt de productiemix door met het gemeten vermogen van
wind op zee, wind op land en zon, in een fletsere tint. Dat vermogen telt niet mee in de
tegel voor de totale productie, en ook niet in de productiekolommen van de gegevenstabel.

Twee grafieken tonen de grensoverschrijdende stromen, boven nul export uit België en onder
nul import naar België. "Cross-border flows" is een tijdgrafiek zoals de andere: per
kwartier de stroom met elk buurland en de netto-export, in MW (negatief bij een
netto-import). "Daily cross-border exchange" telt ze per dag op, in GWh: een staaf per
buurland. Beweeg je met de muis over een dag, dan zie je zijn waarden en de nettosom, en
"Daily values as a table" toont ze allemaal. Vandaag telt alleen de kwartieren tot nu, en
een grens die Elia (nog) niet gepubliceerd heeft, heeft geen staaf of lijn. Net als bij de
dagelijkse prijsstatistieken focust een klik op een dag alle tijdgrafieken op die dag:

![De grensoverschrijdende stromen van zaterdag 13 december 2025 per kwartier, en de dagelijkse uitwisseling van 9 tot 16 december 2025 met die dag gemarkeerd](docs/images/cross-border.png)

Zodra de opties uit beeld gescrold zijn, houdt een compacte balk bovenaan de periode bij
de hand: verschuif ze met ‹ en ›, of ga terug naar boven met "Options ↑". Ze bevat ook een
korte versie van de beschikbaarheidstijdlijn, met dezelfde rijen:

![De compacte balk bovenaan het venster, boven de grafieken: de periode, de knoppen om ze te verschuiven, de korte beschikbaarheidstijdlijn en "Options ↑"](docs/images/sticky-bar.png)

### Voorspellingen

De pagina kan ook dagen na vandaag tonen (alleen voorspellingen), tot 5 dagen vooruit. De
weergave -3d/+4d, van drie dagen geleden tot vier dagen vooruit, toont de gemeten
productie tot nu, gevolgd door de voorspellingen. Een dag die niet opgehaald kan worden,
of waarvoor nog geen voorspelling is, wordt met een waarschuwing overgeslagen en als gat
getoond.

![De weergave -3d/+4d op 16 december 2026: fotovoltaïsche energie en wind gemeten tot die dag, voorspellingen voor de vier dagen erna](docs/images/forecast.png)

### Day-aheadprijzen in de webapplicatie

Day-aheadprijzen worden getoond als de server een ENTSO-E API-sleutel heeft (zie
[docs/web-app.nl.md](docs/web-app.nl.md#day-aheadprijzen)). Ze verschijnen in een eigen
grafiek (een trapgrafiek: elke prijs geldt voor haar uur of kwartier), in een tegel met
het gemiddelde (gewogen naar duur), het minimum en het maximum, en in een kolom van de
gegevenstabel. ENTSO-E is traag, dus de prijzen verschijnen zodra ze binnenkomen, na de
andere grafieken. Dagen tot en met morgen zonder prijzen (bv. morgen vóór ongeveer 14:00)
worden in de statusregel genoemd; dagen na morgen niet, omdat hun prijzen nog niet
gepubliceerd kunnen zijn.

### Dagelijkse prijsstatistieken: focussen op een dag

Een grafiek met dagelijkse prijsstatistieken toont per dag het bereik, het 20e tot 80e
percentiel en de mediaan van de prijs. Klik je daar op een dag, dan tonen alle
tijdgrafieken die dag (de gegevens van de hele periode blijven geladen); klik er opnieuw
op, druk op Esc of gebruik "Show whole period" om de hele periode weer te zien.

Een week day-aheadprijzen, naast hun dagelijkse statistieken:

![De day-aheadprijs van 9 tot 16 december 2025 en de dagelijkse statistieken, met de hint om op een dag te klikken](docs/images/zoom-period.png)

Na een klik op zaterdag toont de prijsgrafiek, zoals alle tijdgrafieken, die dag; de
statistieken tonen nog altijd de hele week, met de dag gemarkeerd:

![De grafiek van de day-aheadprijs gefocust op zaterdag 13 december 2025, de dag gemarkeerd in de dagelijkse statistieken](docs/images/zoom-day.png)

### Meer over de webapplicatie

Configuratie (parallel ophalen, lengte van de periode, dagen met voorspellingen, de
ENTSO-E-sleutel), de JSON-API, de applicatie in productie draaien en deze
schermafbeeldingen opnieuw maken: [docs/web-app.nl.md](docs/web-app.nl.md).

## Cache

Gegevens van dagen die minstens een dag geleden geëindigd zijn (Belgische tijd) en
volledig zijn (een PV- en windmeting voor elk kwartier), komen in de cache, zodat zo'n dag
meteen opnieuw opgehaald kan worden. Elia publiceert gegevens met een vertraging tot
enkele uren, dus de gegevens van vandaag en gisteren komen niet in de cache: de command
line tool haalt ze elke keer bij Elia op, de webapplicatie met een interval (zie haar
[documentatie](docs/web-app.nl.md#recente-dagen-met-een-interval-opgehaald)). De command
line tool en de webapplicatie delen de cache, die in de cachemap van het platform staat:

| Platform | Map                                       |
|----------|-------------------------------------------|
| Linux    | `$XDG_CACHE_HOME/eliaods` of `~/.cache/eliaods` |
| macOS    | `~/Library/Caches/org.eloots.eliaods`     |
| Windows  | `%LOCALAPPDATA%\eloots\eliaods\cache`      |

De map volgt de conventies van elk platform (via de bibliotheek
[directories](https://github.com/dirs-dev/directories-jvm)), op basis van de identificatie
van de applicatie: qualifier `org`, organisatie `eloots` en applicatie `eliaods`, zoals in
de pakketnaam `org.eloots.eliaods` (zie `EliaCache.platformDirectory`). Ze is voor elke
gebruiker dezelfde; alleen de thuismap (`~`, `%LOCALAPPDATA%`) verschilt.

Elke dag is een JSON-bestand in `v2/<regio>/<yyyy-MM-dd>.json`. Grensoverschrijdende
stromen worden bewaard in `v2/cross-border/<yyyy-MM-dd>.json` zodra een dag meer dan 7
dagen oud is, wanneer Elia zijn bijna-realtime stromen door gevalideerde vervangen heeft.
De bijna-realtime stromen die de webapplicatie samplet, worden bewaard in
`v2/cross-border-sampled/<yyyy-MM-dd>.json`, tot ods026 elke grens van de dag heeft, of
hoogstens 7 dagen; haar PV- en windsamples in `v2/pv-wind-sampled/<yyyy-MM-dd>.json`, tot
de historische datasets van Elia elke meting van de dag hebben, of hoogstens 7 dagen.
Day-aheadprijzen worden apart bewaard, in `prices-v1/BE/<yyyy-MM-dd>.json`, zodra een dag
volledig is (gepubliceerde prijzen veranderen niet), dus ook die van morgen. Elia kan
gepubliceerde gegevens herzien; om een dag opnieuw op te halen en de cache bij te werken,
gebruik je `-rc` op de command line (of `refresh=true` in een request van de web-API, als
de server dat toelaat). De cache leeg je door de map te verwijderen.

### De cache vullen

Na het installeren van de applicaties is de cache leeg. Je kunt hem vullen voordat je de
command line tool of de webapplicatie voor het eerst gebruikt, zodat geen van beide later
op Elia of ENTSO-E hoeft te wachten. De command line tool doet dat met `-pp`
(`--prepopulate`), dat de cache vult met alle gegevens die er zijn:

```
eliaods -pp
eliaods -pp -pi 5
eliaods -pp -cb
```

Het haalt elke dag op die nog niet in de cache zit, van 2 dagen geleden terug tot de
eerste dag van elke bron: de PV- en windgegevens van Elia vanaf 1 oktober 2020, zijn
productiegegevens vanaf 1 januari 2020, zijn grensoverschrijdende stromen vanaf 1 januari
2015 (tot 8 dagen geleden) en, met een ENTSO-E API-sleutel, de day-aheadprijzen vanaf 5
januari 2015. Latere dagen komen toch niet in de cache (zie hierboven). `-pr` en `-cb`
beperken het tot de prijzen en de grensoverschrijdende stromen: `-pp -cb` vult alleen de
grensoverschrijdende stromen, `-pp -pr -cb` beide. De dagen worden van nieuw naar oud
opgehaald, in blokken van 31 dagen, met een pauze na elk blok waarvoor gegevens opgehaald
werden: standaard 1 seconde, of het aantal seconden dat je met `-pi` opgeeft. Binnen een
blok worden telkens `-par` dagen van Elia tegelijk opgehaald, en de prijzen in één
request.

`-pp` toont zijn voortgang op stdout, één regel per blok, bv.:

```
[3/141] 2026-09-15 – 2026-10-15: PV, wind and production: 31 retrieved, 0 cached already · prices: 31 retrieved, 0 cached already
```

Dagen die niet opgehaald konden worden, of waarvan de gegevens niet volledig zijn, worden
op het einde opgesomd, op stderr, en de exitstatus is dan niet 0. Dagen die al in de cache
zitten, worden niet opnieuw opgehaald: een onderbroken run gaat verder waar hij stopte als
je `-pp` opnieuw start, en een nieuwe run probeert de mislukte dagen opnieuw. `-sd` en
`-ed` beperken de periode, bv. tot het laatste jaar. `-pp` kan niet gecombineerd worden
met `-ap`, `-nh` of `-rc`.

Een lege cache vullen kost ongeveer 40.000 requests naar Elia, de meeste voor
productiegegevens (12 per dag), en een 140-tal naar ENTSO-E, die elk 10 tot 20 seconden
duren: in totaal ongeveer twee uur (75 dagen duurden minder dan 4 minuten). De cache is
daarna ongeveer 250 MB groot, waarvan zo'n 70 MB grensoverschrijdende stromen.

Terwijl de webapplicatie draait, vult ze de cache zelf met de recente dagen, één keer per
dag: zie de [documentatie](docs/web-app.nl.md#de-cache-elke-dag-vullen).

## Licentie

Copyright 2026 - Eric Loots. Gelicentieerd onder de Apache License, Version 2.0: zie
[LICENSE](LICENSE) en [NOTICE](NOTICE). De gegevens die de applicaties ophalen, worden
door Elia en ENTSO-E onder hun eigen voorwaarden gepubliceerd.
