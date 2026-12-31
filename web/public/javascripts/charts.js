/** Copyright 2026 - Eric Loots - eric.loots@gmail.com
  *
  * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
  * the License. You may obtain a copy of the License at
  *
  * http://www.apache.org/licenses/LICENSE-2.0
  *
  * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
  * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  *
  * See the License for the specific language governing permissions and limitations under the License.
  */

/* Renders one day, or a period of days, of Elia open data and ENTSO-E day-ahead prices with Apache ECharts.
 * PV and wind data comes from /api/day and production data from /api/production (see ChartsController), one request
 * per day, so the server's per-day cache is reused; prices come from /api/prices, one request per period. The sources
 * start on different dates: each one is shown where it has data, and the data availability timeline shows which.
 * Colours come from CSS custom properties in charts.css. */
(() => {
  "use strict";

  const $ = (id) => document.getElementById(id);
  const cssVar = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
  // A faded shade: the given share of a colour on a background, both as #rrggbb
  const blend = (color, background, share) => {
    const channel = (hex, i) => parseInt(hex.slice(1 + 2 * i, 3 + 2 * i), 16);
    const mixed = [0, 1, 2].map((i) => Math.round(channel(color, i) * share + channel(background, i) * (1 - share)));
    return `rgb(${mixed.join(", ")})`;
  };
  // A fill of the given colour with diagonal stripes of the surface colour, as an ECharts pattern
  const hatch = (color, stripe) => {
    const size = 8;
    const canvas = document.createElement("canvas");
    canvas.width = canvas.height = size;
    const ctx = canvas.getContext("2d");
    ctx.fillStyle = color;
    ctx.fillRect(0, 0, size, size);
    ctx.strokeStyle = stripe;
    ctx.lineWidth = 2;
    // the corner segments continue the stripe across neighbouring tiles
    for (const offset of [-size, 0, size]) {
      ctx.beginPath();
      ctx.moveTo(offset, size);
      ctx.lineTo(offset + size, 0);
      ctx.stroke();
    }
    return { image: canvas, repeat: "repeat" };
  };

  // Colour follows the entity: PV is always series-1, wind series-2, PV + wind the primary ink.
  // The production stack (bottom to top) and its colour assignment were validated for
  // colour-vision-deficiency separation of adjacent fills in light and dark mode.
  // Wind and solar are at the bottom: they continue where there is no production data (see mixContinuation).
  // Nuclear next to "Other" is just below the target for that separation: the edge between the fills sets them apart.
  const PRODUCTION_GROUPS = [
    { name: "Wind offshore",    color: "--series-3", fields: ["windOffshore"] },
    { name: "Wind onshore",     color: "--series-2", fields: ["windOnshore"] },
    { name: "Solar",            color: "--series-1", fields: ["solar"] },
    { name: "Nuclear",          color: "--series-4", fields: ["nuclear"] },
    { name: "Other (incl. run-of-river hydro)", color: "--series-8", fields: ["other", "hydroRunOfRiver"] },
    { name: "Biomass & waste",  color: "--series-7", fields: ["biomass", "waste"] },
    { name: "Fossil (gas, oil)", color: "--series-5", fields: ["fossilGas", "fossilOil"] },
    // Both kinds of storage share the storage colour (the palette has 8 validated hues); batteries are hatched
    { name: "Pumped hydro storage", color: "--series-6", fields: ["hydroPumpedStorage"] },
    { name: "Battery storage", color: "--series-6", fields: ["energyStorage"], hatched: true },
  ];
  const ALL_PRODUCTION_FIELDS = PRODUCTION_GROUPS.flatMap((g) => g.fields);
  const FOSSIL_FIELDS = ["fossilGas", "fossilOil"];
  const OTHER_THAN_PV_WIND_FIELDS = ALL_PRODUCTION_FIELDS.filter((f) => !["solar", "windOffshore", "windOnshore"].includes(f));
  // The series of /api/day (for PV and for wind) and of /api/production
  const PV_WIND_KEYS = ["measured", "forecast", "capacity", "loadFactor"];
  const WIND_KEYS = [...PV_WIND_KEYS, "measuredOffshore", "measuredOnshore"];
  const PRODUCTION_KEYS = [...ALL_PRODUCTION_FIELDS, "allRenewables", "allRenewablesAndNuclear"];

  // From conf/application.conf, via the page (see index.scala.html)
  const PARALLELISM = Math.max(1, Number(document.body.dataset.parallelism) || 4);
  const MAX_PERIOD_DAYS = Math.max(1, Number(document.body.dataset.maxPeriodDays) || 31);
  const FORECAST_DAYS = Math.max(0, Number(document.body.dataset.forecastDays) || 0);
  // Day-ahead prices are available when the server has an ENTSO-E API key
  const PRICES_ENABLED = document.body.dataset.pricesEnabled === "true";
  // Nothing can be shown before the earliest date; each source starts on its own date (yyyy-MM-dd)
  const EARLIEST_DATE = document.body.dataset.earliestDate || "2020-01-01";
  const PV_WIND_START = document.body.dataset.pvWindStart || EARLIEST_DATE;
  const PRODUCTION_START = document.body.dataset.productionStart || EARLIEST_DATE;
  const CROSS_BORDER_START = document.body.dataset.crossBorderStart || EARLIEST_DATE;
  /** The borders of the cross-border flows (see CrossBorderJson), and their net sum: positive is export */
  const CROSS_BORDER_KEYS = ["netherlands", "germany", "luxembourg", "france", "unitedKingdom", "net"];
  /** The borders in the order of the cross-border chart, with their colour (the categorical slots in order, which are
   *  validated for adjacent bars) and the first day of their interconnection (as in CrossBorder.Border) */
  const BORDERS = [
    { key: "netherlands", name: "Netherlands", color: "--series-1", first: "2015-01-01" },
    { key: "germany", name: "Germany", color: "--series-2", first: "2020-09-21" },
    { key: "luxembourg", name: "Luxembourg", color: "--series-3", first: "2017-10-01" },
    { key: "france", name: "France", color: "--series-4", first: "2015-01-01" },
    { key: "unitedKingdom", name: "United Kingdom", color: "--series-5", first: "2018-12-01" },
  ];

  // The Elia data has a sample per quarter hour; prices are per hour (up to 29 September 2025) or quarter hour
  const QUARTER_HOUR_MS = 15 * 60_000;

  const charts = {};
  // The data of the period shown, on a grid of the period's quarter hours (see emptyPayload)
  let payload = null;
  let multiDay = false; // the payload spans more than one day
  // Zooming the time charts of a period: the day picked in the daily price statistics ("YYYY-MM-DD"), or null; zoomed
  // also covers zooming by hand (slider, scrolling)
  let zoomedDay = null;
  let zoomed = false;
  // Day-ahead prices of the period shown: { start, end, loading, error, days: [{ date, resolutionMinutes, starts, prices } | { date, error }] }
  let prices = null;
  // Each load gets a number: results of an earlier load that arrive late are ignored
  let loadId = 0;
  // The load whose Elia data is shown; production data and prices that arrive earlier wait for it
  let renderedId = 0;

  // ---------- formatting ----------
  const nf0 = new Intl.NumberFormat(undefined, { maximumFractionDigits: 0 });
  const nf1 = new Intl.NumberFormat(undefined, { minimumFractionDigits: 1, maximumFractionDigits: 1 });
  // With a sign, e.g. for flows: + export, − import
  const nfSigned1 = new Intl.NumberFormat(undefined, {
    minimumFractionDigits: 1,
    maximumFractionDigits: 1,
    signDisplay: "exceptZero",
  });
  const fmtMW = (v) => (v == null ? "–" : `${nf0.format(v)} MW`);
  const fmtPct = (v) => (v == null ? "–" : `${nf1.format(v)} %`);
  const nf2 = new Intl.NumberFormat(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const fmtPrice = (v) => (v == null ? "–" : `${nf2.format(v)} €/MWh`);
  const fmtTime = (ms) => new Date(ms).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const fmtDate = (ms) => new Date(ms).toLocaleDateString([], { weekday: "short", day: "numeric", month: "short" });
  // A moment in the payload: the time, preceded by the date when the payload spans several days
  const fmtWhen = (ms) => (multiDay ? `${fmtDate(ms)} ${fmtTime(ms)}` : fmtTime(ms));
  const fmtLongDate = (iso) =>
    new Date(`${iso}T00:00:00`).toLocaleDateString(undefined, { weekday: "long", year: "numeric", month: "long", day: "numeric" });
  const isoDay = (d) => d.toISOString().slice(0, 10);

  // null when none of the fields has a value: a gap in Elia's production data, drawn as a gap
  const sumFields = (prod, fields, i) => {
    const values = fields.map((f) => prod[f][i]).filter((v) => v != null);
    return values.length ? values.reduce((acc, v) => acc + v, 0) : null;
  };
  const add = (a, b) => a.map((v, i) => (v == null || b[i] == null ? null : v + b[i]));

  // ---------- chart building blocks ----------
  function theme() {
    return {
      surface: cssVar("--surface-1"),
      text: cssVar("--text-primary"),
      muted: cssVar("--text-secondary"),
      grid: cssVar("--gridline"),
      baseline: cssVar("--baseline"),
    };
  }

  function tooltip(t, valueFormatter) {
    return {
      trigger: "axis",
      axisPointer: { type: "line", lineStyle: { color: t.baseline, width: 1 } },
      backgroundColor: t.surface,
      borderColor: t.grid,
      textStyle: { color: t.text, fontSize: 12 },
      formatter: (params) => {
        if (!params.length) return "";
        const rows = params
          .map((p) => `<div style="display:flex;gap:12px;justify-content:space-between">
              <span>${p.marker}${p.seriesName}</span>
              <b style="font-variant-numeric:tabular-nums">${valueFormatter(p.value[1], p)}</b></div>`)
          .join("");
        return `<div style="color:${t.muted};margin-bottom:4px">${fmtWhen(params[0].value[0])}</div>${rows}`;
      },
    };
  }

  /** The common option of the charts. yName titles the value axis with its quantity and unit, e.g. "Power (MW)". */
  function baseOption(t, { yFormatter, valueFormatter, yName, legend = true }) {
    return {
      animationDuration: 300,
      textStyle: { fontFamily: FONT_FAMILY },
      grid: { left: 8, right: 16, top: legend ? 36 : 12, bottom: multiDay ? 40 : 8,
        // The plot area leaves room for the axis labels and the axis title (ECharts 6; containLabel covers only labels)
        outerBoundsMode: "same",
        outerBoundsContain: "all",
      },
      legend: legend
        ? // A line series draws its own legend icon: a stretch of its line (dashed for a dashed series) with a symbol
          // on top. The transparent item style hides that symbol, so the icon shows just the line style.
          { top: 0, left: 0, itemWidth: 24, itemHeight: 8, itemStyle: { opacity: 0 }, textStyle: { color: t.muted } }
        : undefined,
      tooltip: tooltip(t, valueFormatter),
      xAxis: {
        type: "time",
        axisLine: { lineStyle: { color: t.baseline } },
        axisTick: { show: false },
        axisLabel: {
          color: t.muted,
          hideOverlap: true,
          // A period shows the date at the start of each day
          formatter: multiDay ? { day: "{d} {MMM}", hour: "{HH}:{mm}", minute: "{HH}:{mm}" } : "{HH}:{mm}",
        },
        splitLine: { show: false },
      },
      // A period can be zoomed: drag the slider or scroll in the chart; all charts zoom together
      dataZoom: multiDay
        ? [
            { type: "inside" },
            {
              type: "slider",
              height: 18,
              bottom: 4,
              borderColor: t.grid,
              textStyle: { color: t.muted },
              labelFormatter: (ms) => fmtDate(ms),
              brushSelect: false,
            },
          ]
        : [],
      yAxis: {
        type: "value",
        // The title runs along the axis, rotated, so it takes little width
        name: yName,
        nameLocation: "middle",
        nameRotate: 90,
        nameGap: 12,
        nameTextStyle: { color: t.muted },
        axisLabel: { color: t.muted, formatter: yFormatter },
        splitLine: { lineStyle: { color: t.grid } },
      },
    };
  }

  const points = (timestamps, values) => timestamps.map((ts, i) => [ts, values[i]]);

  function line(name, data, color, { dashed = false } = {}) {
    return {
      name,
      type: "line",
      data,
      showSymbol: false,
      symbolSize: 8,
      connectNulls: false,
      lineStyle: { width: 2, color, type: dashed ? [6, 4] : "solid" },
      itemStyle: { color },
      emphasis: { focus: "series" },
    };
  }

  function chart(id) {
    if (!charts[id]) {
      charts[id] = echarts.init($(id), null, { renderer: "canvas" });
      if (id === "chart-price-stats") initDayClick(charts[id], () => statsDays);
      else if (id === "chart-cross-border") initDayClick(charts[id], () => crossBorderDays);
      else charts[id].on("datazoom", onDataZoom);
    }
    // The time charts are connected: hovering one shows the time line in all of them, and for a period zooming one
    // zooms all of them (the daily price statistics leave the group: see renderPriceStats)
    charts[id].group = "time";
    return charts[id];
  }

  // ---------- rendering ----------
  /** The period has PV or wind data (measured or forecast) */
  const hasPvWind = () =>
    [payload.pv.measured, payload.pv.forecast, payload.wind.measured, payload.wind.forecast].some((a) => a.some((v) => v != null));
  /** The period has production data */
  const hasProduction = () => PRODUCTION_KEYS.some((k) => payload.production[k].some((v) => v != null));

  const WIND_FIELDS = ["windOffshore", "windOnshore"];
  const CONTINUED = "continued-";
  // The series that go with the production mix: the day-ahead price in a panel under it, and production − net export on it
  const PRICE_ID = "price";
  const USED_ID = "used";
  const MIX_EXTRAS = [PRICE_ID, USED_ID];
  const USED_NAME = "Production − net export (total consumption)";
  // Legend icons of a solid and a dashed line
  const SOLID_ICON = "path://M0,4 L24,4 L24,6 L0,6 Z";
  const DASHED_ICON = "path://M0,4 L5,4 L5,5 L0,5 Z M8,4 L13,4 L13,5 L8,5 Z M16,4 L21,4 L21,5 L16,5 Z";
  // The production mix with its panels: the height of the mix (as without panels), of a panel and above a panel, and
  // the fixed room left of the plot areas for the axis labels and titles
  const MIX_HEIGHT = 420;
  const LEGEND_ROW = 24; // the height of a row of a legend (ECharts' default item gap of 10 included)
  const FONT_FAMILY = "system-ui, -apple-system, 'Segoe UI', sans-serif";
  const PANEL_HEIGHT = 220;
  const PANEL_GAP = 28;
  const MIX_LEFT = 72;
  const MIX_NAME_GAP = 52; // the start of the ids of the series that continue the production mix

  /** Measured wind and solar power for the quarter hours without production data, which Elia publishes hours later than
   * its PV and wind measurements: { shown: [boolean], any, offshore, onshore, windTotal, solar }. The production values
   * next to such a stretch are included, so that the areas join up; shown is false for them. windTotal is for the
   * quarter hours of which only the total is known (days cached before offshore and onshore wind were told apart). */
  function mixContinuation() {
    const { pv, wind, production } = payload;
    const published = payload.grid.map((_, i) => PRODUCTION_KEYS.some((k) => production[k][i] != null));
    // Only where all bands have a value: a missing one would make those above it drop. Offshore and onshore wind are
    // either both known or both unknown.
    const shown = published.map(
      (p, i) =>
        !payload.productionLoading &&
        !p &&
        pv.measured[i] != null &&
        wind.measured[i] != null &&
        (wind.measuredOffshore[i] == null) === (wind.measuredOnshore[i] == null)
    );
    const onlyTotal = shown.map((s, i) => s && wind.measuredOffshore[i] == null);
    // The values where the band applies, and the production next to it
    const band = (applies, measured, fields) =>
      applies.map((a, i) =>
        a ? measured[i] : published[i] && (applies[i - 1] || applies[i + 1]) ? sumFields(production, fields, i) : null
      );
    const split = shown.map((s, i) => s && !onlyTotal[i]);
    return {
      shown,
      any: shown.includes(true),
      offshore: band(split, wind.measuredOffshore, ["windOffshore"]),
      onshore: band(split, wind.measuredOnshore, ["windOnshore"]),
      windTotal: onlyTotal.includes(true) ? band(onlyTotal, wind.measured, WIND_FIELDS) : null,
      solar: band(shown, pv.measured, ["solar"]),
    };
  }

  const showLoading = (c, t, text) => c.showLoading({ text, color: t.muted, textColor: t.muted, maskColor: "transparent" });

  function render() {
    if (!payload) return;
    const t = theme();
    const ts = payload.grid;
    const { pv, wind, production } = payload;
    const pvColor = cssVar("--series-1");
    const windColor = cssVar("--series-2");

    const mwOpts = { yFormatter: (v) => nf0.format(v), valueFormatter: fmtMW, yName: "Power (MW)" };

    renderTimeline(t);

    // A source without data in the period has no charts: the timeline shows why
    const pvWindShown = hasPvWind();
    ["card-pv", "card-wind", "card-agregate", "card-loadfactor"].forEach((id) => ($(id).hidden = !pvWindShown));
    if (pvWindShown) {
      const measuredVsForecast = (id, name, measured, forecast, color) =>
        chart(id).setOption(
          {
            ...baseOption(t, mwOpts),
            series: [
              line(`${name} measured`, points(ts, measured), color),
              line(`${name} forecast`, points(ts, forecast), t.muted, { dashed: true }),
            ],
          },
          true
        );

      measuredVsForecast("chart-pv", "PV", pv.measured, pv.forecast, pvColor);
      measuredVsForecast("chart-wind", "Wind", wind.measured, wind.forecast, windColor);
      measuredVsForecast(
        "chart-agregate",
        "PV + wind",
        add(pv.measured, wind.measured),
        add(pv.forecast, wind.forecast),
        t.text
      );

      const pct = (arr) => arr.map((v) => (v == null ? null : v * 100));
      const combinedLoadFactor = pv.measured.map((_, i) => {
        const cap = pv.capacity[i] + wind.capacity[i];
        if (pv.measured[i] == null || wind.measured[i] == null || !(cap > 0)) return null;
        return ((pv.measured[i] + wind.measured[i]) / cap) * 100;
      });
      chart("chart-loadfactor").setOption(
        {
          ...baseOption(t, { yFormatter: (v) => nf0.format(v), valueFormatter: fmtPct, yName: "Load factor (%)" }),
          series: [
            line("PV", points(ts, pct(pv.loadFactor)), pvColor),
            line("Wind", points(ts, pct(wind.loadFactor)), windColor),
            line("PV + wind", points(ts, combinedLoadFactor), t.text, { dashed: true }),
          ],
        },
        true
      );
    }

    // Production data arrives after PV and wind: its charts wait for it
    const productionCharts = ["chart-renewables-nuclear", "chart-fossil", "chart-production"];
    const productionShown = payload.productionLoading || hasProduction();
    ["card-renewables-nuclear", "card-fossil"].forEach((id) => ($(id).hidden = !productionShown));
    // The production mix also has something to show when only PV and wind were measured, e.g. early in the day
    const continuation = mixContinuation();
    $("card-production").hidden = !productionShown && !continuation.any;
    $("production-mix-continued").hidden = !continuation.any;
    if (productionShown) {
      const fossilColor = cssVar(PRODUCTION_GROUPS.find((g) => g.name.startsWith("Fossil")).color);
      // Same value as the CSV column "Production All Renewables And Nuclear"; total production gives the context
      chart("chart-renewables-nuclear").setOption(
        {
          ...baseOption(t, mwOpts),
          series: [
            line("All renewables + nuclear", points(ts, production.allRenewablesAndNuclear), t.text),
            line("Fossil (gas + oil)", points(ts, ts.map((_, i) => sumFields(production, FOSSIL_FIELDS, i))), fossilColor),
            line("Total production", points(ts, ts.map((_, i) => sumFields(production, ALL_PRODUCTION_FIELDS, i))), t.muted, {
              dashed: true,
            }),
          ],
        },
        true
      );

      // Gas and oil share the fossil colour of the production mix; the line style tells them apart
      chart("chart-fossil").setOption(
        {
          ...baseOption(t, mwOpts),
          series: [
            line("Fossil gas", points(ts, production.fossilGas), fossilColor),
            line("Fossil oil", points(ts, production.fossilOil), fossilColor, { dashed: true }),
          ],
        },
        true
      );
    }

    if (productionShown || continuation.any) {
      // Filled areas: a filled legend icon (their outline is the surface colour)
      const productionOption = baseOption(t, {
        ...mwOpts,
        valueFormatter: (v, p) => (p?.seriesId === PRICE_ID ? fmtPrice(v) : fmtMW(v)),
      });
      // Where the mix is continued, the tooltip only has wind and solar; elsewhere, only the production data. The lines
      // that go with the mix (production − net export, price) are there wherever they are known.
      const formatMix = productionOption.tooltip.formatter;
      productionOption.tooltip.formatter = (params) =>
        formatMix(
          params.filter((p) => {
            if (MIX_EXTRAS.includes(p.seriesId)) return p.value[1] != null;
            const isContinued = p.seriesId.startsWith(CONTINUED);
            return isContinued === continuation.shown[p.dataIndex] && !(isContinued && p.value[1] == null);
          })
        );
      // Tall enough icons to show the hatching of a hatched group
      const areaFill = (g) => (g.hatched ? hatch(cssVar(g.color), t.surface) : cssVar(g.color));
      productionOption.legend = {
        ...productionOption.legend,
        icon: "roundRect",
        itemWidth: 14,
        itemHeight: 10,
        itemStyle: {},
        data: PRODUCTION_GROUPS.map((g) => ({ name: g.name, itemStyle: { color: areaFill(g) } })),
      };
      // The continuation, in a faded shade. Its series have the names of the production series, so they share a legend
      // entry; a wind total has its own, in the wind colour of the other charts.
      const continued = (id, name, colorName, values) => {
        const color = blend(cssVar(colorName), t.surface, 0.45);
        return {
          id: CONTINUED + id,
          name,
          type: "line",
          stack: "continued",
          data: points(ts, values),
          showSymbol: false,
          symbolSize: 8,
          lineStyle: { width: 1, color: t.surface },
          areaStyle: { color, opacity: 1 },
          itemStyle: { color },
          emphasis: { focus: "series" },
        };
      };
      const continuedSeries = continuation.any
        ? [
            continued("offshore", "Wind offshore", "--series-3", continuation.offshore),
            continued("onshore", "Wind onshore", "--series-2", continuation.onshore),
            ...(continuation.windTotal ? [continued("wind", "Wind (total)", "--series-2", continuation.windTotal)] : []),
            continued("solar", "Solar", "--series-1", continuation.solar),
          ]
        : [];
      continuedSeries
        .filter((s) => s.name === "Wind (total)")
        .forEach((s) => productionOption.legend.data.push({ name: s.name, itemStyle: s.itemStyle }));
      // Panels under the mix, in the same chart (for now the day-ahead price). All plot areas share the time axis, the zoom
      // and the hover line; their left edges are fixed, so that they line up.
      const net = payload.crossBorder.net;
      const panels = [];
      const extraSeries = [];
      if (net.some((v) => v != null)) {
        // Production − net export (the net export as in the cross-border flows chart, negative for an import): what
        // Belgium used. Above the stack Belgium imports the difference, below its top the
        // part of the stack above the line is exported. Only where both are known.
        const used = ts.map((_, i) => {
          const produced = sumFields(production, ALL_PRODUCTION_FIELDS, i);
          return produced == null || net[i] == null ? null : produced - net[i];
        });
        if (used.some((v) => v != null)) {
          // A thin dashed line, so that the areas under it stay visible
          const usedLine = line(USED_NAME, points(ts, used), t.text, { dashed: true });
          extraSeries.push({ ...usedLine, id: USED_ID, z: 3, lineStyle: { ...usedLine.lineStyle, width: 1, type: [4, 3] } });
          productionOption.legend.data.push({ name: USED_NAME, icon: DASHED_ICON, itemStyle: { color: t.text } });
        }
      }
      const mixPrices = prices && !prices.loading ? pricesOnGrid(ts) : [];
      if (mixPrices.some((v) => v != null)) {
        panels.push({
          yName: "Price (€/MWh)",
          series: { ...line("Day-ahead price", points(ts, mixPrices), t.text), id: PRICE_ID, step: "end" },
          legend: { name: "Day-ahead price", icon: SOLID_ICON, itemStyle: { color: t.text } },
        });
      }
      const panelsHeight = panels.length * (PANEL_HEIGHT + PANEL_GAP);
      const mixCard = $("chart-production");
      // The legend may take more than one row: the plot area starts under it, and the chart grows by the extra rows
      const legendTop = LEGEND_ROW * legendRows(productionOption.legend, mixCard.clientWidth) + 12;
      const mixHeight = panels.length ? `${MIX_HEIGHT + panelsHeight + legendTop - productionOption.grid.top}px` : "";
      if (mixCard.style.height !== mixHeight) {
        mixCard.style.height = mixHeight;
        charts["chart-production"]?.resize();
      }
      if (panels.length) {
        // Without outer bounds, the bottom margin also holds the dates (which containLabel otherwise leaves room for)
        const below = productionOption.grid.bottom + (multiDay ? 16 : 24);
        const fixed = { left: MIX_LEFT, right: productionOption.grid.right, outerBoundsMode: "none" };
        // Panel k (from 1) counted from the bottom: the last panel is at the bottom, with the dates under it
        const bottomOf = (k) => below + (panels.length - k) * (PANEL_HEIGHT + PANEL_GAP);
        productionOption.grid = [
          { ...fixed, top: legendTop, bottom: below + panelsHeight },
          ...panels.map((_, k) => ({ ...fixed, height: PANEL_HEIGHT, bottom: bottomOf(k + 1) })),
        ];
        const mixXAxis = productionOption.xAxis;
        const noDates = { ...mixXAxis.axisLabel, show: false };
        productionOption.xAxis = [mixXAxis, ...panels].map((_, k) => ({
          ...mixXAxis,
          gridIndex: k,
          // The dates are under the last panel only
          axisLabel: k === panels.length ? mixXAxis.axisLabel : noDates,
        }));
        const mixYAxis = productionOption.yAxis;
        // All titles at the same distance from their axis, so that they line up
        const titled = { nameGap: MIX_NAME_GAP, nameMoveOverlap: false };
        productionOption.yAxis = [
          { ...mixYAxis, ...titled, gridIndex: 0 },
          ...panels.map((panel, k) => ({
            ...mixYAxis,
            ...titled,
            gridIndex: k + 1,
            name: panel.yName,
            splitNumber: 5,
            axisLabel: { ...mixYAxis.axisLabel, formatter: (v) => nf0.format(v) },
          })),
        ];
        panels.forEach((panel, k) => {
          extraSeries.push({ ...panel.series, xAxisIndex: k + 1, yAxisIndex: k + 1 });
          productionOption.legend.data.push(panel.legend);
        });
        // Zooming moves all time axes; hovering any panel shows the line and the tooltip in all of them
        const allAxes = productionOption.xAxis.map((_, k) => k);
        productionOption.dataZoom = productionOption.dataZoom.map((z) => ({ ...z, xAxisIndex: allAxes }));
        productionOption.axisPointer = { link: [{ xAxisIndex: "all" }] };
      }
      chart("chart-production").setOption(
        {
          ...productionOption,
          series: PRODUCTION_GROUPS.map((g) => {
            const color = cssVar(g.color);
            return {
              id: g.name,
              name: g.name,
              type: "line",
              stack: "mix",
              stackStrategy: "samesign",
              data: points(ts, ts.map((_, i) => sumFields(production, g.fields, i))),
              showSymbol: false,
              symbolSize: 8,
              // a thin surface-coloured edge separates adjacent fills
              lineStyle: { width: 1, color: t.surface },
              areaStyle: { color: areaFill(g), opacity: 1 },
              itemStyle: { color },
              emphasis: { focus: "series" },
            };
          })
            .concat(continuedSeries)
            .concat(extraSeries),
        },
        true
      );
    }
    productionCharts
      .filter((id) => !$(id).closest("figure").hidden)
      .forEach((id) =>
        payload.productionLoading ? showLoading(chart(id), t, "Loading production data…") : chart(id).hideLoading()
      );

    renderPrices(t);
    renderPriceStats(t);
    renderCrossBorderFlows(t);
    renderCrossBorder(t);

    echarts.connect("time");
    // Drawing a chart again resets its zoom: a picked day is shown again (e.g. when the prices arrive)
    if (multiDay && zoomedDay) zoomToDay(zoomedDay);
    else zoomed = false;
    showZoom();
    renderTiles(ts);
    renderTable(ts);
    Object.values(charts).forEach((c) => c.resize());
  }

  /** The prices of the period as intervals { start, end, price } (ms since the epoch), in chronological order */
  function priceIntervals() {
    if (!prices?.days) return [];
    return prices.days
      .filter((day) => day.starts)
      .flatMap((day) =>
        day.starts.map((s, i) => {
          const start = Date.parse(s);
          return { start, end: start + day.resolutionMinutes * 60_000, price: day.prices[i] };
        })
      );
  }

  /** The number of rows a legend takes in a chart of the given width: its items are laid out left to right and wrap */
  function legendRows(legend, width) {
    const ctx = (legendRows.canvas ??= document.createElement("canvas")).getContext("2d");
    ctx.font = `12px ${FONT_FAMILY}`;
    let rows = 1;
    let x = 0;
    legend.data.forEach(({ name }) => {
      const w = legend.itemWidth + 5 + ctx.measureText(name).width;
      if (x > 0 && x + w > width) {
        rows += 1;
        x = 0;
      }
      x += w + 10;
    });
    return rows;
  }

  /** The day-ahead price of each grid point (the hour or quarter hour it falls in), or null */
  function pricesOnGrid(ts) {
    const byQuarter = new Map();
    priceIntervals().forEach((iv) => {
      for (let q = iv.start; q < iv.end; q += QUARTER_HOUR_MS) byQuarter.set(q, iv.price);
    });
    return ts.map((q) => byQuarter.get(q) ?? null);
  }

  /** Each price holds from its start until the next one: a step line. The last price before a day without prices (or
   *  the end of the period) gets a closing point at the end of its interval, followed by a gap. */
  function renderPrices(t) {
    $("card-prices").hidden = !prices;
    if ($("card-prices").hidden) return;
    const c = chart("chart-prices");
    if (prices.loading) c.showLoading({ text: "Loading day-ahead prices…", color: t.muted, textColor: t.muted, maskColor: "transparent" });
    else c.hideLoading();

    const intervals = priceIntervals();
    const data = [];
    intervals.forEach((iv, i) => {
      // A point per quarter hour, also for an hourly price (the step line looks the same):
      // - hovering another chart shows the time line here too: ECharts passes the linked charts the hovered time and
      //   the index of the hovered point, and hides the line in a chart whose series has no point at that index (the
      //   Elia charts have a point per quarter hour);
      // - the tooltip names the price of the hovered quarter hour, not that of the nearest hour's start
      for (let start = iv.start; start < iv.end; start += QUARTER_HOUR_MS) {
        data.push({ value: [start, iv.price], interval: iv });
      }
      const next = intervals[i + 1];
      if (!next || next.start !== iv.end) {
        data.push({ value: [iv.end, iv.price], interval: iv });
        if (next) data.push({ value: [iv.end, null] });
      }
    });

    const option = baseOption(t, { yFormatter: (v) => nf0.format(v), valueFormatter: fmtPrice, yName: "Price (€/MWh)", legend: false });
    // The whole period, also when prices are missing for its last days
    option.xAxis.min = Date.parse(`${prices.start}T00:00:00`);
    option.xAxis.max = Date.parse(`${addDays(prices.end, 1)}T00:00:00`);
    // The tooltip names the interval the price applies to
    option.tooltip.formatter = (params) => {
      const iv = params.find((p) => p.data?.interval)?.data.interval;
      if (!iv) return "";
      return `<div style="color:${t.muted};margin-bottom:4px">${fmtWhen(iv.start)} – ${fmtTime(iv.end)}</div>
        <b style="font-variant-numeric:tabular-nums">${fmtPrice(iv.price)}</b>`;
    };
    // Negative prices occur: the zero line is the baseline
    option.yAxis.axisLine = { show: false };
    option.xAxis.axisLine.onZero = true;
    c.setOption(
      {
        ...option,
        series: [{ ...line("Day-ahead price", data, t.text), step: "end" }],
      },
      true
    );
  }

  /** The p-quantile (0..1) of ascending values, interpolated linearly between neighbours (as Excel's PERCENTILE.INC):
   *  0.5 gives the usual median. */
  function quantile(sorted, p) {
    const pos = (sorted.length - 1) * p;
    const below = Math.floor(pos);
    const above = Math.ceil(pos);
    return sorted[below] + (sorted[above] - sorted[below]) * (pos - below);
  }

  /** Minimum, 20th percentile, median, 80th percentile and maximum price of each day of the period; null for a day
   *  without prices. Within a day all prices have the same duration, so every price counts the same. */
  function dailyPriceStats() {
    return daysOf(prices.start, prices.end).map((date) => {
      const day = prices.days?.find((d) => d.date === date);
      if (!day?.prices?.length) return { date, stats: null };
      const sorted = [...day.prices].sort((a, b) => a - b);
      return {
        date,
        stats: {
          min: sorted[0],
          p20: quantile(sorted, 0.2),
          median: quantile(sorted, 0.5),
          p80: quantile(sorted, 0.8),
          max: sorted[sorted.length - 1],
        },
      };
    });
  }

  /** Per day, as a box plot: a light bar from minimum to maximum, a dark bar from the 20th to the 80th percentile (the
   *  middle 60% of the prices) and a hollow diamond for the median. Days without prices keep their place on the axis. */
  function renderPriceStats(t) {
    $("card-price-stats").hidden = $("card-prices").hidden;
    if ($("card-price-stats").hidden) return;
    const c = chart("chart-price-stats");
    // A category axis per day: not zoomed together with the time axes of the other charts
    c.group = "";
    if (prices.loading) c.showLoading({ text: "Loading day-ahead prices…", color: t.muted, textColor: t.muted, maskColor: "transparent" });
    else c.hideLoading();

    const days = prices.days ? dailyPriceStats() : [];
    statsDays = days.map((d) => d.date);
    const zoomedIndex = statsDays.indexOf(zoomedDay);
    const labels = days.map((d) => fmtDate(Date.parse(`${d.date}T00:00:00`)));
    const value = (key) => days.map((d) => (d.stats ? d.stats[key] : null));
    const rangeColor = t.muted;
    const RANGE_OPACITY = 0.45;

    const option = baseOption(t, { yFormatter: (v) => nf0.format(v), valueFormatter: fmtPrice, yName: "Price (€/MWh)" });
    delete option.dataZoom;
    option.grid.bottom = 8;
    option.xAxis = {
      type: "category",
      data: labels,
      axisLine: { lineStyle: { color: t.baseline } },
      axisTick: { show: false },
      axisLabel: { color: t.muted, hideOverlap: true },
    };
    // A bar per day between the two values of a range. Its ends are exactly at the values: a rectangle, whose small
    // rounded corners stay inside it (round line caps would stick out half the bar's width beyond both values).
    const rangeBar = (opacity) => (params, api) => {
      if (api.value(1) == null || Number.isNaN(api.value(1))) return null;
      const low = api.coord([api.value(0), api.value(1)]);
      const high = api.coord([api.value(0), api.value(2)]);
      const width = Math.max(4, Math.min(14, api.size([1, 0])[0] * 0.35));
      // At least 1 px high, so a day with a single price level stays visible
      const height = Math.max(1, low[1] - high[1]);
      return {
        type: "rect",
        shape: { x: low[0] - width / 2, y: high[1], width, height, r: Math.min(2, height / 2) },
        style: { fill: rangeColor, opacity },
      };
    };
    const range = (from, to) => days.map((d, i) => (d.stats ? [i, d.stats[from], d.stats[to]] : [i, null, null]));

    // Legend icons as drawn in the chart: a light and a dark range bar, and a hollow diamond
    option.legend = {
      ...option.legend,
      itemWidth: 12,
      itemHeight: 12,
      itemStyle: undefined,
      data: [
        { name: "Minimum – maximum", icon: "roundRect", itemStyle: { color: rangeColor, opacity: RANGE_OPACITY } },
        { name: "20th – 80th percentile", icon: "roundRect", itemStyle: { color: rangeColor, opacity: 1 } },
        { name: "Median", icon: "diamond", itemStyle: { color: t.surface, borderColor: t.text, borderWidth: 2 } },
      ],
    };
    option.tooltip = {
      trigger: "axis",
      axisPointer: { type: "shadow", shadowStyle: { color: t.grid, opacity: 0.4 } },
      backgroundColor: t.surface,
      borderColor: t.grid,
      textStyle: { color: t.text, fontSize: 12 },
      formatter: (params) => {
        const d = days[params[0].dataIndex];
        const head = `<div style="color:${t.muted};margin-bottom:4px">${fmtLongDate(d.date)}</div>`;
        if (!d.stats) return `${head}No prices`;
        const row = (label, v) => `<div style="display:flex;gap:12px;justify-content:space-between">
            <span>${label}</span><b style="font-variant-numeric:tabular-nums">${fmtPrice(v)}</b></div>`;
        return (
          head +
          row("Maximum", d.stats.max) +
          row("80th percentile", d.stats.p80) +
          row("Median", d.stats.median) +
          row("20th percentile", d.stats.p20) +
          row("Minimum", d.stats.min)
        );
      },
    };
    c.setOption(
      {
        ...option,
        series: [
          {
            // A thick rounded line from minimum to maximum, drawn per day
            name: "Minimum – maximum",
            type: "custom",
            data: range("min", "max"),
            encode: { x: 0, y: [1, 2] },
            renderItem: rangeBar(RANGE_OPACITY),
            itemStyle: { color: rangeColor },
            z: 1,
          },
          {
            // The same bar, solid, over the middle 60% of the prices
            name: "20th – 80th percentile",
            type: "custom",
            data: range("p20", "p80"),
            encode: { x: 0, y: [1, 2] },
            renderItem: rangeBar(1),
            itemStyle: { color: rangeColor },
            z: 2,
          },
          {
            name: "Median",
            type: "scatter",
            data: value("median"),
            symbol: "diamond",
            symbolSize: 12,
            itemStyle: { color: t.surface, borderColor: t.text, borderWidth: 2 },
            z: 3,
          },
          {
            // The day shown in the time charts: a light band behind its column. Last, so the tooltip's first series
            // stays the range bar.
            name: "Shown day",
            type: "custom",
            silent: true,
            data: zoomedIndex >= 0 ? [[zoomedIndex]] : [],
            encode: { x: 0 },
            renderItem: (params, api) => {
              const x = api.coord([api.value(0), 0])[0];
              const width = api.size([1, 0])[0];
              return {
                type: "rect",
                shape: { x: x - width / 2, y: params.coordSys.y, width, height: params.coordSys.height },
                style: { fill: t.grid, opacity: 0.6 },
              };
            },
            tooltip: { show: false },
            z: 0,
          },
        ],
      },
      true
    );
  }

  // ---------- cross-border flows ----------
  /** Per day of the period: the energy exchanged with each neighbour and in all (net), GWh, from the quarter hours
   *  with a value; positive is export. A border without interconnection yet on the day has `connected` false and no
   *  value; a border or net without any value on the day is null. `quarters` counts the quarter hours with a net value,
   *  of `expected`: fewer for today, or when a border is not published yet. */
  function dailyCrossBorder() {
    const cb = payload.crossBorder;
    const byDay = new Map();
    payload.gridDays.forEach((day, i) => {
      if (!byDay.has(day)) byDay.set(day, []);
      byDay.get(day).push(i);
    });
    const gwh = (arr, indices) => {
      const known = indices.filter((i) => arr[i] != null);
      return known.length ? (known.reduce((acc, i) => acc + arr[i], 0) * 0.25) / 1000 : null;
    };
    return [...byDay].map(([date, indices]) => ({
      date,
      borders: BORDERS.map((b) => ({ ...b, connected: date >= b.first, value: gwh(cb[b.key], indices) })),
      net: gwh(cb.net, indices),
      quarters: indices.filter((i) => cb.net[i] != null).length,
      expected: indices.length,
    }));
  }

  const fmtGWh = (v) => (v == null ? "–" : `${nf1.format(v)} GWh`);
  /** A flow with its direction, e.g. "1.2 GWh export" */
  const fmtFlow = (v) => (v == null ? "–" : `${nf1.format(Math.abs(v))} GWh ${v >= 0 ? "export" : "import"}`);

  /** Per quarter hour, a line per border and the net flow, MW: a time chart, zoomed and hovered with the others */
  function renderCrossBorderFlows(t) {
    const cb = payload.crossBorder;
    const card = $("card-cross-border-flows");
    card.hidden = !cb.loading && !CROSS_BORDER_KEYS.some((k) => cb[k].some((v) => v != null));
    if (card.hidden) return;
    const c = chart("chart-cross-border-flows");
    const option = baseOption(t, { yFormatter: (v) => nf0.format(v), valueFormatter: fmtMW, yName: "Flow (MW)" });
    // The zero line: export above it, import below (the dates stay at the bottom)
    option.xAxis.axisLine = { onZero: false, lineStyle: { color: t.baseline } };
    const zero = {
      silent: true,
      symbol: "none",
      label: { show: false },
      lineStyle: { color: t.baseline, type: "solid", width: 1 },
      data: [{ yAxis: 0 }],
    };
    c.setOption(
      {
        ...option,
        series: [
          ...BORDERS.map((b) => line(b.name, points(payload.grid, cb[b.key]), cssVar(b.color))),
          { ...line("Net export", points(payload.grid, cb.net), t.text), markLine: zero },
        ],
      },
      true
    );
    if (cb.loading) showLoading(c, t, "Loading cross-border flows…");
    else c.hideLoading();
  }

  /** The days of the daily cross-border chart, by category index */
  let crossBorderDays = [];

  /** Per day, a bar per border: the energy exchanged, up for export, down for import. A day without flows keeps its
   *  place on the axis. Below the chart, the same values as a table. */
  function renderCrossBorder(t) {
    const cb = payload.crossBorder;
    const card = $("card-cross-border");
    card.hidden = !cb.loading && !CROSS_BORDER_KEYS.some((k) => cb[k].some((v) => v != null));
    if (card.hidden) return;
    const c = chart("chart-cross-border");
    // A category axis per day: not connected to the time axes of the other charts
    c.group = "";
    if (cb.loading) showLoading(c, t, "Loading cross-border flows…");
    else c.hideLoading();

    const days = dailyCrossBorder();
    crossBorderDays = days.map((d) => d.date);
    const zoomedIndex = crossBorderDays.indexOf(zoomedDay);
    const option = baseOption(t, { yFormatter: (v) => nf0.format(v), valueFormatter: fmtGWh, yName: "Energy (GWh)" });
    delete option.dataZoom;
    option.grid.bottom = 8;
    option.xAxis = {
      type: "category",
      data: days.map((d) => fmtDate(Date.parse(`${d.date}T00:00:00`))),
      // The zero line: export above it, import below
      axisLine: { onZero: true, lineStyle: { color: t.baseline } },
      axisTick: { show: false },
      axisLabel: { color: t.muted, hideOverlap: true },
    };
    option.legend = {
      ...option.legend,
      itemWidth: 12,
      itemHeight: 12,
      itemStyle: undefined,
      data: BORDERS.map((b) => ({ name: b.name, icon: "roundRect", itemStyle: { color: cssVar(b.color), opacity: 1 } })),
    };
    option.tooltip = {
      trigger: "axis",
      axisPointer: { type: "shadow", shadowStyle: { color: t.grid, opacity: 0.4 } },
      backgroundColor: t.surface,
      borderColor: t.grid,
      textStyle: { color: t.text, fontSize: 12 },
      formatter: (params) => {
        const d = days[params[0].dataIndex];
        const row = (label, value, bold = false) => `<div style="display:flex;gap:12px;justify-content:space-between">
            <span>${label}</span><span style="font-variant-numeric:tabular-nums;font-weight:${bold ? 700 : 400}">${value}</span></div>`;
        const partial =
          d.quarters > 0 && d.quarters < d.expected ? ` · ${d.quarters} of ${d.expected} quarter hours` : "";
        const markers = Object.fromEntries(params.map((p) => [p.seriesName, p.marker]));
        return (
          `<div style="color:${t.muted};margin-bottom:4px">${fmtLongDate(d.date)}${partial}</div>` +
          d.borders
            .map((b) =>
              row(
                `${markers[b.name] ?? ""}${b.name}`,
                !b.connected ? "not connected yet" : b.value == null ? "not published (yet)" : fmtFlow(b.value)
              )
            )
            .join("") +
          row("Net", fmtFlow(d.net), true)
        );
      },
    };
    const series = BORDERS.map((b, k) => ({
      name: b.name,
      type: "bar",
      // The rounded end is the value's end: at the top for export, at the bottom for import
      data: days.map((d) => {
        const v = d.borders[k].value;
        return v == null ? null : { value: v, itemStyle: { borderRadius: v >= 0 ? [4, 4, 0, 0] : [0, 0, 4, 4] } };
      }),
      itemStyle: { color: cssVar(b.color) },
      barMaxWidth: 24,
      barGap: "10%",
      barCategoryGap: "30%",
      emphasis: { focus: "series" },
    }));
    // The day shown in the time charts: a light band behind its group of bars (last, so the tooltip's first series stays
    // a border)
    series.push({
      name: "Shown day",
      type: "custom",
      silent: true,
      data: zoomedIndex >= 0 ? [[zoomedIndex]] : [],
      encode: { x: 0 },
      renderItem: (params, api) => {
        const x = api.coord([api.value(0), 0])[0];
        const width = api.size([1, 0])[0];
        return {
          type: "rect",
          shape: { x: x - width / 2, y: params.coordSys.y, width, height: params.coordSys.height },
          style: { fill: t.grid, opacity: 0.6 },
        };
      },
      tooltip: { show: false },
      z: 0,
    });
    c.setOption({ ...option, series }, true);
    renderCrossBorderTable(days);
  }

  function renderCrossBorderTable(days) {
    const cell = (b) => (!b.connected ? "–" : b.value == null ? "n/a" : nf1.format(b.value));
    const head = `<thead><tr><th>Day</th>${BORDERS.map((b) => `<th>${b.name}</th>`).join("")}<th>Net export</th></tr></thead>`;
    const body = days
      .map(
        (d) =>
          `<tr><td>${fmtDate(Date.parse(`${d.date}T00:00:00`))}${
            d.quarters > 0 && d.quarters < d.expected ? ` (${d.quarters} of ${d.expected} quarter hours)` : ""
          }</td>${d.borders.map((b) => `<td>${cell(b)}</td>`).join("")}` +
          `<td>${d.net == null ? "n/a" : nf1.format(d.net)}</td></tr>`
      )
      .join("");
    $("cross-border-table").innerHTML =
      `<caption>GWh; positive is export, negative import. – not connected yet, n/a not published (yet)</caption>` +
      head +
      `<tbody>${body}</tbody>`;
  }

  // ---------- data availability timeline ----------
  /** The sources, as rows of the timeline (top to bottom) */
  const TIMELINE_ROWS = [
    { key: "pvWind", label: "PV and wind" },
    { key: "production", label: "Production mix" },
    { key: "crossBorder", label: "Cross-border flows" },
    ...(PRICES_ENABLED ? [{ key: "prices", label: "Day-ahead prices" }] : []),
  ];
  /** The height of a bar, and of a row: a bar plus a narrow gap, so that the rows stay apart and their labels fit */
  const TIMELINE_BAR = 12;
  const TIMELINE_ROW = 18;
  /** The room above the rows, and below them for the dates */
  const TIMELINE_TOP = 4;
  const TIMELINE_AXIS = 24;
  /** The states of a quarter hour, as named in the legend */
  const STATES = { available: "Available", forecast: "Forecast only", none: "Not available" };

  /** Per row of the timeline, the state of each quarter hour of the period: "available", "forecast" or null */
  function availability() {
    const { grid, pv, wind, production } = payload;
    const any = (arrays, i) => arrays.some((a) => a[i] != null);
    const priced = new Set();
    priceIntervals().forEach((iv) => {
      for (let q = iv.start; q < iv.end; q += QUARTER_HOUR_MS) priced.add(q);
    });
    const productionArrays = PRODUCTION_KEYS.map((k) => production[k]);
    const crossBorderArrays = CROSS_BORDER_KEYS.map((k) => payload.crossBorder[k]);
    return {
      pvWind: grid.map((_, i) =>
        any([pv.measured, wind.measured], i) ? "available" : any([pv.forecast, wind.forecast], i) ? "forecast" : null
      ),
      production: grid.map((_, i) => (any(productionArrays, i) ? "available" : null)),
      crossBorder: grid.map((_, i) => (any(crossBorderArrays, i) ? "available" : null)),
      prices: grid.map((q) => (priced.has(q) ? "available" : null)),
    };
  }

  /** The source of the row is still being retrieved */
  const timelineLoading = (key) =>
    key === "production"
      ? payload.productionLoading
      : key === "crossBorder"
        ? payload.crossBorder.loading
        : key === "prices"
          ? Boolean(prices?.loading)
          : false;

  /** The stretch of quarter hours around index i with the same state, as [first index, last index] */
  function runAround(states, i) {
    let a = i;
    let b = i;
    while (a > 0 && states[a - 1] === states[i]) a--;
    while (b < states.length - 1 && states[b + 1] === states[i]) b++;
    return [a, b];
  }

  /** A row per source, coloured by state rather than by source (the rows are labelled): each state is a thick line
   *  along the quarter hours it applies to, over a track that shows "not available". Forecasts are dashed, as in the
   *  charts. Both timelines, the card's and the compact one in the sticky bar, are time charts: they show the time line
   *  of a hovered chart and zoom with the other charts. */
  function renderTimeline(t) {
    const { grid } = payload;
    const end = dayStartMs(addDays(payload.end, 1));
    const states = availability();

    // A point per quarter hour plus one at the end of the period, so that the data indices match those of the charts;
    // a quarter hour is drawn up to the start of the next one
    const series = (width) =>
      TIMELINE_ROWS.flatMap((row, r) => {
        const s = states[row.key];
        const along = (state) => [
          ...grid.map((q, i) => [q, s[i] === state || (i > 0 && s[i - 1] === state) ? r : null]),
          [end, s[s.length - 1] === state ? r : null],
        ];
        const band = (name, data, color, dashed = false) => ({
          name,
          type: "line",
          data,
          showSymbol: false,
          connectNulls: false,
          animation: false,
          lineStyle: { width, color, cap: "butt", type: dashed ? [width * 0.6, width * 0.4] : "solid" },
          itemStyle: { color },
          emphasis: { disabled: true },
        });
        return [
          band(STATES.none, [...grid.map((q) => [q, r]), [end, r]], t.grid),
          band(STATES.available, along("available"), t.muted),
          band(STATES.forecast, along("forecast"), t.muted, true),
        ];
      });

    // The state of each source at the hovered quarter hour, and how long it lasts
    const formatter = (params) => {
      if (!params.length) return "";
      const i = Math.min(params[0].dataIndex, grid.length - 1);
      const rows = TIMELINE_ROWS.map((row) => {
        const s = states[row.key];
        const state =
          !s[i] && timelineLoading(row.key)
            ? "Loading…"
            : s[i] === "available" && row.key === "pvWind"
              ? "Measured"
              : STATES[s[i] ?? "none"];
        const [a, b] = runAround(s, i);
        const until = b + 1 < grid.length ? grid[b + 1] : end;
        return `<div style="display:flex;gap:12px;justify-content:space-between"><span>${row.label}</span><b>${state}</b></div>
          <div style="color:${t.muted};text-align:right;margin-bottom:2px">${fmtWhen(grid[a])} – ${fmtWhen(until)}</div>`;
      }).join("");
      return `<div style="color:${t.muted};margin-bottom:4px">${fmtWhen(grid[i])}</div>${rows}`;
    };

    // Follows the zoom of the other charts (focus on a day), without zooming itself
    const dataZoom = multiDay ? [{ type: "inside", zoomOnMouseWheel: false, moveOnMouseMove: false, moveOnMouseWheel: false }] : [];
    const yAxis = {
      type: "category",
      inverse: true,
      data: TIMELINE_ROWS.map((row) => (timelineLoading(row.key) ? `${row.label} (loading…)` : row.label)),
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: t.muted },
      splitLine: { show: false },
    };

    $("card-timeline").hidden = false;
    // The rows are close together, and the chart is as high as its rows need: the legend is in the caption
    const card = $("chart-timeline");
    const height = `${TIMELINE_TOP + TIMELINE_ROWS.length * TIMELINE_ROW + TIMELINE_AXIS}px`;
    if (card.style.height !== height) {
      card.style.height = height;
      charts["chart-timeline"]?.resize();
    }
    const option = baseOption(t, { yFormatter: undefined, valueFormatter: undefined, legend: false });
    // By default a tooltip follows the category axis, here the rows: make it follow the time, as in the other charts
    const timelineTooltip = { ...option.tooltip, axisPointer: { ...option.tooltip.axisPointer, axis: "x" }, formatter };
    chart("chart-timeline").setOption(
      {
        ...option,
        // Room for the label at the end of the period
        grid: { ...option.grid, top: TIMELINE_TOP, right: 28, bottom: 0 },
        tooltip: timelineTooltip,
        xAxis: { ...option.xAxis, min: grid[0], max: end },
        yAxis,
        dataZoom,
        series: series(TIMELINE_BAR),
      },
      true
    );
    // The bar is at the top of the window and too low for a tooltip, which ECharts would put above it, out of view:
    // show it below the bar, within the width of the window. Only when the bar itself is hovered: with another chart
    // hovered it would cover the charts, and the time line is enough.
    const mini = $("chart-timeline-mini");
    const belowBar = (point, _params, _dom, _rect, size) => {
      const { left } = mini.getBoundingClientRect();
      const maxX = window.innerWidth - left - size.contentSize[0] - 8;
      return [Math.max(8 - left, Math.min(point[0] + 12, maxX)), size.viewSize[1] + 12];
    };
    chart("chart-timeline-mini").setOption(
      {
        animation: false,
        grid: { left: 0, right: 0, top: 3, bottom: 3 },
        tooltip: {
          ...timelineTooltip,
          formatter: (params) => (mini.matches(":hover") ? formatter(params) : ""),
          position: belowBar,
        },
        xAxis: { type: "time", min: grid[0], max: end, show: false },
        yAxis: { ...yAxis, show: false },
        dataZoom,
        series: series(5),
      },
      true
    );
  }

  // ---------- zooming to a day ----------
  /** The days of the daily price statistics chart, by category index */
  let statsDays = [];

  const dayStartMs = (day) => Date.parse(`${day}T00:00:00`);
  const timeCharts = () => Object.values(charts).filter((c) => c.group === "time");

  /** Shows one day of the period in all time charts. The data is already there: only the view changes. */
  function zoomToDay(day) {
    zoomedDay = day;
    zoomed = true;
    const startValue = dayStartMs(day);
    const endValue = dayStartMs(addDays(day, 1));
    timeCharts().forEach((c) => c.dispatchAction({ type: "dataZoom", startValue, endValue }));
    showZoom();
  }

  /** Back to the whole period */
  function resetZoom() {
    zoomedDay = null;
    zoomed = false;
    timeCharts().forEach((c) => c.dispatchAction({ type: "dataZoom", start: 0, end: 100 }));
    showZoom();
  }

  /** Zooming a time chart by hand (slider, scrolling) replaces a picked day */
  function onDataZoom(e) {
    const p = e.batch ? e.batch[0] : e;
    if (p.startValue != null) return; // zoomToDay
    if (p.start == null) return;
    const byHand = p.start > 0 || p.end < 100;
    if (zoomedDay == null && zoomed === byHand) return;
    zoomedDay = null;
    zoomed = byHand;
    showZoom();
  }

  /** A click on a day's column in a chart per day (`days` gives its days by category index) shows that day in all time
   *  charts; again: the period */
  function initDayClick(c, days) {
    const zr = c.getZr();
    const dayAt = (e) => {
      const point = [e.offsetX, e.offsetY];
      if (!multiDay || !days().length || !c.containPixel("grid", point)) return null;
      const index = Math.round(c.convertFromPixel({ gridIndex: 0 }, point)[0]);
      return days()[index] ?? null;
    };
    zr.on("mousemove", (e) => zr.setCursorStyle(dayAt(e) ? "pointer" : "default"));
    zr.on("click", (e) => {
      const day = dayAt(e);
      if (!day) return;
      if (day === zoomedDay) resetZoom();
      else zoomToDay(day);
    });
  }

  /** The charts per day: they show the whole period, and a click on a day focuses the time charts on it */
  const DAY_CARDS = ["card-price-stats", "card-cross-border"];

  /** The zoom lines under the captions of the charts per day, their highlighted day and the time charts' period
   *  labels */
  function showZoom() {
    DAY_CARDS.forEach((id) => {
      const card = $(id);
      card.querySelector(".zoom-line").hidden = !multiDay || card.hidden;
      card.querySelector(".zoom-hint").hidden = zoomed;
      card.querySelector(".zoom-state").hidden = !zoomed;
      card.querySelector(".zoom-day").textContent = zoomedDay
        ? `Focused on ${fmtDate(dayStartMs(zoomedDay))} in all charts`
        : "Zoomed in";
    });
    // The time charts' titles name what they show, e.g. for a screenshot
    const label = zoomedDay ? periodLabel(zoomedDay, zoomedDay) : shownPeriod;
    const timeCards = DAY_CARDS.map((id) => `:not(#${id})`).join("");
    document.querySelectorAll(`figure.card${timeCards} .period`).forEach((el) => (el.textContent = label));
    if (!$("card-price-stats").hidden && charts["chart-price-stats"]) renderPriceStats(theme());
    if (!$("card-cross-border").hidden && charts["chart-cross-border"]) renderCrossBorder(theme());
  }

  /** The tiles, in their fixed order: a source's tiles keep their place while it loads, or when it has no data for the
   * period (a placeholder). Storage, exchange and prices start a second row; the exchange takes two columns.
   */
  const TILE_SLOTS = [
    { key: "pv", label: "PV energy" },
    { key: "wind", label: "Wind energy" },
    { key: "pvWind", label: "PV + wind energy" },
    { key: "production", label: "Total production" },
    { key: "battery", label: "Battery storage (discharged)", rowStart: true },
    { key: "crossBorder", label: "Cross-border", wide: true },
    ...(PRICES_ENABLED ? [{ key: "price", label: "Day-ahead price (average)" }] : []),
  ];
  const TILE_LOADING = "loading…";
  const TILE_NO_DATA = "no data for this period";

  /** The tiles of a period being loaded: all placeholders */
  function showTilesLoading() {
    showTiles(Object.fromEntries(TILE_SLOTS.map((slot) => [slot.key, TILE_LOADING])));
  }

  /** Shows a tile in every slot: `tiles` has a tile, or the text of its placeholder, per slot key */
  function showTiles(tiles) {
    $("tiles").replaceChildren(
      ...TILE_SLOTS.map((slot) => {
        const tile = tiles[slot.key] ?? TILE_NO_DATA;
        const el = document.createElement("div");
        el.className = "tile";
        el.classList.toggle("row-start", Boolean(slot.rowStart));
        el.classList.toggle("wide", Boolean(slot.wide));
        el.innerHTML = `<div class="label"></div><div class="value"></div><div class="detail"></div>`;
        if (typeof tile === "string") {
          el.classList.add("placeholder");
          el.querySelector(".label").textContent = slot.label;
          el.querySelector(".value").textContent = tile;
          return el;
        }
        const { label = slot.label, value, unit = "GWh", format = nf1, detail, extra, after, info } = tile;
        el.querySelector(".label").textContent = label;
        if (info) el.querySelector(".label").append(...infoButton(slot.key, label, info));
        el.querySelector(".value").textContent = format.format(value);
        const unitEl = document.createElement("span");
        unitEl.className = "unit";
        unitEl.textContent = unit;
        el.querySelector(".value").append(unitEl);
        el.querySelector(".detail").textContent = detail;
        if (extra) el.querySelector(".detail").before(extra);
        if (after) el.querySelector(".detail").after(after);
        return el;
      })
    );
  }

  /** An info triangle on a tile's label line (at its right edge, see charts.css), and the window it opens: a popover, so a click outside it or Esc closes it.
   * `info` holds the paragraphs of the explanation.
   */
  function infoButton(key, label, info) {
    const pop = document.createElement("div");
    pop.id = `tile-info-${key}`;
    pop.className = "tile-info";
    pop.popover = "auto";
    const title = document.createElement("div");
    title.className = "tile-info-title";
    title.textContent = label;
    const close = document.createElement("button");
    close.type = "button";
    close.className = "tile-info-close";
    close.setAttribute("aria-label", "Close");
    close.textContent = "×";
    close.popoverTargetElement = pop;
    close.popoverTargetAction = "hide";
    title.append(close);
    pop.append(title, ...info.map((text) => Object.assign(document.createElement("p"), { textContent: text })));
    const button = document.createElement("button");
    button.type = "button";
    button.className = "tile-info-button";
    button.setAttribute("aria-label", `About ${label}`);
    button.title = `About ${label}`;
    button.popoverTargetElement = pop;
    button.innerHTML = `<svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true">
      <path d="M8 1.5 15 14.5H1Z" fill="none" stroke="currentColor" stroke-width="1.3" stroke-linejoin="round"/>
      <circle cx="8" cy="6.3" r="0.9" fill="currentColor"/><path d="M8 8.4v3.6" stroke="currentColor" stroke-width="1.5"/></svg>`;
    return [button, pop];
  }

  function renderTiles(ts) {
    const { pv, wind, production } = payload;
    const hours = ts.length > 1 ? (ts[1] - ts[0]) / 3_600_000 : 0.25;
    const energyGWh = (arr) => (arr.reduce((acc, v) => acc + (v ?? 0), 0) * hours) / 1000;
    const peak = (arr) =>
      arr.reduce((best, v, i) => (v != null && v > best.value ? { value: v, at: ts[i] } : best), { value: -Infinity });

    // Measured energy covers the quarter hours that were measured; the forecast covers the whole period. Without any
    // measurement (a period in the future) the tile shows the forecast.
    const energyTile = (label, measured, forecast) => {
      const forecastGWh = nf1.format(energyGWh(forecast));
      const measuredIdx = measured.flatMap((v, i) => (v == null ? [] : [i]));
      if (!measuredIdx.length) {
        const p = peak(forecast);
        return { label: `${label} (forecast)`, value: energyGWh(forecast), detail: `peak ${fmtMW(p.value)} at ${fmtWhen(p.at)}` };
      }
      const p = peak(measured);
      const notMeasured = measured.some((v, i) => v == null && forecast[i] != null);
      const detail = notMeasured
        ? [`peak ${fmtMW(p.value)} at ${fmtWhen(p.at)}`, `measured until ${fmtWhen(ts[measuredIdx[measuredIdx.length - 1]])}`, `forecast ${forecastGWh} GWh for the whole period`]
        : [`peak ${fmtMW(p.value)} at ${fmtWhen(p.at)}`, `forecast ${forecastGWh} GWh`];
      return { label, value: energyGWh(measured), detail: detail.join(" · ") };
    };

    const pvWind = add(pv.measured, wind.measured);
    // Per slot: its tile, or the text of its placeholder (no tile: no data for the period)
    const tiles = {};
    if (hasPvWind()) {
      tiles.pv = energyTile("PV energy", pv.measured, pv.forecast);
      tiles.wind = energyTile("Wind energy", wind.measured, wind.forecast);
      tiles.pvWind = energyTile("PV + wind energy", pvWind, add(pv.forecast, wind.forecast));
    }
    if (payload.productionLoading) {
      tiles.production = tiles.battery = TILE_LOADING;
    } else if (hasProduction()) {
      const total = ts.map((_, i) => sumFields(production, ALL_PRODUCTION_FIELDS, i));
      const totalGWh = energyGWh(total);
      // Gaps are quarter hours without data in the days with production data, up to the last one with data (later ones
      // are not published yet): days without any are reported in the status line, and shown on the timeline
      const last = total.findLastIndex((v) => v != null);
      const gaps = total.filter((v, i) => v == null && i < last && payload.productionDays.has(payload.gridDays[i])).length;
      // The share of PV + wind is computed over the quarter hours with both measured PV + wind and production data
      const both = (i) => total[i] != null && pvWind[i] != null;
      const pvWindShare = ts.some((_, i) => both(i))
        ? `PV + wind ${nf1.format((energyGWh(pvWind.map((v, i) => (both(i) ? v : null))) / energyGWh(total.map((v, i) => (both(i) ? v : null)))) * 100)} % · `
        : "";
      const shares = `${pvWindShare}nuclear ${nf1.format((energyGWh(production.nuclear) / totalGWh) * 100)} %`;
      // Elia publishes the production mix hours after the fact, the PV and wind measurements in near real time: in a
      // period that ends today the total covers fewer hours than the PV + wind tile
      const until = last < ts.length - 1 ? [`until ${fmtWhen(ts[last])}`] : [];
      const lastPvWind = pvWind.findLastIndex((v) => v != null);
      const lastBoth = ts.findLastIndex((_, i) => both(i));
      // An estimate up to the last PV + wind measurement: after the production data, the measured PV + wind plus the
      // other fuels at their last published value
      const othersAtLast = last >= 0 ? sumFields(production, OTHER_THAN_PV_WIND_FIELDS, last) : null;
      const estimate =
        until.length && lastPvWind > last && othersAtLast != null
          ? totalGWh + energyGWh(pvWind.map((v, i) => (i > last && v != null ? v + othersAtLast : null)))
          : null;
      const estimateLine = document.createElement("div");
      estimateLine.className = "estimate";
      estimateLine.textContent = `≈ ${nf1.format(estimate)} GWh estimated until ${fmtWhen(ts[lastPvWind])}`;
      tiles.production = {
        value: totalGWh,
        // After the detail line, which belongs to the value
        ...(estimate != null && { after: estimateLine }),
        detail: [...until, shares, ...(gaps ? [`${gaps} quarter hour${gaps > 1 ? "s" : ""} without data`] : [])].join(" · "),
        ...(until.length && {
          info: [
            "The total production is the sum of Elia's production by fuel type: nuclear, gas, wind, PV and the others. " +
              `Elia publishes it a few hours after the fact: in this period it is known until ${fmtWhen(ts[last])}.`,
            ...(lastPvWind > last
              ? [
                  "PV and wind are measured in near real time, here until " +
                    `${fmtWhen(ts[lastPvWind])}. The PV + wind tile covers those later hours too, so it can show more ` +
                    "energy than the total production so far.",
                ]
              : []),
            ...(lastBoth >= 0
              ? [
                  `The shares of PV + wind and nuclear are those of the production until ${fmtWhen(ts[lastBoth])}, ` +
                    "when both are known.",
                ]
              : []),
            ...(estimate != null
              ? [
                  `The estimate until ${fmtWhen(ts[lastPvWind])} adds the hours after ${fmtWhen(ts[last])}: the ` +
                    "measured PV + wind, plus the other fuels (nuclear, gas, biomass and the rest) at their last " +
                    `published value, ${fmtMW(othersAtLast)} together. That holds well for nuclear, less so for gas, ` +
                    "which follows demand and prices.",
                ]
              : []),
            "The total grows as Elia publishes more of the production data.",
          ],
        }),
      };

      // Elia only publishes what batteries feed into the grid (discharging), not what they take (charging).
      // In MWh up to 10 GWh (a day's battery output is often below 1 GWh), in GWh for longer periods.
      const battery = production.energyStorage;
      const batteryMWh = energyGWh(battery) * 1000;
      const quartersDischarging = battery.filter((v) => v != null && v > 0).length;
      const batteryPeak = peak(battery);
      // Quarters of an hour: up to two decimals, e.g. 37.25 h
      const hoursDischarging = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 }).format(quartersDischarging * hours);
      tiles.battery = {
        ...(batteryMWh < 10_000 ? { value: batteryMWh, unit: "MWh", format: nf0 } : { value: batteryMWh / 1000 }),
        detail: quartersDischarging
          ? [
              `peak ${fmtMW(batteryPeak.value)} at ${fmtWhen(batteryPeak.at)}`,
              `discharging during ${hoursDischarging} h`,
              `${nf1.format((batteryMWh / 1000 / totalGWh) * 100)} % of production`,
            ].join(" · ")
          : "no discharging",
      };
    }

    // The net cross-border exchange of Belgium: positive is export, negative import
    const cb = payload.crossBorder;
    const netKnown = cb.net.flatMap((v, i) => (v == null ? [] : [i]));
    if (cb.loading) {
      tiles.crossBorder = TILE_LOADING;
    } else if (netKnown.length) {
      const netGWh = energyGWh(cb.net);
      const last = netKnown[netKnown.length - 1];
      // The largest net flow, in either direction
      const peakAt = netKnown.reduce((a, i) => (Math.abs(cb.net[i]) > Math.abs(cb.net[a]) ? i : a));
      // Quarter hours without a net flow though a border has a value: the borders not published (yet) there
      const gapIdx = ts.flatMap((_, i) =>
        i < last && cb.net[i] == null && BORDERS.some((b) => cb[b.key][i] != null) ? [i] : []
      );
      const missing = BORDERS.filter((b) => gapIdx.some((i) => cb[b.key][i] == null && payload.gridDays[i] >= b.first));
      const gaps = gapIdx.length;
      const detail = [
        // The sign of the values in the tile, also of each neighbour's
        "negative: net import, positive: net export",
        `peak ${cb.net[peakAt] >= 0 ? "export" : "import"} ${fmtMW(Math.abs(cb.net[peakAt]))} at ${fmtWhen(ts[peakAt])}`,
        // The period goes on after the last published flow, e.g. today
        ...(last < ts.length - 1 ? [`until ${fmtWhen(ts[last])}`] : []),
        ...(gaps
          ? [
              `excludes ${gaps} quarter hour${gaps > 1 ? "s" : ""}: ${missing.map((b) => b.name).join(", ")} not published (yet)`,
            ]
          : []),
      ];
      // Per neighbour connected during the period: its swatch (as in the charts), name and signed total
      const perCountry = document.createElement("div");
      perCountry.className = "countries";
      BORDERS.filter((b) => payload.end >= b.first).forEach((b) => {
        const gwh = cb[b.key].some((v) => v != null) ? energyGWh(cb[b.key]) : null;
        const name = document.createElement("span");
        name.className = "country";
        name.innerHTML = `<span class="swatch-dot"></span>`;
        name.querySelector(".swatch-dot").style.background = cssVar(b.color);
        name.append(b.name);
        const value = document.createElement("span");
        value.className = "country-value";
        value.textContent = gwh == null ? "–" : `${nfSigned1.format(gwh)} GWh`;
        perCountry.append(name, value);
      });
      tiles.crossBorder = {
        value: netGWh,
        format: nfSigned1,
        unit: `GWh net ${netGWh >= 0 ? "export" : "import"}`,
        extra: perCountry,
        detail: detail.join(" · "),
      };
    }

    const intervals = priceIntervals();
    if (prices?.loading) {
      tiles.price = TILE_LOADING;
    } else if (intervals.length) {
      // Average weighted by duration: an hourly price counts as much as four quarter-hourly prices
      const duration = intervals.reduce((acc, iv) => acc + (iv.end - iv.start), 0);
      const average = intervals.reduce((acc, iv) => acc + iv.price * (iv.end - iv.start), 0) / duration;
      const min = intervals.reduce((a, b) => (b.price < a.price ? b : a));
      const max = intervals.reduce((a, b) => (b.price > a.price ? b : a));
      tiles.price = {
        value: average,
        unit: "€/MWh",
        detail: `min ${fmtPrice(min.price)} at ${fmtWhen(min.start)} · max ${fmtPrice(max.price)} at ${fmtWhen(max.start)}`,
      };
    }

    showTiles(tiles);
  }

  function renderTable(ts) {
    const { pv, wind, production } = payload;
    const columns = [];
    if (hasPvWind()) {
      columns.push(
        ["PV measured", pv.measured],
        ["PV forecast", pv.forecast],
        ["PV capacity", pv.capacity],
        ["Wind measured", wind.measured],
        ["Wind forecast", wind.forecast],
        ["Wind capacity", wind.capacity]
      );
    }
    if (hasProduction()) {
      PRODUCTION_GROUPS.forEach((g) => columns.push([g.name, ts.map((_, i) => sumFields(production, g.fields, i))]));
      columns.push(["All renewables + nuclear", production.allRenewablesAndNuclear]);
      columns.push(["Fossil gas", production.fossilGas], ["Fossil oil", production.fossilOil]);
    }
    if (priceIntervals().length) columns.push(["Day-ahead price", pricesOnGrid(ts), "€/MWh", nf2]);
    const head = `<thead><tr><th>${multiDay ? "Date and time" : "Time"}</th>${columns.map(([n, , unit = "MW"]) => `<th>${n} (${unit})</th>`).join("")}</tr></thead>`;
    // The quarter hours with data: not those of days without any (e.g. after the last day with forecasts)
    const body = ts
      .map((t, i) =>
        columns.some(([, c]) => c[i] != null)
          ? `<tr><td>${fmtWhen(t)}</td>${columns.map(([, c, , nf = nf0]) => `<td>${c[i] == null ? "–" : nf.format(c[i])}</td>`).join("")}</tr>`
          : ""
      )
      .join("");
    $("data-table").innerHTML = head + `<tbody>${body}</tbody>`;
  }

  // ---------- data loading ----------
  function setStatus(text, isError = false, warnings = [], notes = []) {
    $("status").textContent = text;
    $("status").classList.toggle("error", isError);
    const line = (className) => (t) => {
      const el = document.createElement("span");
      el.className = className;
      el.textContent = t;
      $("status").append(el);
    };
    warnings.forEach(line("warning"));
    notes.forEach(line("note"));
  }

  const addDays = (iso, days) => {
    const d = new Date(`${iso}T00:00:00Z`);
    d.setUTCDate(d.getUTCDate() + days);
    return isoDay(d);
  };

  /** The days from start up to and including end, as yyyy-MM-dd */
  function daysOf(start, end) {
    const days = [];
    for (let day = start; day <= end; day = addDays(day, 1)) days.push(day);
    return days;
  }

  async function fetchJson(url) {
    const response = await fetchRetrying(url);
    const json = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(json.error || `${response.status} ${response.statusText}`);
    return json;
  }

  /** fetch, tried again when the request fails without a response: headless Chrome (as used by docs/screenshots.py)
   *  sometimes cancels requests that are made right after the charts are drawn */
  async function fetchRetrying(url, attempts = 3) {
    for (let attempt = 1; ; attempt++) {
      try {
        return await fetch(url);
      } catch (e) {
        if (attempt >= attempts) throw e;
        await new Promise((resolve) => setTimeout(resolve, 200 * attempt));
      }
    }
  }

  /** One day of PV and wind data */
  const fetchDay = (day) => fetchJson(`/api/day?date=${encodeURIComponent(day)}`);
  /** One day of production data */
  const fetchProduction = (day) => fetchJson(`/api/production?date=${encodeURIComponent(day)}`);
  const fetchCrossBorder = (day) => fetchJson(`/api/cross-border?date=${encodeURIComponent(day)}`);

  /** Day-ahead prices for the period, per day (days without prices carry an error) */
  async function fetchPrices(start, end) {
    const response = await fetchRetrying(`/api/prices?start=${encodeURIComponent(start)}&end=${encodeURIComponent(end)}`);
    const json = await response.json().catch(() => ({}));
    if (!response.ok) throw new Error(json.error || `${response.status} ${response.statusText}`);
    return json.days;
  }

  /** Notes about the prices for the status line */
  function priceNotes() {
    if (!prices) return [];
    if (prices.loading) return ["Loading day-ahead prices… (ENTSO-E takes 10 to 20 seconds for days that are not cached)"];
    if (prices.error) return [`Day-ahead prices: ${prices.error}`];
    // Days after tomorrow cannot have prices yet, and the availability timeline shows that: they get no note
    const tomorrow = addDays(today(), 1);
    const missing = prices.days.filter((d) => d.error && d.date <= tomorrow);
    // Grouped by reason
    const byReason = new Map();
    missing.forEach((d) => byReason.set(d.error, [...(byReason.get(d.error) ?? []), d.date]));
    return [...byReason].map(([reason, days]) => `No day-ahead prices for ${dayRanges(days)}: ${reason}`);
  }

  /** The status line of the last load, kept so that it can be redrawn when the prices arrive */
  let lastStatus = null;
  const showStatus = () =>
    lastStatus &&
    setStatus(
      lastStatus.text,
      false,
      [...lastStatus.warnings, ...productionNotes(), ...crossBorderNotes(), ...priceNotes()],
      retrievedNotes()
    );

  /** The server retrieves the days that are still changing at an interval: when the data shown was retrieved */
  function retrievedNotes() {
    const r = payload?.retrieved;
    if (!r) return [];
    const at = (ms) => (isoDay(new Date(ms - new Date(ms).getTimezoneOffset() * 60_000)) === today() ? fmtTime(ms) : `${fmtDate(ms)} ${fmtTime(ms)}`);
    const sources = [
      ["PV and wind", r.pvWind],
      ["production", r.production],
      ["cross-border flows", r.crossBorder],
    ].filter(([, ms]) => ms != null);
    return sources.length ? [`Recent days as retrieved from Elia: ${sources.map(([name, ms]) => `${name} at ${at(ms)}`).join(", ")}`] : [];
  }

  /** The earliest retrieval time of the responses that have one (see retrievedNotes) */
  const earliestRetrieved = (results) => {
    const times = results.filter((r) => r.data?.retrievedAt).map((r) => Date.parse(r.data.retrievedAt));
    return times.length ? Math.min(...times) : null;
  };

  /** Notes about the production data for the status line */
  function productionNotes() {
    if (!payload) return [];
    if (payload.productionLoading) {
      return [`Loading production data… ${payload.productionDone} of ${payload.productionTotal} days (a few seconds per day that is not cached)`];
    }
    const byReason = new Map();
    payload.productionFailed.forEach(({ day, error }) => byReason.set(error, [...(byReason.get(error) ?? []), day]));
    return [...byReason].map(([reason, days]) => `No production data for ${dayRanges(days)}: ${reason}`);
  }

  /** Notes about the cross-border flows for the status line */
  function crossBorderNotes() {
    const cb = payload?.crossBorder;
    if (!cb) return [];
    if (cb.loading) return [`Loading cross-border flows… ${cb.done} of ${cb.total} days`];
    const byReason = new Map();
    cb.failed.forEach(({ day, error }) => byReason.set(error, [...(byReason.get(error) ?? []), day]));
    return [...byReason].map(([reason, days]) => `No cross-border flows for ${dayRanges(days)}: ${reason}`);
  }

  /** Applies fn to all items, at most `limit` at a time; the results are in the order of the items */
  async function mapWithConcurrency(items, limit, fn) {
    const results = new Array(items.length);
    let next = 0;
    const worker = async () => {
      while (next < items.length) {
        const i = next++;
        results[i] = await fn(items[i]);
      }
    };
    await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
    return results;
  }

  /** A period without data: every series has a value per quarter hour of the period, null until its data arrives. The
   *  quarter hours run from midnight to midnight in local time, so a day with a daylight saving time change has 92 or
   *  100 of them. All time charts share this grid, so their data indices match (see chart()). */
  function emptyPayload(start, end) {
    const grid = [];
    const stop = dayStartMs(addDays(end, 1));
    for (let q = dayStartMs(start); q < stop; q += QUARTER_HOUR_MS) grid.push(q);
    const nulls = (keys) => Object.fromEntries(keys.map((k) => [k, grid.map(() => null)]));
    return {
      start,
      end,
      grid,
      gridIndex: new Map(grid.map((q, i) => [q, i])),
      // The day (yyyy-MM-dd) of each quarter hour
      gridDays: grid.map((q) => isoDay(new Date(q - new Date(q).getTimezoneOffset() * 60_000))),
      pv: nulls(PV_WIND_KEYS),
      wind: nulls(WIND_KEYS),
      production: nulls(PRODUCTION_KEYS),
      // The days with production data, and the progress of retrieving it
      productionDays: new Set(),
      productionLoading: false,
      productionDone: 0,
      productionTotal: 0,
      productionFailed: [],
      // Per border and net, in MW (a border without interconnection yet stays null), and the progress of retrieving them
      crossBorder: Object.assign(nulls(CROSS_BORDER_KEYS), { loading: false, done: 0, total: 0, failed: [] }),
      // When the server retrieved the days that are still changing, per source (the earliest of the period), in ms
      retrieved: { pvWind: null, production: null, crossBorder: null },
    };
  }

  /** Puts the columns of a day's response (see DayJson and ProductionJson) on the grid of the period of p */
  function place(p, target, columns, timestamps) {
    timestamps.forEach((s, j) => {
      const i = p.gridIndex.get(Date.parse(s));
      if (i == null) return;
      Object.keys(target).forEach((k) => {
        if (columns[k] && Array.isArray(target[k])) target[k][i] = columns[k][j];
      });
    });
  }

  async function load() {
    applyDateLimits();
    const start = $("date").value;
    const end = $("end-date").value || start;
    if (!start) return;

    if (end < start) return setStatus("The end date is before the start date", true);
    const days = daysOf(start, end);
    if (days.length > MAX_PERIOD_DAYS) return setStatus(`A period can have at most ${MAX_PERIOD_DAYS} days (this one has ${days.length})`, true);

    const url = new URL(window.location.href);
    // The preset is kept as such, so a bookmark always opens the days around the current day
    if (aroundToday) {
      url.searchParams.set("view", "today");
      url.searchParams.delete("date");
      url.searchParams.delete("end");
    } else {
      url.searchParams.delete("view");
      url.searchParams.set("date", start);
      url.searchParams.set("end", end);
    }
    // Earlier versions of the page had checkboxes for these
    url.searchParams.delete("production");
    url.searchParams.delete("prices");
    history.replaceState(null, "", url);

    // Prices are retrieved in one request, alongside the Elia days; they are shown when they arrive
    const id = ++loadId;
    zoomedDay = null;
    zoomed = false;
    prices = PRICES_ENABLED ? { start, end, loading: true } : null;
    lastStatus = null;
    if (prices) {
      fetchPrices(start, end)
        .then((days) => ({ start, end, days }))
        .catch((e) => ({ start, end, error: e.message }))
        .then((result) => {
          if (id !== loadId) return;
          prices = result;
          if (renderedId === id) {
            render();
            showStatus();
          }
        });
    }

    // Only the days a source can have data for are requested: PV and wind (with forecasts) from their start, production
    // from its start up to today. Production data takes 12 requests per day: it is retrieved after PV and wind.
    const pvWindDays = days.filter((day) => day >= PV_WIND_START);
    const productionDays = days.filter((day) => day >= PRODUCTION_START && day <= today());
    const crossBorderDays = days.filter((day) => day >= CROSS_BORDER_START && day <= today());
    const next = emptyPayload(start, end);
    next.productionLoading = productionDays.length > 0;
    next.productionTotal = productionDays.length;
    next.crossBorder.loading = crossBorderDays.length > 0;
    next.crossBorder.total = crossBorderDays.length;
    // Every tile keeps its place while the period loads
    showTilesLoading();

    const submit = $("controls").querySelector("button[type=submit]");
    submit.disabled = true;
    let done = 0;
    const progress = () =>
      setStatus(pvWindDays.length > 1 ? `Loading PV and wind data… ${done} of ${pvWindDays.length} days` : "Loading…");
    progress();
    let results;
    try {
      // A day that cannot be retrieved is skipped with a warning
      results = await mapWithConcurrency(pvWindDays, PARALLELISM, async (day) => {
        try {
          return { day, data: await fetchDay(day) };
        } catch (e) {
          return { day, error: e.message };
        } finally {
          done++;
          progress();
        }
      });
    } finally {
      submit.disabled = false;
    }
    if (id !== loadId) return;

    results.filter((r) => r.data).forEach(({ data }) => {
      place(next, next.pv, data.pv, data.timestamps);
      place(next, next.wind, data.wind, data.timestamps);
    });
    next.retrieved.pvWind = earliestRetrieved(results);
    payload = next;
    renderedId = id;
    showPeriod(start, end);
    showHeading(prices != null);
    multiDay = days.length > 1;
    render();
    const failed = results.filter((r) => r.error);
    // Days of which nothing was measured (yet): the charts show only forecasts
    const forecastOnly = results
      .filter((r) => r.data && r.data.pv.measured.every((v) => v == null) && r.data.wind.measured.every((v) => v == null))
      .map((r) => r.day);
    lastStatus = {
      text:
        (multiDay ? `${fmtLongDate(start)} – ${fmtLongDate(end)}, ${days.length} days` : fmtLongDate(start)) +
        (forecastOnly.length ? ` · forecast only: ${dayRanges(forecastOnly)}` : ""),
      warnings: [...(dateNote ? [dateNote] : []), ...failed.map((r) => `Skipped ${fmtLongDate(r.day)}: ${r.error}`)],
    };
    showStatus();
    dateNote = null;

    // Production and cross-border flows are retrieved at the same time, sharing PARALLELISM requests: the flows take
    // one or two requests to Elia per day, so they do not wait for all production days
    const slots = limiter(PARALLELISM);
    await Promise.all([
      loadProduction(id, next, productionDays, slots),
      loadCrossBorder(id, next, crossBorderDays, slots),
    ]);
  }

  /** Runs tasks, at most `limit` at a time, in the order they were handed over */
  function limiter(limit) {
    let running = 0;
    const waiting = [];
    // A waiting task takes over the slot of the task that ends
    const release = () => (waiting.length ? waiting.shift()() : running--);
    return async (task) => {
      if (running >= limit) await new Promise((resolve) => waiting.push(resolve));
      else running++;
      try {
        return await task();
      } finally {
        release();
      }
    };
  }

  /** Retrieves the production data of the days into next, and shows it when all days are in */
  async function loadProduction(id, next, productionDays, slots) {
    if (!productionDays.length) return;
    const productionResults = await mapWithConcurrency(productionDays, PARALLELISM, async (day) => {
      try {
        return { day, data: await slots(() => fetchProduction(day)) };
      } catch (e) {
        return { day, error: e.message };
      } finally {
        if (id === loadId) {
          next.productionDone++;
          showStatus();
        }
      }
    });
    if (id !== loadId) return;
    productionResults.filter((r) => r.data).forEach(({ day, data }) => {
      place(next, next.production, data.production, data.timestamps);
      next.productionDays.add(day);
    });
    next.productionFailed = productionResults.filter((r) => r.error);
    next.retrieved.production = earliestRetrieved(productionResults);
    next.productionLoading = false;
    render();
    showStatus();
  }

  /** Retrieves the cross-border flows of the days into next, and shows them when all days are in */
  async function loadCrossBorder(id, next, days, slots) {
    if (!days.length) return;
    const cb = next.crossBorder;
    const results = await mapWithConcurrency(days, PARALLELISM, async (day) => {
      try {
        return { day, data: await slots(() => fetchCrossBorder(day)) };
      } catch (e) {
        return { day, error: e.message };
      } finally {
        if (id === loadId) {
          cb.done++;
          showStatus();
        }
      }
    });
    if (id !== loadId) return;
    results.filter((r) => r.data).forEach(({ data }) => place(next, cb, { ...data.flows, net: data.net }, data.timestamps));
    cb.failed = results.filter((r) => r.error);
    next.retrieved.crossBorder = earliestRetrieved(results);
    cb.loading = false;
    render();
    showStatus();
  }

  const today = () => isoDay(new Date(Date.now() - new Date().getTimezoneOffset() * 60_000));

  /** The last day that can be shown: FORECAST_DAYS after today (forecasts only) */
  const maxDate = () => addDays(today(), FORECAST_DAYS);

  /** A note for the next status line, e.g. that the dates were moved */
  let dateNote = null;

  /** Sets the date pickers' limits; dates outside them (e.g. after moving the period) are moved inside */
  function applyDateLimits() {
    const max = maxDate();
    ["date", "end-date"].forEach((id) => {
      $(id).min = EARLIEST_DATE;
      $(id).max = max;
    });
    if ($("end-date").value > max) {
      $("end-date").value = max;
      if ($("date").value > max) $("date").value = max;
      dateNote = `Forecasts reach up to ${FORECAST_DAYS} days ahead: the period was moved to end on ${fmtLongDate(max)}`;
      aroundToday = false;
    }
    if ($("date").value && $("date").value < EARLIEST_DATE) {
      $("date").value = EARLIEST_DATE;
      if ($("end-date").value < EARLIEST_DATE) $("end-date").value = EARLIEST_DATE;
      dateNote = `There is no data before ${fmtLongDate(EARLIEST_DATE)}: the period was moved to start on that day`;
    }
  }

  /** The period shown, e.g. "Thursday 10 December 2026" or "Mon 8 Dec – Sun 14 Dec 2026" */
  function periodLabel(start, end) {
    const date = (iso, options) => new Date(`${iso}T00:00:00`).toLocaleDateString(undefined, options);
    if (start === end) return date(start, { weekday: "long", day: "numeric", month: "long", year: "numeric" });
    const sameYear = start.slice(0, 4) === end.slice(0, 4);
    const short = { weekday: "short", day: "numeric", month: "short" };
    return `${date(start, sameYear ? short : { ...short, year: "numeric" })} – ${date(end, { ...short, year: "numeric" })}`;
  }

  /** The heading and tab title mention pricing when the page shows prices */
  function showHeading(withPrices) {
    const heading = withPrices ? "Belgian electricity generation and pricing" : "Belgian electricity generation";
    $("page-heading").textContent = heading;
    document.title = `${heading} — ${withPrices ? "Elia and ENTSO-E open data" : "Elia open data"}`;
  }

  /** Shows the period after each chart's title and in the compact bar */
  let shownPeriod = "";
  function showPeriod(start, end) {
    const label = periodLabel(start, end);
    shownPeriod = label;
    document.querySelectorAll(".period").forEach((el) => (el.textContent = label));
    $("sticky-period").textContent = label;
  }

  /** The compact bar appears once the options at the top have scrolled out of view */
  function initStickyBar() {
    const bar = $("sticky-bar");
    new IntersectionObserver(([entry]) => {
      const visible = !entry.isIntersecting;
      bar.classList.toggle("visible", visible);
      bar.inert = !visible;
      if (visible) charts["chart-timeline-mini"]?.resize();
    }).observe($("controls"));
    $("sticky-prev").addEventListener("click", () => shiftPeriod(-1));
    $("sticky-next").addEventListener("click", () => shiftPeriod(1));
    $("sticky-top").addEventListener("click", () => {
      window.scrollTo({ top: 0, behavior: "smooth" });
      $("date").focus({ preventScroll: true });
    });
  }

  /** Days (yyyy-MM-dd, ascending) as ranges of consecutive days, e.g. "Thu, 10 Dec – Sat, 12 Dec" */
  function dayRanges(days) {
    const ranges = [];
    days.forEach((day) => {
      const last = ranges[ranges.length - 1];
      if (last && addDays(last[1], 1) === day) last[1] = day;
      else ranges.push([day, day]);
    });
    const fmt = (day) => fmtDate(Date.parse(`${day}T00:00:00`));
    return ranges.map(([a, b]) => (a === b ? fmt(a) : `${fmt(a)} – ${fmt(b)}`)).join(", ");
  }

  /** Days before and after today shown by the -3d/+4d preset */
  const AROUND_TODAY = { before: 3, after: 4 };
  /** The period is the preset around today (until the dates are changed) */
  let aroundToday = false;

  /** Sets the period from 3 days ago to 4 days ahead: the days ahead show forecasts (and prices up to tomorrow) */
  function setAroundToday() {
    applyDateLimits();
    $("date").value = addDays(today(), -AROUND_TODAY.before);
    $("end-date").value = addDays(today(), AROUND_TODAY.after);
    aroundToday = true;
  }

  /** Moves the period by its own length, backwards (-1) or forwards (1) */
  function shiftPeriod(direction) {
    aroundToday = false;
    const start = $("date").value;
    const end = $("end-date").value || start;
    const length = daysOf(start, end).length || 1;
    $("date").value = addDays(start, direction * length);
    $("end-date").value = addDays(end < start ? start : end, direction * length);
    load();
  }

  /** A yyyy-MM-dd date moved by whole months; a day that does not exist in the target month becomes its last day
   *  (31 January + 1 month = 28 or 29 February). With toMonthEnd, the result is the last day of the target month. */
  function addMonths(iso, months, toMonthEnd = false) {
    const [y, m, d] = iso.split("-").map(Number);
    const target = new Date(Date.UTC(y, m - 1 + months, 1));
    const lastDay = new Date(Date.UTC(target.getUTCFullYear(), target.getUTCMonth() + 1, 0)).getUTCDate();
    target.setUTCDate(toMonthEnd ? lastDay : Math.min(d, lastDay));
    return isoDay(target);
  }

  /** Moves the period by whole months (12 = a year): both ends move by the same calendar distance, so the period keeps
   *  its days as much as possible. A period ending on the last day of a month ends on the last day of the target month,
   *  so a whole month stays a whole month. The period is shortened if it would exceed the maximum length. */
  function shiftPeriodMonths(months) {
    aroundToday = false;
    const start = $("date").value;
    const end = $("end-date").value < start ? start : $("end-date").value || start;
    const endIsMonthEnd = addDays(end, 1).endsWith("-01");
    const newStart = addMonths(start, months);
    let newEnd = addMonths(end, months, endIsMonthEnd);
    if (daysOf(newStart, newEnd).length > MAX_PERIOD_DAYS) newEnd = addDays(newStart, MAX_PERIOD_DAYS - 1);
    $("date").value = newStart;
    $("end-date").value = newEnd;
    load();
  }

  function init() {
    const params = new URLSearchParams(window.location.search);
    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    $("date").value = params.get("date") || isoDay(new Date(yesterday.getTime() - yesterday.getTimezoneOffset() * 60_000));
    $("end-date").value = params.get("end") || $("date").value;
    if (params.get("view") === "today") setAroundToday();
    else applyDateLimits();

    // Moving the start date past the end date moves the end date along, keeping a valid period
    $("date").addEventListener("change", () => {
      aroundToday = false;
      if ($("end-date").value < $("date").value) $("end-date").value = $("date").value;
    });
    $("end-date").addEventListener("change", () => (aroundToday = false));
    $("around-today").addEventListener("click", () => {
      setAroundToday();
      load();
    });
    $("controls").addEventListener("submit", (e) => {
      e.preventDefault();
      load();
    });
    $("prev-period").addEventListener("click", () => shiftPeriod(-1));
    $("next-period").addEventListener("click", () => shiftPeriod(1));
    document.querySelectorAll("[data-shift-months]").forEach((button) =>
      button.addEventListener("click", () => shiftPeriodMonths(Number(button.dataset.shiftMonths)))
    );
    initStickyBar();
    window.addEventListener("resize", () => Object.values(charts).forEach((c) => c.resize()));
    document.querySelectorAll(".zoom-reset").forEach((button) => button.addEventListener("click", resetZoom));
    document.addEventListener("keydown", (e) => {
      // Esc closes an open info window first (the browser does that); only the next Esc restores the period
      if (e.key === "Escape" && zoomed && !document.querySelector(".tile-info:popover-open")) resetZoom();
    });
    window.matchMedia("(prefers-color-scheme: dark)").addEventListener("change", render);

    load();
  }

  document.addEventListener("DOMContentLoaded", init);
})();
