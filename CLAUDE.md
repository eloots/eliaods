# CLAUDE.md

Guidance for Claude Code when working in this repository.

## Project

`eliaods` retrieves Belgian electricity data: PV, wind and production by fuel type from
Elia Open Data, and day-ahead prices for the Belgian bidding zone from the ENTSO-E
Transparency Platform. It has two parts:

- **CLI** (root project, `src/main/scala/org/eloots/eliaods`): Scala 3, built as a GraalVM
  native image; prints CSV. Options are defined with case-app in `Main.scala`.
- **Web application** (`web/`): Play 3 with Apache ECharts. Server side in `web/app`
  (controllers, dedicated execution contexts for Elia and ENTSO-E), charts in
  `web/public/javascripts/charts.js`, styles in `web/public/stylesheets/charts.css`, page
  in `web/app/views/index.scala.html`.

Both share the on-disk cache (`EliaCache`, `PriceCache`); see the Cache section of the
README.

## Commands

```bash
sbt test                       # munit tests of the CLI and library (src/test/scala)
sbt web/test                   # munit tests of the web app (web/test)
sbt nativeImage                # CLI native binary in target/native-image/eliaods
sbt web/run                    # web app in dev mode on localhost:9000
sbt web/stage                  # staged web app in web/target/universal/stage
sbt "scalafmtCheckAll ; web/scalafmtCheckAll ; scalafmtSbtCheck"   # as in CI
sbt "headerCheckAll ; web/headerCheckAll"                          # license headers, as in CI
```

The compiler runs with `-Wunused:all`: keep the build free of unused warnings.

sbt formats the Scala sources on compile (`scalafmtOnCompile`, off on CI, where the check
above catches unformatted code). `*.sbt` files are not covered: format them with
`sbt scalafmtSbt`.

## License

The project is licensed under Apache 2.0 (`LICENSE`, `NOTICE`). Every Scala, sbt,
JavaScript and CSS file starts with the license header of `project/LicenseHeader.scala`,
followed by an empty line. CI fails without it. sbt-header adds it to new Scala,
JavaScript and CSS files:

```bash
sbt "headerCreateAll ; web/headerCreateAll"
```

The plugin does not cover `*.sbt` files and `project/*.scala`: copy the header into them
by hand. Keep `LICENSE` the verbatim Apache 2.0 text: the copyright line belongs in
`NOTICE` and the headers.

## ENTSO-E API key: never expose it

The key is needed only for prices (`-pr`, the web app's price charts). It lives in
`~/.config/entsoe/env` and is exported as `ENTSOE_API_KEY`.

- Never print the key, or put it in the conversation, logs, error messages, files, commits
  or command lines.
- A shell started before the key file existed does not have it: run
  `source ~/.config/entsoe/env` in the same command that needs it.
- To check it, report only whether it is set and its length.
- Before committing, check that the diff does not contain the key.

## Git and releases

- Work on a branch off `main`; the owner pushes and deletes remote branches. Don't push.
  Merge or fast-forward a branch into `main` only when the owner asks for it explicitly.
  `.claude/settings.json` enforces this: `git push` is denied; `git merge`, `git pull`,
  `git branch -f` and `git update-ref` ask the owner for confirmation, and in auto mode a
  `soft_deny` rule blocks moving `main` without that explicit request.
- One topic, one commit: when the work on a topic (e.g. a documentation change and its
  translation) ends up as several commits on its branch, squash them into a single commit,
  with a message covering all of it, before `main` is fast-forwarded. Only squash commits
  that have not been pushed.
- CI: `validate.yml` (formatting, tests, web compile) on pull requests and pushes to
  `main`; `release.yml` on any tag, which first calls `validate.yml` and stops when it
  fails. A tag `vX.Y.Z` (or `vX.Y.Z-rcN`) builds the native binaries for macOS, Linux and
  Windows and `eliaods-web-<version>.zip`.
- The version comes from the git tag (sbt-dynver, separator `-`) and is exposed through
  sbt-buildinfo (`eliaods -v`). Without local tags the version shows 0.0.0:
  `git fetch --tags`.

## Documentation

- Markdown lines are at most 90 characters. Wrap paragraphs and list items when writing or
  editing, and rewrap content the owner edited when it exceeds the limit. Exceptions: code
  blocks, tables, headings, and lines that cannot be broken (a long URL or image link).
- `README.md` (English) and `README.nl.md` (Dutch); web app details in `docs/web-app.md`
  and `docs/web-app.nl.md`.
- Change the English documents first. The Dutch ones are translated afterwards, on
  request, so the changes can be reviewed as a diff.
- Dutch style: use "je", not "u". Keep "load factors", "command line tool", "command line"
  and "request(s)" in English. UI labels, commands, `--help` output and screenshots stay
  English.
- Dutch headings give Dutch anchors: after changing headings, check every `#anchor` link
  in all four files.
- Screenshots in `docs/images` are made with `docs/screenshots.py` (headless Chrome,
  standard-library Python):
  `python3 docs/screenshots.py http://localhost:9000 docs/images`, with the web app
  running with prices.
- Project summary: `docs/project-summary.tex` (LaTeX) and its PDF,
  `docs/project-summary.pdf`. When the owner declares a branch ready to be squashed and
  merged (or fast-forwarded) into `main`, update the summary before squashing:
  - Add the branch's work under a dated section, in the order of the work: features and
    important changes only, no details. Update "In numbers" (commits, releases) too.
  - Whenever the summary changes, set the "Last updated" date on its title page
    (`\date{…}`) to the day of the change.
  - Rebuild the PDF from `docs` with LuaLaTeX (system fonts, through fontspec):
    `latexmk -lualatex -output-directory=<scratchpad> project-summary.tex`, move the PDF
    into `docs`, and check the pages by eye. Keep LaTeX's auxiliary files out of the repo.
  - Both files go into the branch's single squashed commit.

## Web app notes

- All time charts are in the ECharts group `"time"` and connected, so hovering one shows
  the time line in all of them. Connected charts need matching data indices, which is why
  hourly prices are expanded to quarter-hour points in `renderPrices`.
- The sources load separately: PV and wind (`/api/day`), then production
  (`/api/production`, 12 Elia requests per day) together with cross-border flows
  (`/api/cross-border`), sharing `PARALLELISM` requests, and prices (`/api/prices`). All
  are placed on one quarter-hour grid of the period (`emptyPayload` in `charts.js`), so
  the data indices of all time charts match. The data availability timeline and its
  compact copy in the sticky bar are time charts too.
- The daily price statistics and daily cross-border exchange charts are not in that group.
  Clicking a day in either focuses all time charts on that day; Esc or "Show whole period"
  restores the period.
- To try changes against a running server without disturbing a dev server on 9000, run the
  staged app on another port, and stop it by PID afterwards (`lsof -tiTCP:<port>`).
- Background tasks are Play singletons bound eagerly in `services.TasksModule`,
  scheduled with the injected Pekko `ActorSystem` and cancelled through
  `ApplicationLifecycle`. `NearRealTimeSampler` samples Elia's near-real-time cross-border
  flows and PV and wind data every 15 minutes into the cache (`CrossBorder.sample`,
  `PVWindSamples.sample`); `LiveData` retrieves the days that are still changing at an
  interval into memory (`Snapshot`, `Prefetch`), and the controller answers those days from
  it, so page views make no requests to Elia or ENTSO-E for them; `CacheFiller` fills the
  cache with the recent days once a day (`Prepopulate.recentPeriod`,
  `Prepopulate.recentSources`, as `-pp` does); `LedIndicator` sends heartbeats to an LED
  strip's LED server (off by default) while `GET /health` answers; `RequestMonitor`
  measures the JSON API requests (`filters.RequestFilter`, `RequestStats`) and logs them per
  minute; `RequestLed` shows them on a second LED (off by default); see `docs/web-app.md`.
- The LED server's client, `ledclient`, comes from the rpi5LedStrip project as jars in
  `web/lib`, with the libraries it needs in `project/LedClient.scala`. To update it, run
  `sbt client/ledclientDist` there and replace both (keep the license header and run
  `sbt scalafmtSbt`). Its API key, `ELIAODS_LED_API_KEY`, is handled like the ENTSO-E key.
- `refresh=true` in the JSON API is ignored unless `eliaods.allow-refresh` is true.

## The Raspberry Pi (rpi5-1)

The web application runs on rpi5-1 (host name `eliaods`; SSH as `akkapi@rpi5-1`, which
from the Bash tool needs the sandbox off) as the systemd service `eliaods-web`, next to the
LED server of rpi5LedStrip. `pi/` holds its cloud-init files (`user-data`, `meta-data`,
`network-config`) and `pi/PI-CHANGES.md`: every change on the Pi goes into `user-data`
and gets an entry there, so the Pi can be reinstalled from `pi/` alone. Keys, ngrok's
authtoken and the password hash are never in these files. sudo on the Pi asks for a
password: leave such commands to the owner.
