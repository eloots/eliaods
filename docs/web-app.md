# Web application: configuration and technical notes

English | [Nederlands](web-app.nl.md)

What the page shows is described in the
[README](../README.md#web-application-apache-echarts); this page covers how it retrieves
its data, its configuration, its JSON API and running it in production. The configuration
is in [`web/conf/application.conf`](../web/conf/application.conf).

For an overview of what happens after **Show**, see the [request/response
diagram](request-flow.pdf): the requests from the browser to the server, how the server
answers from memory (the days that are still changing), from the cache or from Elia and
ENTSO-E, the background tasks that keep the memory up to date and fill the cache, and
the optional status and request LEDs on an LED strip.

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
takes 12 requests to Elia per day, and the cross-border flows, one request per day.
Production and cross-border flows are retrieved at the same time, sharing
`eliaods.parallelism` requests. A day that cannot be retrieved is skipped with a warning
and shown as a gap. The days whose data is still changing (yesterday, today and the days
ahead) are not retrieved from Elia for each request, but at an interval: see [Recent days:
retrieved at an interval](#recent-days-retrieved-at-an-interval). A request the browser
cancels before it gets an answer (seen in headless Chrome only) is made again, at most
twice.

Elia refreshes its near-real-time datasets every few minutes. For some 20 seconds, today
and the days after it are then missing or incomplete. Such a day is requested again every
5 seconds, for at most 30 seconds per dataset, so loading can take a little longer.

The sources start on different dates. Days before a source's first day are not requested,
and the data availability timeline shows them as not available. No period can start
before `eliaods.earliest-date`, or before the first day of all sources if that is later
(prices count only with an ENTSO-E API key).

| Setting | Default | |
|---|---|---|
| `eliaods.parallelism` | 4 | Days retrieved in parallel (1 = one day at a time); also the environment variable `ELIAODS_PARALLELISM` |
| `eliaods.max-period-days` | 31 | Maximum number of days of a period |
| `eliaods.earliest-date` | 2015-01-01 | The first day a period can start on, if a source has data by then |
| `eliaods.data-start.production` | 2020-01-01 | The first day of the production data (Elia dataset ods201) |
| `eliaods.data-start.pv-wind` | 2020-10-01 | The first day of the PV and wind data |
| `eliaods.data-start.prices` | 2015-01-05 | The first day of the day-ahead prices |
| `eliaods.data-start.cross-border` | 2015-01-01 | The first day of the cross-border flows (Elia datasets ods026 and ods160) |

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
already cached are not requested again, and tomorrow is never requested for the page: the
server retrieves tomorrow's prices itself once they are published (see [Recent
days](#recent-days-retrieved-at-an-interval)). The ENTSO-E requests run on their own
thread pool, `entsoe-dispatcher` (4 threads), so they never hold up the Elia requests.
Days up to tomorrow without prices (e.g. tomorrow before about 14:00) are named in the
status line; days after tomorrow are not, as their prices cannot have been published yet.

## JSON API

The page gets its data from four endpoints, which can also be used directly:

- `GET /api/day?date=yyyy-MM-dd`: the PV and wind data of a day, per quarter of an hour.
  Measured wind is given as a total and split into offshore and onshore; the split is null
  for days cached by a version that did not store it yet (`&refresh=true` retrieves it,
  if the server allows it: see below)
- `GET /api/production?date=yyyy-MM-dd`: the production per fuel type of a day, per
  quarter of an hour
- `GET /api/cross-border?date=yyyy-MM-dd`: the physical cross-border flows of a day, per
  quarter of an hour, in MW: one array per border (`netherlands`, `germany`,
  `luxembourg`, `france`, `unitedKingdom`) and their sum, `net`. Positive is export,
  negative import. A border without interconnection yet on the day has no array; a flow
  Elia has not published (yet) is null, and so is `net` then. A day is cached once it is
  more than 7 days old; days after today answer 404
- `GET /api/prices?start=yyyy-MM-dd&end=yyyy-MM-dd`: the day-ahead prices of a period, per
  day

A day that is still changing (see [Recent days](#recent-days-retrieved-at-an-interval))
comes from the server's memory, and its answer has `retrievedAt`: when the server
retrieved it from Elia (ISO 8601, e.g. `2026-12-30T12:48:03+01:00`).

`refresh=true` makes the server retrieve the day (or period) from Elia or ENTSO-E again
and update the cache. Anyone who can reach the server could use it to make requests to
Elia and ENTSO-E, so it is ignored unless `eliaods.allow-refresh` is true (environment
variable `ELIAODS_ALLOW_REFRESH`). Repair a cached day with the command line tool instead
(`-rc`, or `-dfg`, see [Extra CLI features](cli-extras.md)). Days that are still changing
always come from memory.

`GET /health` answers 200 with `OK` while the server handles requests; it does no work and
makes no requests. The [status LED](#status-led-on-an-led-strip) uses it.

Before the first day a period can start on (see
[Retrieving Elia data](#retrieving-elia-data)) they answer 400. After it, but before the
first day of their source, `/api/day`, `/api/production` and `/api/cross-border` answer
404, and `/api/prices` gives the reason for each day without prices.

## Sampling the near-real-time cross-border flows

Elia publishes the cross-border flows in two datasets: ods160 has today's flows in near
real time, ods026 the validated flows up to yesterday. But ods160 keeps only today's, and
the validated flows of a border can lag: those across the German border come a day later
than the others. So, once a day has ended, its flows across that border, and with them the
net export and the total consumption, would be missing for a day.

To fill that gap, the server samples ods160 every 15 minutes, as a background task
scheduled with Pekko (`services.NearRealTimeSampler`, started by `services.TasksModule`).
It adds the flows to those sampled before in the cache
(`v2/cross-border-sampled/<yyyy-MM-dd>.json`), a newer value replacing an older one. The
cross-border flows of a day are then the validated ones, complemented by the samples where
ods026 has no value yet. After midnight, ods160 keeps yesterday's flows for another 25 to
50 minutes, and the last quarter hours of the day arrive then: in the first hour of the
day, the server samples every 5 minutes, yesterday as well as today. Each run also
reconciles: it discards the samples of an earlier day once ods026 has every border of it,
or when the day is more than 7 days old. Only the validated flows are cached for good.

- The samples are not validated: they show the flows as Elia measured them in near real
  time, until the validated ones replace them.
- Days are sampled only while the server runs: a day the server was not running for keeps
  its gaps until ods026 fills them.
- The command line tool samples nothing, but uses the samples in the shared cache.

## Sampling the near-real-time PV and wind data

Elia also publishes PV and wind data in two datasets each: a near-real-time one with
today and the days ahead (PV ods210, wind ods086), and a historical one (ods209, ods031).
A few hours after midnight, Elia moves the day that ended from the first to the second,
and for a while that day is in neither: wind leaves ods086 at midnight and reaches ods031
at about 06:00, and PV leaves ods210 at about 05:15 and gets its values in ods209 some
hours later. Without samples, the charts of that day show gaps for those hours.

The same task therefore samples today's PV and wind data for the whole of Belgium, keeping
it in `v2/pv-wind-sampled/<yyyy-MM-dd>.json`. A measurement Elia has now replaces the
sampled one. For the 7 days before today, a quarter hour without a PV or wind measurement
at Elia gets the sampled one. In the first hour after midnight, yesterday is sampled as
well. Each run discards the samples of an earlier day once Elia's historical datasets have
every measurement of it, or when the day is more than 7 days old. A day complemented with
samples is not cached: the cache only holds Elia's historical data.

- The samples are near-real-time measurements: Elia's historical values can differ
  slightly (PV ods209 has upscaled measurements).
- As with the cross-border flows, only days the server ran for are sampled, and the
  command line tool uses the samples in the shared cache.

| Setting | Default | |
|---|---|---|
| `eliaods.sampling.cross-border` | true | Sample the near-real-time cross-border flows |
| `eliaods.sampling.pv-wind` | true | Sample the near-real-time PV and wind data |
| `eliaods.sampling.interval` | 15 minutes | Time between the end of a run and the start of the next |
| `eliaods.sampling.midnight-interval` | 5 minutes | The same, in the first hour after midnight |
| `eliaods.sampling.initial-delay` | 10 seconds | Time between the server's start and the first run |

The task runs on `elia-dispatcher`, takes a few requests to Elia per run and source, and
logs at `INFO` level when it starts and when it discards a day's samples (logger
`services`).

## Recent days: retrieved at an interval

The data of the days that are still changing is not cached: Elia keeps adding to it. If
the server retrieved it from Elia for each request, every visitor, and every reload of the
page, would make some 40 requests to Elia for the -3d/+4d view. Instead, the server
retrieves those days at an interval, keeps them in memory (`services.LiveData`), and
answers from memory until the next retrieval. The number of requests to Elia and ENTSO-E
then no longer depends on the number of visitors. The trade-off: the page may not show the
most recent data Elia has, by up to one interval. The status line says when the data of
the recent days was retrieved, e.g. "Recent days as retrieved from Elia: PV and wind at
12:48, production at 12:03, cross-border flows at 12:03".

| Data | Days | How often |
|---|---|---|
| PV and wind | today | the samples of the near-real-time data, every 15 minutes (see above): no requests of its own |
| PV and wind | yesterday | every 15 minutes, until it has every measurement |
| PV and wind | the forecast days | every hour |
| Production | yesterday and today | every hour (12 requests per day); yesterday until it has every quarter hour |
| Cross-border flows | today | the samples of the near-real-time flows (see above) |
| Cross-border flows | the 7 days before today | every 6 hours, until they are cached |
| Day-ahead prices | tomorrow | from 14:00 until they are published, then cached |

- Runs follow the Belgian clock, 3 minutes after each interval since midnight (00:03,
  00:18, ... for 15 minutes; 00:03, 06:03, ... for 6 hours), shortly after Elia publishes
  a quarter hour.
- Without samples (sampling off, or just after midnight), today is retrieved like
  yesterday.
- The memory is not kept across restarts. A day that is not in memory yet, after a start
  or a new forecast day after midnight, is retrieved when it is first asked for, once,
  however many ask for it at the same time. If that fails, the failure is the answer for a
  minute; then the day is retrieved again when it is asked for. A failed run keeps the
  data retrieved before.
- Tomorrow's day-ahead prices are retrieved at 14:00, and when the server starts after
  14:00 without them. Until ENTSO-E has published them, they are tried again with Pekko's
  exponential backoff (`org.apache.pekko.pattern.retry`): after 5 to 6 minutes, 10 to 12,
  then every 12.5 to 15 minutes, until midnight at the latest. Once published, they are
  cached and the page shows them. Until then, the page says that they are not published
  yet, without asking ENTSO-E.
- The command line tool is not affected: it retrieves these days from Elia every time.

In all, that is about 600 requests a day to Elia, most of them for the production data and
the forecasts, and one or a few to ENTSO-E, besides those of the sampling task and of
filling the cache.

| Setting | Default | |
|---|---|---|
| `eliaods.live-data.recent-interval` | 15 minutes | PV and wind of yesterday (and today without samples) |
| `eliaods.live-data.forecast-interval` | 1 hour | PV and wind forecasts: the days after today |
| `eliaods.live-data.production-interval` | 1 hour | Production of yesterday and today |
| `eliaods.live-data.cross-border-interval` | 6 hours | Cross-border flows of the 7 days before today |
| `eliaods.live-data.offset` | 3 minutes | Time after each interval since midnight at which a run starts |
| `eliaods.live-data.initial-delay` | 20 seconds | Time between the server's start and the first runs |
| `eliaods.live-data.retry-failure-after` | 1 minute | Time after which a day that failed is retrieved again when asked for |
| `eliaods.live-data.prices.time-of-day` | 14:00 | When tomorrow's prices are first retrieved (Belgian time) |
| `eliaods.live-data.prices.min-backoff` | 150 seconds | The first pause is twice this; each next one doubles |
| `eliaods.live-data.prices.max-backoff` | 12.5 minutes | The longest pause, before the random factor |
| `eliaods.live-data.prices.random-factor` | 0.2 | Makes each pause longer by up to this fraction (20%), also the longest: up to 15 minutes |
| `eliaods.allow-refresh` | false | Honour `refresh=true` in the JSON API; also `ELIAODS_ALLOW_REFRESH` |

The runs use `elia-dispatcher` and `entsoe-dispatcher`. They log at `INFO` level (logger
`services`):

- when the server starts, the intervals;
- per run, the days retrieved and how long that took, or that there was nothing to
  retrieve (today from the samples, yesterday complete, or a day just retrieved on
  request: a run skips a day retrieved less than half an interval before);
- once after the start, when every kind of data has been retrieved for the first time:
  how long that took and the number of days in memory per kind;
- a day retrieved on request, because it was not in memory yet;
- tomorrow's day-ahead prices: when they are retrieved, each attempt that finds them not
  published yet, and when they are retrieved or not published by midnight.

A failure to retrieve a day is logged at `WARN` level.

## Filling the cache every day

A second task keeps the cache filled with the recent days, so that they are cached before
anyone asks for them: on a server that few people visit, a day would otherwise only be
cached when someone first shows it. Once a day, and shortly after the server starts, it
does what the command line tool's `-pp` does (see [Filling the
cache](../README.md#filling-the-cache)), for the 14 days up to 2 days ago: Elia's PV, wind
and production data, the cross-border flows (cached from 8 days ago) and, with an ENTSO-E
API key, the day-ahead prices. Later days are not cached anyway. Days already cached are
skipped, so a run only makes requests for days that are not cached yet, and retries those
that were not complete in an earlier run. A day of Elia data takes about 14 requests, most
of them for its production data.

| Setting | Default | |
|---|---|---|
| `eliaods.cache-filling.enabled` | true | Fill the cache every day |
| `eliaods.cache-filling.days` | 14 | Number of days filled, up to 2 days ago |
| `eliaods.cache-filling.time-of-day` | 13:00 | Time of the daily run (Belgian time) |
| `eliaods.cache-filling.run-at-start` | true | Also run shortly after the server starts |
| `eliaods.cache-filling.initial-delay` | 2 minutes | Time between the server's start and that run |
| `eliaods.cache-filling.parallelism` | 2 | Number of days retrieved at the same time |
| `eliaods.cache-filling.pacing-interval` | 1 second | Pause after each chunk of 31 days for which data was retrieved |

The task runs on `elia-dispatcher`, and logs at `INFO` level when it starts, and per run
when the run starts, a line as `-pp` prints it, and how long the run took, with the number
of days that are not cached yet (logger `services`). To fill the cache with older days
too, run the command line tool's `-pp` once with the same cache.

## Status LED on an LED strip

The server can show on an LED of a WS2812B LED strip that it runs. The strip is driven by
the LED server of the rpi5LedStrip project (on a Raspberry Pi), which the web application
reaches over HTTP with its Scala client, `ledclient` (the jars in `web/lib`).

- **Blinking green**: the server runs and sends heartbeats, every 5 seconds.
- **Solid red**: the server stopped normally (at once), or died, hangs or lost the network
  (after 3 heartbeat intervals without one, 15 seconds), or has not started since the LED
  server did.

Before each heartbeat, the server asks its own `GET /health`, on `localhost` at its HTTP
port, and waits at most 2 seconds for the answer. Without an answer, no heartbeat is sent:
a server whose process still runs but no longer answers requests turns the LED red too.
The first heartbeat after the start therefore comes 5 seconds later, once the server
listens.

The indicator is off by default, so development runs and CI do not need the LED server:
the server sends no heartbeats unless `ELIAODS_LED_ENABLED` is true (or
`eliaods.led-indicator.enabled` in a configuration file), even with an API key set.

| Setting | Environment variable | Default | |
|---|---|---|---|
| `eliaods.led-indicator.enabled` | `ELIAODS_LED_ENABLED` | false | Send heartbeats |
| `eliaods.led-indicator.server-url` | `ELIAODS_LED_SERVER_URL` | `http://rpi5-2.local:8080` | The LED server |
| `eliaods.led-indicator.api-key` | `ELIAODS_LED_API_KEY` | none | API key of the LED server |
| `eliaods.led-indicator.led` | | `eliaodsStatus` | The LED: its index on the strip, or its name |
| `eliaods.led-indicator.heartbeat` | | 5 seconds | Interval between heartbeats |
| `eliaods.led-indicator.health-check.enabled` | | true | Ask `GET /health` before each heartbeat |
| `eliaods.led-indicator.health-check.url` | `ELIAODS_LED_HEALTH_URL` | `http://localhost:<port>/health` | When the server is not reached on `localhost` at its HTTP port |
| `eliaods.led-indicator.health-check.timeout` | | 2 seconds | Shorter than the heartbeat interval |

Set the API key in the environment only, never in a configuration file in git, and keep it
out of logs and command lines, like the ENTSO-E key. With the indicator on but no key, the
server logs a warning and runs without it.

The server logs at `INFO` level that the indicator is off, or when the heartbeats start,
and when the LED first shows that the server runs. It logs a warning when a heartbeat
fails (the LED server cannot be reached, or refuses the key), when `/health` stops
answering, or when it has not answered in the first minute after the start (check
`health-check.url`), and an `INFO` line when they work again: only changes, not every
heartbeat (logger `services`). The LED server cannot affect the web application: when it
cannot be reached, the server runs on.

To check it, watch the LED and the LED server's log while you start the server (the LED
blinks green within 5 seconds), stop it normally (red at once), and stop it with `kill -9`
(red within 15 seconds).

## Request LED and request statistics

A second LED on the strip can show the requests to the JSON API (`/api/...`: not the page,
its scripts and styles, or `/health`). One **Show** makes one request per day and source,
in a burst:

| Show | Requests | Rate over 2 seconds |
|---|---|---|
| 1 day | 4 | 2/s |
| 3 days | 10 | 5/s |
| 1 week | 22 | 11/s |
| 1 month | 94 | about 47/s |

- **Short green flashes**: at a low rate, each request flashes the LED green for 20 ms.
- **Steady green**: from 6 requests per second, flashes make little sense; the LED shows a
  steady colour instead, green while the server is not busy. A Show of up to 3 days gives
  one flash; a week, or several visitors at once, a steady colour.
- **Steady orange, steady red**: the requests keep the server busy: orange from 50 %, red
  from 80 % of its capacity. Also at a low rate, e.g. a few requests for days that are
  retrieved from Elia.

How busy the server is, is not the request rate but the number of requests in progress, on
average over the last 2 seconds: by Little's law, the rate times the average response
time. A thousand requests per second that take 1 ms each keep 1 request in progress; five
per second that take 2 seconds keep 10. The busyness is shown as a share of the capacity:
the number of requests the server handles at once (4 by default: measured on a Raspberry
Pi 5, see below). A colour holds down to its threshold less 20 %, and the LED goes back to
flashing below 4.8 requests per second, once green, so it does not flicker around a
threshold.

To check the thresholds, the server logs the requests every minute in which there were any
(logger `services`), also without the LED (one line in the log, wrapped here):

```
Requests to the JSON API in the last 1.0 min: 130 started, 129 finished; response time
average 14 ms, longest 1.9 s; at most 9 in progress; over 2 seconds at most 12.5
requests/s and busyness 2.80 (70%); average busyness 0.03 (1%) of capacity 4
```

The default capacity comes from a load test on the Raspberry Pi 5 that runs the server,
with `hey` from another computer, on a day that is cached (so the test makes no requests
to Elia), at an increasing number of requests at a time (`-c`):

```
for c in 1 2 4 6 8 12; do
  hey -z 10s -c $c "http://<server>:9000/api/day?date=2025-12-26" | grep -E 'Requests/sec|Average|95%'
done
```

| At a time | Requests/s | Average | 95 % |
|---|---|---|---|
| 1 | 352 | 2.8 ms | 3.3 ms |
| 2 | 614 | 3.3 ms | 4.2 ms |
| 4 | 863 | 4.6 ms | 7.0 ms |
| 6 | 934 | 6.4 ms | 10.1 ms |
| 8 | 965 | 8.3 ms | 13.8 ms |
| 12 | 968 | 12.4 ms | 20.1 ms |

Up to 4 at a time, the throughput keeps rising and the response times hardly grow; from 6
on, the throughput hardly rises and the requests only wait longer. With capacity 4, the
LED turns orange at 4 requests at a time and red at 6, where the server reaches its limit.
The server counts less time than `hey` measures (not the network), so its busyness is
lower than the number of requests `hey` keeps open. On another server, run the same test
and choose the capacity so that orange and red come where the throughput stops rising.

Requests that wait for Elia use hardly any processor time, but count as in progress too: a
few days retrieved from Elia at once can turn the LED orange.

Each change of what the LED shows is logged at `INFO` level (logger `services`), with the
busyness, the capacity it is a share of, the rate and the requests in progress, also when
the LED server does not answer. Flashing is "Low load" in the log:

```
Request LED Low load -> Green
Request LED Green -> Orange
Request LED Orange -> Red
Request LED Red -> Orange
Request LED Orange -> Green
Request LED Green -> Low load
```

For example (one line in the log, wrapped here):

```
Request LED Green -> Orange: busyness 2.40 (60% of eliaods.requests.capacity = 4),
25.5 requests/s over 2 seconds, 3 in progress
```

"Low load -> Green" and back come with every Show of more than 3 days, or a few visitors
at once.

The request filter only updates counters: it adds no measurable time to a request. The LED
is updated from a thread of its own: flashes that come while one is sent become one, and
in steady mode the LED server gets a request only when the colour changes. Like the status
LED, it is off by default, uses the LED server and API key of the status LED
(`server-url`, `api-key`), and cannot affect the web application. On a normal stop, the
LED turns off.

| Setting | Default | |
|---|---|---|
| `eliaods.led-indicator.requests.enabled` | false | Show the requests on an LED (`ELIAODS_LED_REQUESTS_ENABLED`) |
| `eliaods.led-indicator.requests.led` | `eliaodsRequests` | The LED: its index on the strip, or its name |
| `eliaods.led-indicator.requests.flash` | 20 milliseconds | How long a flash lasts |
| `eliaods.led-indicator.requests.flash-max-rate` | 6 | Requests per second from which the LED is steady |
| `eliaods.led-indicator.requests.orange-from` | 0.5 | Busyness, as a share of the capacity, from which it is orange |
| `eliaods.led-indicator.requests.red-from` | 0.8 | Idem, red |
| `eliaods.led-indicator.requests.hysteresis` | 0.2 | How much lower a colour or the steady mode holds (20 %) |
| `eliaods.led-indicator.requests.check-interval` | 100 milliseconds | How often the colour is checked, between requests too |
| `eliaods.requests.window` | 2 seconds | The rate and busyness are averaged over it |
| `eliaods.requests.capacity` | 4 | Requests the server handles at once |
| `eliaods.requests.statistics.enabled` | true | Log the requests every interval (`ELIAODS_REQUEST_STATISTICS`) |
| `eliaods.requests.statistics.interval` | 1 minute | |

The LED server needs the LED's name (`eliaodsRequests`), or set `led` to its index.

## Production use

```
sbt web/stage
```

then run `web/target/universal/stage/bin/eliaods-web` with the environment variable
`APPLICATION_SECRET` set (at least 32 bytes, e.g. `openssl rand -base64 48`), and
`ENTSOE_API_KEY` for prices. Each release on GitHub also has the application as a zip
(`eliaods-web-<version>.zip`), with start scripts for Unix and Windows; it runs on
Java 25.

The server logs to the console and to `logs/application.log` in the application's
directory (next to `bin` and `lib`), or in the directory given by the environment variable
`ELIAODS_LOG_DIR`. Each day gets its own file, `application.<yyyy-MM-dd>.log`; files are
kept for 30 days, at most 100 MB in all. The logging is configured in
`web/conf/logback.xml`.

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
