# Extra CLI features

English | [Nederlands](cli-extras.nl.md)

The command line tool has options that `eliaods --help` does not list, as they are not
needed for normal use. `eliaods --full-help` lists them too, marked `(hidden)`.

## Detecting and filling in gaps in the cache

```bash
$ eliaods -dfg                       # or --detect-and-fill-in-gaps
$ eliaods -dfg -sd 20261201          # only the days from 2026-12-01 on
```

Under normal circumstances, this option should not be needed. The cache only stores days
that are complete, and the web application fills it every day with the recent days (see
[Filling the cache every day](web-app.md#filling-the-cache-every-day)). The option is a
repair tool: it finds cached days with gaps, and retrieves them again to fill those gaps
where the source now has the data.

### What is a gap

The option reads every file in the cache and looks for a value that is missing:

| Cache files | A gap is a quarter hour (or price period) without |
|---|---|
| PV, wind and production (`v2/<region>/`) | the PV or wind measurement, or production data for one or more fuel types (for days cached with production) |
| Production before October 2020 (`v2/<region>/production/`) | production data for one or more fuel types |
| Cross-border flows (`v2/cross-border/`) | the flow across a border that existed on that day |
| Day-ahead prices (`prices-v1/BE/`) | a price |

A file that cannot be read counts as a gap too. A PV measurement missing at night (when
the forecast is 0) is not a gap: Elia's history lacks the measurement of 23:45 on many
days, when PV panels produce nothing anyway, and the command line tool reports it as 0.

### How a gap is filled

Each day with gaps is retrieved again, from Elia or ENTSO-E, into a scratch directory next
to the cache. The cached file is replaced only when the day retrieved again has fewer
gaps, so no data is ever lost. Otherwise it stays as it is, with the reason: the source
has no more data, or the day retrieved again is not complete yet. The file is replaced
atomically, so the web application can keep running meanwhile.

`-sd` and `-ed` limit the days scanned; `-sd` alone scans from that day on. `-par` sets
how many days are retrieved from Elia at the same time. Gaps in prices are only filled
with an ENTSO-E API key (`ENTSOE_API_KEY` or `-ak`); without one, they are reported only.

Each gap found and what was done about it are written to stdout, followed by a summary:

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

On the days daylight saving time starts or ends, times have their UTC offset: in the
example, the missing hour is the first of the two hours from 02:00 to 03:00. The exit
status is 0, unless retrieving a day or replacing its file failed.

### When to use it

- **Once, after upgrading from a version before this option.** Those versions cached a day
  with production data as soon as its PV and wind data were complete, without checking its
  production data, which Elia publishes later. A day could thus be cached with holes in
  its production data; the web application shows them as gaps in the production charts.
  Now a day is only cached once its production data is complete too. Run the option once
  on every machine with a cache, such as the server that runs the web application.
- **When a chart shows a gap on a day in the past.** Limit the scan to that period with
  `-sd` and `-ed`. For a single day, `-rc` retrieves it again too, but replaces the cached
  file whatever it gets; `-dfg` only replaces it when that fills gaps.

It is not meant to run regularly. Elia's history has gaps that will never be filled (such
as the wind on 2021-10-31 above, or production data missing for some quarter hours): every
run finds them and retrieves those days again, for nothing. A scan of the whole cache
takes some 15 seconds; it is the days with gaps that cost requests.
