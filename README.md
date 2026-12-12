## Accessing electricity production statistics & pricing data

### Usage

The `eliaods` CLI application allows one to

- Retrieve Wind, Photovoltaic energy production data from Elia's Opendata datasets.
- Retrieve production data for other electricity generation data (Nuclear, Battery Storage, Hydro, ...) from Elia's Opendata datasets.
- Retrieve EPEX/SPOT electricity pricing data from the ENTSO-E website.

After retrieval of the data for a given time period, the retrieved data is cached on disk for periods during which the data is static. Subsequent queries for which the data is cached will be fast as no online retrieval is required.

The repo also contains a web application that allows easy querying and presentation of the relevant production and pricing information in various charts.

`eliaods --help` lists the options; `eliaods -v` prints the version, which comes from the release's git tag.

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

`-pr` needs an ENTSO-E API key (security token, requested from your ENTSO-E account): set the environment
variable `ENTSOE_API_KEY`, preferably from a file only you can read, e.g. in `~/.zshrc`:

```
[ -f ~/.config/entsoe/env ] && source ~/.config/entsoe/env
```

where `~/.config/entsoe/env` (`chmod 600`) contains `export ENTSOE_API_KEY=...`. `-ak` passes a key on the
command line instead, but it then ends up in the shell history.

Prices for tomorrow are published around 14:00; the period can end tomorrow at most. ENTSO-E takes 10 to 20
seconds per request, whatever its length, so all days of a period that are not cached are retrieved in a
single request. `-pr` cannot be combined with `-ap`.

### Cache

Data of days that ended at least a day ago (Belgian time) and are complete (a PV and wind sample for every quarter
of an hour) is cached, so retrieving such a day again is instantaneous. Elia publishes data with a delay of up to
several hours, so today's and yesterday's data are always retrieved from Elia. The command line tool and the web application share the cache,
which is stored in the platform's cache directory:

| Platform | Directory                                 |
|----------|-------------------------------------------|
| Linux    | `$XDG_CACHE_HOME/eliaods` or `~/.cache/eliaods` |
| macOS    | `~/Library/Caches/org.eloots.eliaods`     |
| Windows  | `%LOCALAPPDATA%\eloots\eliaods\cache`      |

Each day is a JSON file in `v2/<region>/<yyyy-MM-dd>.json`. Day-ahead prices are cached separately, in
`prices-v1/BE/<yyyy-MM-dd>.json`, as soon as a day is complete (published prices do not change), so also
tomorrow's.
Elia may revise published data; to retrieve a day again and update the cache, use `-rc` on the command line
or add `refresh=true` to the web API request. Deleting the directory clears the cache.

### Measurements not published (yet)

Elia publishes forecasts before measurements: for the rest of today, and for days in the future (PV about 10
days ahead, wind about 6 days ahead), only forecasts are available. Measurements that have not been published
are reported as `nan` in the CSV output (`-sd` can be a future date; with `-ap` such a day fails, as there is
no production data). Elia's history also has measurements that were never published (e.g. PV at 23:45 on
2024-10-15). A missing PV measurement of a quarter hour at night that has ended is reported as 0, as PV panels
produce nothing then; night is taken as starting an hour after sunset and ending an hour before sunrise in
Belgium. Other missing measurements are reported as `nan`. A day with such measurements is cached only once it is
more than 7 days old: by then, a missing measurement is a permanent gap.

### Gaps in production data

Elia's production data (`-ap`) occasionally misses some quarters of an hour for all fuel types. Such samples are
reported with `nan` in the production columns of the CSV output; pgfplots skips them when using e.g.
`unbounded coords=jump`. The web application shows them as gaps in the production chart.

### Web application (Apache ECharts)

The `web` subproject is a Play application that shows the same data as interactive charts:
PV, wind and PV + wind (measured vs forecast), load factors and the production mix per fuel type.

```
sbt web/run
```

and browse to <http://localhost:9000>. The period (from/to, at most 31 days) and production toggle are kept
in the URL (e.g. `/?date=2026-11-24&end=2026-11-30&production=true&prices=true`), so a view can be bookmarked.

The page retrieves a period day by day; a day that cannot be retrieved is skipped with a warning and shown as
a gap. The number of days retrieved in parallel and the maximum period length are set in
`web/conf/application.conf` (`eliaods.parallelism`, default 4, or the environment variable
`ELIAODS_PARALLELISM`; `eliaods.max-period-days`, default 31). Keep `elia-dispatcher`'s pool size at least
`eliaods.parallelism`.

Without production data, the page can also show days in the future (forecasts only), up to
`eliaods.forecast-days` (default 7) days after today. A day for which Elia has no wind forecast yet is
skipped with a warning.

Day-ahead prices are shown when the server has an ENTSO-E API key: start it with the environment variable
`ENTSOE_API_KEY` set (configuration key `eliaods.entsoe-api-key`; never put the key in the file). They
appear in their own chart (a step line: each price holds for its hour or quarter of an hour), a tile with the
average (weighted by duration), minimum and maximum, and a column in the data table. The prices of a period are
retrieved in one request, alongside the Elia data, and shown when they arrive; ENTSO-E requests run on their own
thread pool (`entsoe-dispatcher`), so they never hold up the Elia requests. Days without prices (e.g. after
tomorrow) are named in the status line.

A chart of daily price statistics shows per day the range, the 20th to 80th percentile and the median price.
Clicking a day there focuses all time charts on that day (the period's data stays loaded); click it again, press
Esc or use "Show whole period" to see the whole period again.

The data is also available as JSON: `GET /api/day?date=yyyy-MM-dd&production=true|false` and
`GET /api/prices?start=yyyy-MM-dd&end=yyyy-MM-dd`.

For production use: `sbt web/stage`, then run `web/target/universal/stage/bin/eliaods-web` with the
environment variable `APPLICATION_SECRET` set (at least 32 bytes, e.g. `openssl rand -base64 48`).
