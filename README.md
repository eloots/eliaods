## sbt project compiled with Scala 3

### Usage

This is a normal sbt project. You can compile code with `sbt compile`, run it with `sbt run`, and `sbt console` will start a Scala 3 REPL.

For more information on the sbt-dotty plugin, see the
[scala3-example-project](https://github.com/scala/scala3-example-project/blob/main/README.md).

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
