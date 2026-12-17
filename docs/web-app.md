# Web application: configuration and technical notes

English | [Nederlands](web-app.nl.md)

What the page shows is described in the
[README](../README.md#web-application-apache-echarts); this page covers how it retrieves
its data, its configuration, its JSON API and running it in production. The configuration
is in [`web/conf/application.conf`](../web/conf/application.conf).

## Running

```
sbt web/run
```

starts the application in development mode on <http://localhost:9000>. Start it with the
environment variable `ENTSOE_API_KEY` set to show day-ahead prices (see [Day-ahead
prices](#day-ahead-prices)).

## Retrieving Elia data

The page retrieves a period day by day, so cached days are reused (see the README's
[Cache](../README.md#cache)): first the PV and wind data, then the production data, which
takes 12 requests to Elia per day. A day that cannot be retrieved is skipped with a
warning and shown as a gap.

Elia refreshes its near-real-time datasets every few minutes. For some 20 seconds, today
and the days after it are then missing or incomplete. Such a day is requested again every
5 seconds, for at most 30 seconds per dataset, so loading can take a little longer.

The sources start on different dates. Days before a source's first day are not requested,
and the data availability timeline shows them as not available. No period can start
before `eliaods.earliest-date`, or before the first day of all sources if that is later:
without an ENTSO-E API key there are no prices, so a period starts on 1 January 2020 at
the earliest.

| Setting | Default | |
|---|---|---|
| `eliaods.parallelism` | 4 | Days retrieved in parallel (1 = one day at a time); also the environment variable `ELIAODS_PARALLELISM` |
| `eliaods.max-period-days` | 31 | Maximum number of days of a period |
| `eliaods.earliest-date` | 2015-01-05 | The first day a period can start on, if a source has data by then |
| `eliaods.data-start.production` | 2020-01-01 | The first day of the production data (Elia dataset ods201) |
| `eliaods.data-start.pv-wind` | 2020-10-01 | The first day of the PV and wind data |
| `eliaods.data-start.prices` | 2015-01-05 | The first day of the day-ahead prices |

The Elia queries use a blocking HTTP client, so they run on their own thread pool,
`elia-dispatcher`, instead of Play's default execution context. Keep its `fixed-pool-size`
(8) at least `eliaods.parallelism`, so the days of a period are retrieved in parallel.

## Forecasts

The page can show days after today (forecasts only), up to `eliaods.forecast-days`
(default 5) days ahead. Elia publishes PV forecasts about 10 days ahead and wind forecasts
about 6 days ahead: a day without a wind forecast yet is skipped with a warning.

## Day-ahead prices

The page shows day-ahead prices when the server has an ENTSO-E API key: start it with the
environment variable `ENTSOE_API_KEY` set (configuration key `eliaods.entsoe-api-key`).
Never put the key in the configuration file; the README's [Getting an ENTSO-E API
key](../README.md#getting-an-entso-e-api-key-and-making-it-available-to-the-eliaods-application)
shows how to keep it in a file only you can read. Without a key, the page shows no prices
and `/api/prices` answers 503.

ENTSO-E takes 10 to 20 seconds per request, whatever its length, so the prices of a period
are retrieved in one request, alongside the Elia data, and shown when they arrive. Days
already cached are not requested again. The ENTSO-E requests run on their own thread pool,
`entsoe-dispatcher` (4 threads), so they never hold up the Elia requests. Days without
prices (e.g. after tomorrow) are named in the status line.

## JSON API

The page gets its data from three endpoints, which can also be used directly:

- `GET /api/day?date=yyyy-MM-dd`: the PV and wind data of a day, per quarter of an hour.
  Measured wind is given as a total and split into offshore and onshore; the split is null
  for days cached by a version that did not store it yet (`&refresh=true` retrieves it)
- `GET /api/production?date=yyyy-MM-dd`: the production per fuel type of a day, per
  quarter of an hour
- `GET /api/prices?start=yyyy-MM-dd&end=yyyy-MM-dd`: the day-ahead prices of a period, per
  day

Before the first day a period can start on (see
[Retrieving Elia data](#retrieving-elia-data)) they answer 400. After it, but before the
first day of their source, `/api/day` and `/api/production` answer 404, and `/api/prices`
gives the reason for each day without prices.

## Production use

```
sbt web/stage
```

then run `web/target/universal/stage/bin/eliaods-web` with the environment variable
`APPLICATION_SECRET` set (at least 32 bytes, e.g. `openssl rand -base64 48`), and
`ENTSOE_API_KEY` for prices. Each release on GitHub also has the application as a zip
(`eliaods-web-<version>.zip`), with start scripts for Unix and Windows; it runs on
Java 25.

## Screenshots

The screenshots in the README are made with [`screenshots.py`](screenshots.py): headless
Chrome, driven through its DevTools protocol with only the Python standard library. With
the application running with prices:

```
python3 docs/screenshots.py http://localhost:9000 docs/images
```

Chrome is expected at its macOS location; set the environment variable `CHROME` to use
another one. All screenshots show 9 to 16 December 2025, except the forecast view and the
data availability timeline, which show the days around the day they are made.
