## sbt project compiled with Scala 3

### Usage

This is a normal sbt project. You can compile code with `sbt compile`, run it with `sbt run`, and `sbt console` will start a Scala 3 REPL.

For more information on the sbt-dotty plugin, see the
[scala3-example-project](https://github.com/scala/scala3-example-project/blob/main/README.md).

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

Each day is a JSON file in `v2/<region>/<yyyy-MM-dd>.json`.
Elia may revise published data; to retrieve a day again and update the cache, use `-rc` on the command line
or add `refresh=true` to the web API request. Deleting the directory clears the cache.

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

and browse to <http://localhost:9000>. The day and production toggle are kept in the URL
(e.g. `/?date=2026-12-08&production=true`), so a view can be bookmarked.

The data is also available as JSON: `GET /api/day?date=yyyy-MM-dd&production=true|false`.

For production use: `sbt web/stage`, then run `web/target/universal/stage/bin/eliaods-web` with the
environment variable `APPLICATION_SECRET` set (at least 32 bytes, e.g. `openssl rand -base64 48`).
