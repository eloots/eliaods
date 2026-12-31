# Accessing electricity production statistics & pricing data for the Belgian market

English | [Nederlands](README.nl.md)

`eliaods` consists of a CLI application and a web application.

The CLI application allows one to:

- Retrieve wind and photovoltaic production data from Elia's Open Data datasets. These
  datasets contain data specific to the electricity market in Belgium.
- Retrieve production data for other electricity generation data (nuclear, battery
  storage, hydro, ...), also from Elia's Open Data datasets.
- Retrieve the physical cross-border flows between Belgium and its neighbours (the
  Netherlands, Germany, Luxembourg, France and the United Kingdom), also from Elia's Open
  Data datasets.
- Retrieve EPEX/SPOT electricity pricing data from the ENTSO-E website. ENTSO-E publishes
  this information at the European level. In this application, only data specific to the
  Belgian market is utilised.

The data sources:

- Photovoltaic:
  - [ods032 - Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data up to 25/10/2026](https://opendata.elia.be/explore/dataset/ods032/information/)
  - [ods209 - Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data as of 26/10/2026](https://opendata.elia.be/explore/dataset/ods209/information/)
  - [ods210 - Photovoltaic power production estimation and forecast on Belgian grid (Near real-time)](https://opendata.elia.be/explore/dataset/ods210/information/)
- Wind:
  - [ods086 - Wind power production estimation and forecast on Belgian grid (Near real-time)](https://opendata.elia.be/explore/dataset/ods086/information/)
  - [ods031 - Wind power production estimation and forecast on Belgian grid (Historical)](https://opendata.elia.be/explore/dataset/ods031/information/)
- Production by fuel type:
  - [ods201 - Total generation - aggregated by fuel type](https://opendata.elia.be/explore/dataset/ods201/information/)
- Cross-border flows:
  - [ods026 - Physical flow - by border](https://opendata.elia.be/explore/dataset/ods026/information/)
  - [ods160 - Physical flow - by border (Near real-time)](https://opendata.elia.be/explore/dataset/ods160/information/)
- ENTSO-E pricing:
  - [ENTSO-E EPEX SPOT pricing Belgian zone](https://transparency.entsoe.eu/market/energyPrices?appState=%7B%22sa%22%3A%5B%22BZN%7C10YBE----------2%22%5D%2C%22st%22%3A%22BZN%22%2C%22mm%22%3Atrue%2C%22ma%22%3Afalse%2C%22sp%22%3A%22HALF%22%2C%22dt%22%3A%22TABLE%22%2C%22df%22%3A%222026-12-22%22%2C%22ii%22%3Anull%2C%22ps%22%3Anull%2C%22tz%22%3A%22CET%22%7D)

After retrieval of the data for a given time period, the retrieved data is cached on disk
for periods during which the data is static. Subsequent queries for which the data is
cached will be fast as no online retrieval is required. See [Cache](#cache).

The web application allows easy querying and presentation of the relevant production and
pricing information in various charts.

## Installing and running the applications

### Getting an ENTSO-E API key and making it available to the `eliaods` application

In order to access the pricing data from the ENTSO-E web service, an API key needs to be
available to the application. The key is only needed for the day-ahead prices: the CLI's
`-pr` option and the price charts in the web application. Without it, both work, but
without prices.

As a first step, register on the ENTSO-E website and request an API key. Instructions can
be found here: [Getting an API key for the ENTSO-E transparency
platform](https://transparencyplatform.zendesk.com/hc/en-us/articles/12845911031188-How-to-get-security-token)

Next, make the API key available by setting an environment variable. Start by putting the
key in a file with the appropriate protections.

The following steps (macOS/Linux) can be executed to achieve this. They are written for
zsh, the default shell on macOS; for bash, see the note below.

```bash
$ mkdir -p ~/.config/entsoe

$ read -rs "key?ENTSO-E API key: " && printf 'export ENTSOE_API_KEY=%s\n' "$key" > ~/.config/entsoe/env && unset key

$ chmod 600 ~/.config/entsoe/env
```

Finally, add the following line to `~/.zshrc`:

```bash
[ -f ~/.config/entsoe/env ] && source ~/.config/entsoe/env
```

From now on, new shells will have the `ENTSOE_API_KEY` environment variable holding the
API key.

With bash, read the key with `read -rsp "ENTSO-E API key: " key` instead, and add the line
to `~/.bashrc`.

### Running the `eliaods` CLI

Download the appropriate version (Linux/Windows/macOS) of the `eliaods` application from
the [releases](https://github.com/eloots/eliaods/releases) page on GitHub. It is a native
executable: it needs neither Java nor sbt.

On macOS and Linux, rename the downloaded file to `eliaods` and make it executable. On
macOS, also remove the quarantine flag that the browser set: macOS refuses to run a
downloaded program that is not signed.

```bash
$ mv ~/Downloads/eliaods-arm64-apple-darwin eliaods      # or eliaods-x86_64-pc-linux
$ chmod +x eliaods
$ xattr -d com.apple.quarantine eliaods                  # macOS only
```

On Windows, rename `eliaods-x86_64-pc-win32.exe` to `eliaods.exe`. Put the executable in a
folder on your `PATH` to run it from anywhere.

Test the CLI by displaying the help instructions (`eliaods -v` prints the version, which
comes from the release's git tag):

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

Options for uncommon situations are left out of the help; `--full-help` also lists them.
They are described in [Extra CLI features](docs/cli-extras.md).

### Running the `eliaods` web application

The web application needs Java (version 25). It can be run from a release, which needs
nothing else, or from the source code, which also needs a clone of this repository and
[sbt](https://www.scala-sbt.org) (Scala Build Tool). Start it from a shell that has the
`ENTSOE_API_KEY` environment variable, to see prices.

#### Install Java

The easiest way to install Java is to use a package manager such as
[SDKMAN](https://sdkman.io/install/). Simply follow the instructions on the site.

After installing SDKMAN, installing Java 25 is as simple as running `sdk install java`
with a Java 25 version: any will do. `sdk list java` shows the available versions; for
example, for Temurin 25.0.5.1+2:

```bash
$ sdk install java 25.0.5.1+2-tem
```

Verify the installed Java version (the first line should show version 25):

```bash
$ java -version
openjdk version "25.0.5.1" 2026-11-17 LTS
OpenJDK Runtime Environment Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS)
OpenJDK 64-Bit Server VM Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS, mixed mode, sharing)
```

#### From a release

Download `eliaods-web-<version>.zip` from the
[releases](https://github.com/eloots/eliaods/releases) page, unzip it, and start it with a
secret of your own (at least 32 bytes; the application refuses to start without one):

```bash
$ unzip eliaods-web-0.3.0.zip && cd eliaods-web-0.3.0
$ export APPLICATION_SECRET=$(openssl rand -base64 48)
$ bin/eliaods-web
```

On Windows, set `APPLICATION_SECRET` and run `bin\eliaods-web.bat`. Then point a web
browser to `localhost:9000`.

#### From the source code

Clone this repository: if you're reading this, one can safely assume that you will be able
to clone a repository.

Install sbt: with SDKMAN installed in the previous step, installing sbt is simple. Just
run `sdk install sbt`.

Change to the cloned repository's root folder and run `sbt web/run`. Next, point a web
browser to `localhost:9000` and start exploring the data.

## Command line tool

### Periods

`-sd` and `-ed` (both `yyyyMMdd`, the end date included) select a period of at most 31
days, e.g.

```
eliaods -sd 20261124 -ed 20261130 -ap
```

A period is retrieved day by day, so cached days are reused; by default 4 days are
retrieved in parallel (`-par 1` retrieves one day at a time). If the data of a day cannot
be retrieved, the command fails and names that day. Elia refreshes the data of today and
later every few minutes, and for some 20 seconds days are then missing or incomplete: the
command asks for such a day again, for at most 30 seconds per dataset.

A period starts on 1 October 2020 at the earliest, the first day of Elia's PV and wind
data, also with `-ap`: production data starts on 1 January 2020, but is reported together
with PV and wind. It ends at most 5 days after today (forecasts), with `-ap` today. Other
dates are refused, without contacting Elia. Day-ahead prices have [their own
limits](#day-ahead-prices).

### Day-ahead prices

`-pr` prints the EPEX SPOT day-ahead prices for the Belgian bidding zone instead, from the
[ENTSO-E Transparency Platform](https://transparency.entsoe.eu), as a separate CSV:

```
eliaods -pr -sd 20250928 -ed 20251001
DateTime;DateTime UTC;Day-ahead price (EUR/MWh)
2025-09-28 00:00;2025-09-27T22:00:00Z;87.61
...
```

Each price applies from its time until the next one: prices are hourly up to 29 September
2025 and per quarter of an hour from 30 September 2025, and are printed at that
resolution. The first column is Belgian time, the second UTC.

`-pr` needs an ENTSO-E API key: see [Getting an ENTSO-E API
key](#getting-an-entso-e-api-key-and-making-it-available-to-the-eliaods-application).
`-ak` passes a key on the command line instead, but it then ends up in the shell history.

Prices start on 5 January 2015. Prices for tomorrow are published around 14:00; the period
can end tomorrow at most. ENTSO-E takes 10 to 20 seconds per request, whatever its length,
so all days of a period that are not cached are retrieved in a single request. `-pr`
cannot be combined with `-ap`.

### Cross-border flows

`-cb` prints the physical flows across Belgium's borders instead, per quarter of an hour
and in MW, as a separate CSV: one column per neighbouring country and their net sum. A
positive value is export from Belgium, a negative value import into Belgium:

```
eliaods -cb -sd 20261217
DateTime;DateTime UTC;Netherlands (MW);Germany (MW);Luxembourg (MW);France (MW);United Kingdom (MW);Net (MW)
2026-12-17 00:00;2026-12-17T00:00:00+01:00;-1835.203;-996.276;46.963;864.114;1026.128;-894.274
...
```

The flows come from two Elia datasets:
[ods026](https://opendata.elia.be/explore/dataset/ods026) has the validated flows up to
yesterday, and [ods160](https://opendata.elia.be/explore/dataset/ods160) the
near-real-time flows of today only, about 15 minutes behind. The validated flows of a
border can lag: Elia publishes those across the German border a day later than the
others. While the web application runs, it samples today's near-real-time flows every 15
minutes and keeps them in the cache, where they fill in what ods026 does not have yet,
for the command line tool too (see the web application's
[documentation](docs/web-app.md#sampling-the-near-real-time-cross-border-flows)). One
request per day retrieves the flows of all borders.

The flows start on 1 January 2015, and the period can end today at most. Not every border
existed then: Luxembourg starts on 1 October 2017, the United Kingdom (Nemo Link) on
1 December 2018 and Germany (ALEGrO) on 21 September 2020. Before those dates, the
border's column is 0. A flow Elia has not published (yet) is `nan`, and so is the net sum
then: without samples, yesterday's German column can still be `nan`. `-cb` cannot be
combined with `-ap` or `-pr`.

### Measurements not published (yet)

Elia publishes forecasts before measurements: for the rest of today, and for days in the
future (PV about 10 days ahead, wind about 6 days ahead), only forecasts are available.
Measurements that have not been published are reported as `nan` in the CSV output (`-sd`
can be a future date; with `-ap` such a day fails, as there is no production data). Elia's
history also has measurements that were never published (e.g. PV at 23:45 on 2024-10-15).
A missing PV measurement of a quarter hour at night that has ended is reported as 0, as PV
panels produce nothing then; night is taken as starting an hour after sunset and ending an
hour before sunrise in Belgium. Other missing measurements are reported as `nan`. A day
with such measurements is cached only once it is more than 7 days old: by then, a missing
measurement is a permanent gap.

A few hours after midnight, Elia moves the day that ended from its near-real-time PV and
wind datasets to its historical ones, and for a while that day is in neither: wind first,
then PV. A day without wind data is reported with `nan` wind columns. While the web
application runs, it samples today's PV and wind data every 15 minutes, and those samples
fill in the measurements Elia does not have, for the command line tool too (see the web
application's
[documentation](docs/web-app.md#sampling-the-near-real-time-pv-and-wind-data)).

### Handling gaps in production data

Elia's production data (`-ap`) occasionally misses some quarters of an hour for all fuel
types. Such samples are reported with `nan` in the production columns of the CSV output,
rather than being left out or set to 0. A chart made from the CSV can then show a gap
where data is missing, instead of a line drawn straight across it or a drop to zero. For
example, [pgfplots](https://ctan.org/pkg/pgfplots), a LaTeX package for plotting data in
documents, reads the CSV output directly (`\addplot table [col sep=semicolon]`); with the
axis option `unbounded coords=jump`, it interrupts the line at each `nan`. The web
application shows them as gaps in the production charts; the production mix fills them
with the measured wind and solar power, if available.

## Web application (Apache ECharts)

The `web` subproject is a Play application that shows the same data as interactive charts:
PV, wind and PV + wind (measured vs forecast), load factors, the production mix per fuel
type and the day-ahead prices.

Start it as described in [Running the `eliaods` web
application](#running-the-eliaods-web-application) and browse to <http://localhost:9000>.
The period (from/to, at most 31 days) is kept in the URL (e.g.
`/?date=2026-11-24&end=2026-11-30`), so a view can be bookmarked. A period starts on
1 January 2015 at the earliest, the first day with cross-border flows.

![The top of the page for 9 to 16 December 2025: the period controls, the status line, the summary tiles and the photovoltaic and wind charts](docs/images/overview.png)

Under the title are the period controls: the dates, ‹ and › to move the period by its own
length, -1M/+1M and -1Y/+1Y to move it by a month or a year, and -3d/+4d for the days
around today. The status line names the period and what is missing, such as days that
could not be retrieved, and when the server retrieved the data of the recent days. The
tiles sum up the period: energy per source with its peak and forecast and total production
on the first row; battery storage, the cross-border exchange and the average day-ahead
price on the second. Each tile keeps its place: while its source loads, it says
"loading…", and when its source has no data for the period, "no data for this period". The
cross-border tile gives the net exchange of Belgium, the sum of the flows with all
neighbours (positive is a net export, negative a net import), and the exchange with each
neighbour. Quarter hours in which a border has not been published yet are left out, and
the tile says so. Elia publishes PV and wind in near real time, the production per fuel
type a few hours after the fact: for a period that ends today, the total production tile
says until when production is known, and so can show less than the PV + wind tile. Below
that, it gives an estimate up to the last PV and wind measurement: the measured PV + wind,
plus the other fuels at their last published value. The info triangle at the right of its
label opens a short explanation; Esc or a click outside closes it.

### Data availability

The sources start on different dates: production per fuel type on 1 January 2020, PV and
wind on 1 October 2020, cross-border flows on 1 January 2015 and day-ahead prices on
5 January 2015. They also end differently: production data and cross-border flows stop at
the last quarter of an hour Elia has published, prices at tomorrow (published around
14:00), and PV and wind continue as forecasts. The page shows each source where it has
data: before 2020, only the cross-border flows and the prices.

Above the tiles, a timeline shows for each source where in the period its data is
available, forecast only (dashed) or not available. A source without data in the period
has no charts, and the timeline shows why. Hovering the timeline names the state of each
source at that moment and how long it lasts:

![The data availability of the -3d/+4d view: PV and wind measured up to today and forecast after it, production data up to today, prices up to the last day published](docs/images/availability.png)

### Charts

The vertical axis of each chart names its quantity and unit, such as "Power (MW)" or
"Price (€/MWh)". The charts of a period can be zoomed (slider, or scroll in a chart), all
together. Hovering a chart shows the time line, with its values, in all of them:

![Hovering Saturday 13 December 12:45 in the photovoltaic chart shows the time line and the values of that moment in the wind, photovoltaic + wind and load factor charts too](docs/images/linked-time.png)

Elia's production data is shown in the charts "All renewables + nuclear", "Fossil gas and
oil" and "Production mix", and in the total production and battery storage tiles. It takes
12 requests to Elia per day, so it is retrieved after the PV and wind data, and its charts
fill in when it arrives. The production mix stacks the generated power by fuel type.
Storage only shows discharging (Elia does not publish charging); battery storage is
hatched to set it apart from pumped hydro storage. A dashed line gives production − net
export (total consumption): the production of Belgium minus its net export (negative for
an import, as in the cross-border flows chart), the electricity used in Belgium (as far as
Elia's production data is complete). Where the line runs above the stack, Belgium imports
the difference; where it runs below the top of the stack, the part above the line is
exported. When prices are shown, a panel under the mix gives the day-ahead price (€/MWh)
on the same time axis: zooming and hovering apply to both:

![The production mix of 9 to 16 December 2025, stacked by fuel type, with production − net export and the day-ahead price in a panel below it](docs/images/production-mix.png)

Elia publishes production data hours later than its PV and wind measurements. Where there
is no production data (yet), the production mix continues with the measured offshore wind,
onshore wind and solar power, in a faded shade. These are not counted in the total
production tile, nor in the production columns of the data table.

Two charts show the cross-border flows, above zero export from Belgium and below zero
import into Belgium. "Cross-border flows" is a time chart like the others: per quarter of
an hour, the flow with each neighbouring country and the net export, in MW (negative for a
net import). "Daily cross-border exchange" sums them up per day, in GWh: a bar per
neighbour. Hovering a day gives its values and the net sum, and "Daily values as a table"
shows them all. Today counts only the quarter hours so far, and a border Elia has not
published (yet) has no bar or line. As in the daily price statistics, clicking a day
focuses all time charts on it:

![The cross-border flows of Saturday 13 December 2025 per quarter hour, and the daily exchange of 9 to 16 December 2025 with that day highlighted](docs/images/cross-border.png)

Once the options have scrolled out of view, a compact bar at the top keeps the period at
hand: move it with ‹ and ›, or go back up with "Options ↑". It also has a short version
of the data availability timeline, with the same rows:

![The compact bar at the top of the window, above the charts: the period, the buttons to move it, the short data availability timeline and "Options ↑"](docs/images/sticky-bar.png)

### Forecasts

The page can also show days after today (forecasts only), up to 5 days ahead. The -3d/+4d
view, from three days ago to four days ahead, shows the measured output up to now followed
by the forecasts. A day that cannot be retrieved, or has no forecast yet, is skipped with
a warning and shown as a gap.

![The -3d/+4d view on 16 December 2026: photovoltaic and wind measured up to that day, forecasts for the four days after](docs/images/forecast.png)

### Day-ahead prices

Day-ahead prices are shown when the server has an ENTSO-E API key (see
[docs/web-app.md](docs/web-app.md#day-ahead-prices)). They appear in their own chart (a
step line: each price holds for its hour or quarter of an hour), a tile with the average
(weighted by duration), minimum and maximum, and a column in the data table. ENTSO-E is
slow, so the prices are shown when they arrive, after the other charts. Days up to
tomorrow without prices (e.g. tomorrow before about 14:00) are named in the status line;
days after tomorrow are not, as their prices cannot have been published yet.

### Daily price statistics: focusing on a day

A chart of daily price statistics shows per day the range, the 20th to 80th percentile and
the median price. Clicking a day there focuses all time charts on that day (the period's
data stays loaded); click it again, press Esc or use "Show whole period" to see the whole
period again.

A week of day-ahead prices, next to their daily statistics:

![The day-ahead price of 9 to 16 December 2025 and its daily statistics, with the hint to click a day](docs/images/zoom-period.png)

After clicking Saturday: the price chart, like all time charts, shows that day; the
statistics keep the whole week, with the day highlighted:

![The day-ahead price chart focused on Saturday 13 December 2025, the day highlighted in the daily statistics](docs/images/zoom-day.png)

### More about the web application

Configuration (parallel retrieval, period length, forecast days, the ENTSO-E key), the
JSON API, running it in production and making these screenshots again:
[docs/web-app.md](docs/web-app.md).

## Cache

Data of days that ended at least a day ago (Belgian time) and are complete (a PV and wind
sample for every quarter of an hour) is cached, so retrieving such a day again is
instantaneous. Elia publishes data with a delay of up to several hours, so today's and
yesterday's data are not cached: the command line tool retrieves them from Elia every
time, the web application at an interval (see its
[documentation](docs/web-app.md#recent-days-retrieved-at-an-interval)). The command line
tool and the web application share the cache, which is stored in the platform's cache
directory:

| Platform | Directory                                 |
|----------|-------------------------------------------|
| Linux    | `$XDG_CACHE_HOME/eliaods` or `~/.cache/eliaods` |
| macOS    | `~/Library/Caches/org.eloots.eliaods`     |
| Windows  | `%LOCALAPPDATA%\eloots\eliaods\cache`      |

The directory follows each platform's conventions (via the
[directories](https://github.com/dirs-dev/directories-jvm) library), from the
application's identifier: qualifier `org`, organisation `eloots` and application
`eliaods`, as in the package name `org.eloots.eliaods` (see
`EliaCache.platformDirectory`). It is the same for every user; only the home directory
(`~`, `%LOCALAPPDATA%`) differs.

Each day is a JSON file in `v2/<region>/<yyyy-MM-dd>.json`. Cross-border flows are cached
in `v2/cross-border/<yyyy-MM-dd>.json` once a day is more than 7 days old, when Elia has
replaced its near-real-time flows by validated ones. The near-real-time flows the web
application samples are kept in `v2/cross-border-sampled/<yyyy-MM-dd>.json`, until ods026
has every border of the day, or at most 7 days; its PV and wind samples in
`v2/pv-wind-sampled/<yyyy-MM-dd>.json`, until Elia's historical datasets have every
measurement of the day, or at most 7 days. Day-ahead prices are cached separately, in
`prices-v1/BE/<yyyy-MM-dd>.json`, as soon as a day is complete (published prices do not
change), so also tomorrow's. Elia may revise published data; to retrieve a day again and
update the cache, use `-rc` on the command line (or `refresh=true` in a web API request,
if the server allows it). Deleting the directory clears the cache.

### Filling the cache

After installing the applications, the cache is empty. It can be filled before the command
line tool or the web application is first used, so that neither has to wait for Elia or
ENTSO-E later. The command line tool does this with `-pp` (`--prepopulate`), which fills
the cache with all the data there is:

```
eliaods -pp
eliaods -pp -pi 5
eliaods -pp -cb
```

It retrieves every day that is not cached yet, from 2 days ago back to the first day of
each source: Elia's PV and wind data from 1 October 2020, its production data from 1
January 2020, its cross-border flows from 1 January 2015 (up to 8 days ago) and, with an
ENTSO-E API key, day-ahead prices from 5 January 2015. Later days are not cached anyway
(see above). `-pr` and `-cb` limit it to the prices and the cross-border flows: `-pp -cb`
fills only the cross-border flows, `-pp -pr -cb` both. The days are retrieved newest
first, in chunks of 31 days, with a pause after each chunk for which data was retrieved: 1
second by default, or the number of seconds given with `-pi`. Within a chunk, `-par` days
of Elia data are retrieved in parallel, and the prices in one request.

`-pp` prints its progress on stdout, one line per chunk, e.g.:

```
[3/141] 2026-09-15 – 2026-10-15: PV, wind and production: 31 retrieved, 0 cached already · prices: 31 retrieved, 0 cached already
```

Days that could not be retrieved, or whose data is not complete, are listed at the end, on
stderr, and the exit status is then not 0. Days already cached are not retrieved again: an
interrupted run continues where it stopped when `-pp` is started again, and running it
again retries the days that failed. `-sd` and `-ed` limit the period, e.g. to the last
year. `-pp` cannot be combined with `-ap`, `-nh` or `-rc`.

An empty cache takes about 40,000 requests to Elia, most of them for production data (12
per day), and some 140 to ENTSO-E, each of which takes 10 to 20 seconds: about two hours
in all (75 days took under 4 minutes). The cache then takes about 250 MB, of which some
70 MB are cross-border flows.

While the web application runs, it fills the cache with the recent days itself, once a
day: see the [documentation](docs/web-app.md#filling-the-cache-every-day).

## License

Copyright 2026 - Eric Loots. Licensed under the Apache License, Version 2.0: see
[LICENSE](LICENSE) and [NOTICE](NOTICE). The data the applications retrieve is published
by Elia and ENTSO-E under their own terms.
