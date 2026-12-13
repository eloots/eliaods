# Accessing electricity production statistics & pricing data for the Belgian market

`eliaods` consists of a CLI application and a Web application. 

The CLI application allows one to:

- Retrieve Wind, Photovoltaic energy production data from Elia's Opendata datasets. These datasets contain data specific to the electricity market in Belgium
- Retrieve production data for other electricity generation data (Nuclear, Battery Storage, Hydro, ...), also from Elia's Opendata datasets.
- Retrieve EPEX/SPOT electricity pricing data from the ENTSO-E website. ENTSO-E publishes this information at the European level. In this application, only data specific to the Belgium market is utilised.

After retrieval of the data for a given time period, the retrieved data is cached on disk for periods during which the data is static. Subsequent queries for which the data is cached will be fast as no online retrieval is required. See [Cache](#cache).

The Web application allows easy querying and presentation of the relevant production and pricing information in various charts.

## Installation

### Getting an ENTSO-E API key and making it available to the `eliaods` application

In order to access the pricing data from the ENTSO-E web service, an API key needs
to be available to the application. The key is only needed for the day-ahead prices: the CLI's `-pr` option and
the price charts in the Web application. Without it, both work, but without prices.

As a first step, register on the ENTSO-E website and request an API key. Instructions can be found here:
[Getting a API key for the ENTSO-E transparency platform](https://transparencyplatform.zendesk.com/hc/en-us/articles/12845911031188-How-to-get-security-token)

Next, make the API key available by setting an environment variable.
Start by putting the key in a file with the appropriate protections.

The following steps (MacOS/Linux specific) can be executed to achieve this:

```bash
$ mkdir -p ~/.config/entsoe

$ read -rs "key?ENTSO-E API key: " && printf 'export ENTSOE_API_KEY=%s\n' "$key" > ~/.config/entsoe/env && unset key

$ chmod 600 ~/.config/entsoe/env
```

Finally, add the following line to `~/.zshrc`:

```bash
[ -f ~/.config/entsoe/env ] && source ~/.config/entsoe/env
```

From now on, new shells will have the `ENTSOE_API_KEY` environment variable holding
the API key.

### Running the `eliaods` CLI

Download the appropriate version (Linux/Windows/MacOS) of the `eliaods` application from the [releases](https://github.com/eloots/eliaods/releases) page on GitHub.

`eliaods --help` lists the options; `eliaods -v` prints the version, which comes from the release's git tag.

Test the CLI by displaying the help instructions:

```bash
$ target/native-image/eliaods -help
Usage: eliaods [options]

Help options:
  --usage            Print usage and exit
  -h, -help, --help  Print help message and exit

Other options:
  -sd, --start-date yyyyMMdd  Start date, default today (Belgian time)
  -ed, --end-date yyyyMMdd    End date, included; default the start date. A period has at most 31 days
  -nh, --no-header            No header
  -ap, --add-production-data  Report overall production by source
  -pr, --prices               Report day-ahead prices (EUR/MWh) for Belgium from ENTSO-E instead, as a separate CSV. Needs an API key
  -ak, --api-key key          ENTSO-E API key for -pr, default the environment variable ENTSOE_API_KEY (preferred)
  -rc, --refresh-cache        Ignore cached data: retrieve it again and update the cache
  -par, --parallelism days    Number of days of Elia data retrieved in parallel, default 4 (prices are retrieved in one request)
  -v, --version               Print the version and exit
```

### Running the `eliaods` Web application

In order to run the `eliaods` Web application, the following needs to
be present/installed on your system:

- A clone of this code repository.
- Java (version 25)
- [sbt](https://www.scala-sbt.org) (Scala Buid Tool)

#### Clone this GitHub repository

If you're reading this, one can safely assume that you will be able to clone a repository.

#### Install Java

The easiest way to install Java is to use a package manager such as [SDKMAN](https://sdkman.io/install/). Simply follow the instructions on the site.

After installing SDKMAN, the installation of Java 25 is as simple as running the following command:

```bash
# Install Java Temurin version 25.0.5.1+2
$ sdk install java 25.0.5.1+2
```

Verify the installed Java version:

```bash
$ $ java -version
openjdk version "25.0.5.1" 2026-11-17 LTS
OpenJDK Runtime Environment Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS)
OpenJDK 64-Bit Server VM Temurin-25.0.5.1+2 (build 25.0.5.1+2-LTS, mixed mode, sharing)
```

#### Install sbt

With SDKMAN installed in the previous step, installing sbt is simple. Just run `sbt install sbt`

#### Starting the Web application

Change to the cloned repository's root folder and run `sbt web/run`.

Next, point a Web browser to `localhost:9000` and start exploring the data.

## Command line tool

### Periods

`-sd` and `-ed` (both `yyyyMMdd`, the end date included) select a period of at most 31 days, e.g.

```
eliaods -sd 20261124 -ed 20261130 -ap
```

A period is retrieved day by day, so cached days are reused; by default 4 days are retrieved in parallel
(`-par 1` retrieves one day at a time). If the data of a day cannot be retrieved, the command fails and
names that day.

### Day-ahead prices

`-pr` prints the EPEX SPOT day-ahead prices for the Belgian bidding zone instead, from the
[ENTSO-E Transparency Platform](https://transparency.entsoe.eu), as a separate CSV:

```
eliaods -pr -sd 20250928 -ed 20251001
DateTime;DateTime UTC;Day-ahead price (EUR/MWh)
2025-09-28 00:00;2025-09-27T22:00:00Z;87.61
...
```

Each price applies from its time until the next one: prices are hourly up to 29 September 2025 and per
quarter of an hour from 30 September 2025, and are printed at that resolution. The first column is Belgian
time, the second UTC.

`-pr` needs an ENTSO-E API key: see [Getting an ENTSO-E API key](#getting-an-entso-e-api-key-and-making-it-available-to-the-eliaods-application). `-ak` passes a key on the
command line instead, but it then ends up in the shell history.

Prices for tomorrow are published around 14:00; the period can end tomorrow at most. ENTSO-E takes 10 to 20
seconds per request, whatever its length, so all days of a period that are not cached are retrieved in a
single request. `-pr` cannot be combined with `-ap`.

### Measurements not published (yet)

Elia publishes forecasts before measurements: for the rest of today, and for days 
in the future (PV about 10 days ahead, wind about 6 days ahead), only forecasts
are available. Measurements that have not been published are reported as `nan`
in the CSV output (`-sd` can be a future date; with `-ap` such a day fails, as
there is no production data). Elia's history also has measurements that were
never published (e.g. PV at 23:45 on 2024-10-15). A missing PV measurement of a
quarter hour at night that has ended is reported as 0, as PV panels
produce nothing then; night is taken as starting an hour after sunset and ending
an hour before sunrise in Belgium. Other missing measurements are reported as `nan`.
A day with such measurements is cached only once it is more than 7 days old: by
then, a missing measurement is a permanent gap.

### Gaps in production data

Elia's production data (`-ap`) occasionally misses some quarters of an hour for
all fuel types. Such samples are reported with `nan` in the production columns of
the CSV output; pgfplots skips them when using e.g. `unbounded coords=jump`. The
web application shows them as gaps in the production chart.

## Web application (Apache ECharts)

The `web` subproject is a Play application that shows the same data as
interactive charts:
PV, wind and PV + wind (measured vs forecast), load factors and the production
mix per fuel type.

Start it as described in [Running the `eliaods` Web application](#running-the-eliaods-web-application) and
browse to <http://localhost:9000>. The period (from/to, at most 31 days) and
production toggle are kept in the URL (e.g. `/?date=2026-11-24&end=2026-11-30&production=true&prices=true`), so a view can be bookmarked.

![The top of the page for 9 to 16 December 2025: the period controls, the status line, the summary tiles and the photovoltaic and wind charts](docs/images/overview.png)

Under the title are the period controls: the dates, ‹ and › to move the period by its own length, -1M/+1M and
-1Y/+1Y to move it by a month or a year, and -3d/+4d for the days around today. The status line names the
period and its number of samples. The tiles sum up the period: energy per source with its peak and forecast,
total production, battery storage and the average day-ahead price.

### Charts

The charts of a period can be zoomed (slider, or scroll in a chart), all together. Hovering a chart shows the
time line, with its values, in all of them:

![Hovering Saturday 13 December 12:45 in the photovoltaic chart shows the time line and the values of that moment in the wind, photovoltaic + wind and load factor charts too](docs/images/linked-time.png)

With "Production by fuel type" checked, the page also shows Elia's production data: the charts "All renewables +
nuclear", "Fossil gas and oil" and "Production mix", and the total production and battery storage tiles.
Production data is only published for what has been generated, so with this option the period ends today at the
latest; uncheck it to see forecasts (see below). The production mix stacks the generated power by fuel type.
Storage only shows discharging (Elia does not publish charging); battery storage is hatched to set it apart from
pumped hydro storage:

![The production mix of 9 to 16 December 2025, stacked by fuel type](docs/images/production-mix.png)

Once the options have scrolled out of view, a compact bar at the top keeps the period at hand: move it with ‹
and ›, or go back up with "Options ↑":

![The compact bar at the top of the window, above the charts: the period, the buttons to move it and "Options ↑"](docs/images/sticky-bar.png)

### Forecasts

Without production data, the page can also show days after today (forecasts only), up to 7 days ahead. The
-3d/+4d view, from three days ago to four days ahead, shows the measured output up to now followed by the
forecasts. A day that cannot be retrieved, or has no forecast yet, is skipped with a warning and shown as a gap.

![The -3d/+4d view on 12 December 2026: photovoltaic and wind measured up to that day, forecasts for the four days after](docs/images/forecast.png)

### Day-ahead prices

Day-ahead prices are shown when the server has an ENTSO-E API key (see [docs/web-app.md](docs/web-app.md#day-ahead-prices)).
They appear in their own chart (a step line: each price holds for its hour or quarter of an hour), a tile with the
average (weighted by duration), minimum and maximum, and a column in the data table. ENTSO-E is slow, so the prices
are shown when they arrive, after the other charts. Days without prices (e.g. after tomorrow) are named in the
status line.

### Daily price statistics: focusing on a day

A chart of daily price statistics shows per day the range, the 20th to 80th percentile and the median price.
Clicking a day there focuses all time charts on that day (the period's data stays loaded); click it again, press
Esc or use "Show whole period" to see the whole period again.

A week of day-ahead prices, next to their daily statistics:

![The day-ahead price of 9 to 16 December 2025 and its daily statistics, with the hint to click a day](docs/images/zoom-period.png)

After clicking Saturday: the price chart, like all time charts, shows that day; the statistics keep the whole week,
with the day highlighted:

![The day-ahead price chart focused on Saturday 13 December 2025, the day highlighted in the daily statistics](docs/images/zoom-day.png)

### More about the web application

Configuration (parallel retrieval, period length, forecast days, the ENTSO-E key),
the JSON API, running it in production and making these screenshots again:
[docs/web-app.md](docs/web-app.md).

## Cache

Data of days that ended at least a day ago (Belgian time) and are complete (a PV and wind sample for every quarter
of an hour) is cached, so retrieving such a day again is instantaneous. Elia publishes data with a delay of up to
several hours, so today's and yesterday's data are always retrieved from Elia. The command line tool and the web application share the cache,
which is stored in the platform's cache directory:

| Platform | Directory                                 |
|----------|-------------------------------------------|
| Linux    | `$XDG_CACHE_HOME/eliaods` or `~/.cache/eliaods` |
| macOS    | `~/Library/Caches/org.eloots.eliaods`     |
| Windows  | `%LOCALAPPDATA%\eloots\eliaods\cache`      |

The directory follows each platform's conventions (via the [directories](https://github.com/dirs-dev/directories-jvm)
library), from the application's identifier: qualifier `org`, organisation `eloots` and application `eliaods`, as
in the package name `org.eloots.eliaods` (see `EliaCache.platformDirectory`). It is the same for every user; only
the home directory (`~`, `%LOCALAPPDATA%`) differs.

Each day is a JSON file in `v2/<region>/<yyyy-MM-dd>.json`. Day-ahead prices are cached separately, in
`prices-v1/BE/<yyyy-MM-dd>.json`, as soon as a day is complete (published prices do not change), so also
tomorrow's.
Elia may revise published data; to retrieve a day again and update the cache, use `-rc` on the command line
or add `refresh=true` to the web API request. Deleting the directory clears the cache.
