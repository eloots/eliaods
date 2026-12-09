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

/* Renders one day of Elia open data with Apache ECharts.
 * Data comes from /api/day (see ChartsController); colours come from CSS custom properties in charts.css. */
(() => {
  "use strict";

  const $ = (id) => document.getElementById(id);
  const cssVar = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

  // Colour follows the entity: PV is always series-1, wind series-2, PV + wind the primary ink.
  // The production stack (bottom to top) and its colour assignment were validated for
  // colour-vision-deficiency separation of adjacent fills in light and dark mode.
  const PRODUCTION_GROUPS = [
    { name: "Nuclear",          color: "--series-4", fields: ["nuclear"] },
    { name: "Wind offshore",    color: "--series-3", fields: ["windOffshore"] },
    { name: "Wind onshore",     color: "--series-2", fields: ["windOnshore"] },
    { name: "Solar",            color: "--series-1", fields: ["solar"] },
    { name: "Other (incl. run-of-river hydro)", color: "--series-8", fields: ["other", "hydroRunOfRiver"] },
    { name: "Biomass & waste",  color: "--series-7", fields: ["biomass", "waste"] },
    { name: "Fossil (gas, oil)", color: "--series-5", fields: ["fossilGas", "fossilOil"] },
    { name: "Storage (pumped hydro, batteries)", color: "--series-6", fields: ["hydroPumpedStorage", "energyStorage"] },
  ];
  const ALL_PRODUCTION_FIELDS = PRODUCTION_GROUPS.flatMap((g) => g.fields);
  const FOSSIL_FIELDS = ["fossilGas", "fossilOil"];

  const charts = {};
  let payload = null;

  // ---------- formatting ----------
  const nf0 = new Intl.NumberFormat(undefined, { maximumFractionDigits: 0 });
  const nf1 = new Intl.NumberFormat(undefined, { minimumFractionDigits: 1, maximumFractionDigits: 1 });
  const fmtMW = (v) => (v == null ? "–" : `${nf0.format(v)} MW`);
  const fmtPct = (v) => (v == null ? "–" : `${nf1.format(v)} %`);
  const fmtTime = (ms) => new Date(ms).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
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
              <b style="font-variant-numeric:tabular-nums">${valueFormatter(p.value[1])}</b></div>`)
          .join("");
        return `<div style="color:${t.muted};margin-bottom:4px">${fmtTime(params[0].value[0])}</div>${rows}`;
      },
    };
  }

  function baseOption(t, { yFormatter, valueFormatter, legend = true }) {
    return {
      animationDuration: 300,
      textStyle: { fontFamily: "system-ui, -apple-system, 'Segoe UI', sans-serif" },
      grid: { left: 8, right: 16, top: legend ? 36 : 12, bottom: 8, containLabel: true },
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
        axisLabel: { color: t.muted, formatter: "{HH}:{mm}", hideOverlap: true },
        splitLine: { show: false },
      },
      yAxis: {
        type: "value",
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
    if (!charts[id]) charts[id] = echarts.init($(id), null, { renderer: "canvas" });
    return charts[id];
  }

  // ---------- rendering ----------
  function render() {
    if (!payload) return;
    const t = theme();
    const ts = payload.timestamps.map((s) => Date.parse(s));
    const { pv, wind, production } = payload;
    const pvColor = cssVar("--series-1");
    const windColor = cssVar("--series-2");

    const mwOpts = { yFormatter: (v) => nf0.format(v), valueFormatter: fmtMW };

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
      return cap > 0 ? ((pv.measured[i] + wind.measured[i]) / cap) * 100 : null;
    });
    chart("chart-loadfactor").setOption(
      {
        ...baseOption(t, { yFormatter: (v) => `${v} %`, valueFormatter: fmtPct }),
        series: [
          line("PV", points(ts, pct(pv.loadFactor)), pvColor),
          line("Wind", points(ts, pct(wind.loadFactor)), windColor),
          line("PV + wind", points(ts, combinedLoadFactor), t.text, { dashed: true }),
        ],
      },
      true
    );

    $("card-renewables-nuclear").hidden = !production;
    $("card-fossil").hidden = !production;
    $("card-production").hidden = !production;
    if (production) {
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

      // Filled areas: a filled legend icon (their outline is the surface colour)
      const productionOption = baseOption(t, mwOpts);
      productionOption.legend = { ...productionOption.legend, icon: "roundRect", itemWidth: 14, itemHeight: 4, itemStyle: {} };
      chart("chart-production").setOption(
        {
          ...productionOption,
          series: PRODUCTION_GROUPS.map((g) => {
            const color = cssVar(g.color);
            return {
              name: g.name,
              type: "line",
              stack: "mix",
              stackStrategy: "samesign",
              data: points(ts, ts.map((_, i) => sumFields(production, g.fields, i))),
              showSymbol: false,
              symbolSize: 8,
              // a thin surface-coloured edge separates adjacent fills
              lineStyle: { width: 1, color: t.surface },
              areaStyle: { color, opacity: 1 },
              itemStyle: { color },
              emphasis: { focus: "series" },
            };
          }),
        },
        true
      );
    }

    renderTiles(ts);
    renderTable(ts);
    Object.values(charts).forEach((c) => c.resize());
  }

  function renderTiles(ts) {
    const { pv, wind, production } = payload;
    const hours = ts.length > 1 ? (ts[1] - ts[0]) / 3_600_000 : 0.25;
    const energyGWh = (arr) => (arr.reduce((acc, v) => acc + (v ?? 0), 0) * hours) / 1000;
    const peak = (arr) =>
      arr.reduce((best, v, i) => (v != null && v > best.value ? { value: v, at: ts[i] } : best), { value: -Infinity });

    const pvWind = add(pv.measured, wind.measured);
    const pvWindGWh = energyGWh(pvWind);
    const tiles = [
      { label: "PV energy", value: energyGWh(pv.measured), detail: `peak ${fmtMW(peak(pv.measured).value)} at ${fmtTime(peak(pv.measured).at)}` },
      { label: "Wind energy", value: energyGWh(wind.measured), detail: `peak ${fmtMW(peak(wind.measured).value)} at ${fmtTime(peak(wind.measured).at)}` },
      { label: "PV + wind energy", value: pvWindGWh, detail: `forecast ${nf1.format(energyGWh(add(pv.forecast, wind.forecast)))} GWh` },
    ];
    if (production) {
      const total = ts.map((_, i) => sumFields(production, ALL_PRODUCTION_FIELDS, i));
      const totalGWh = energyGWh(total);
      // Shares are computed over the quarter hours for which production data is available
      const gaps = total.filter((v) => v == null).length;
      const pvWindWithProductionGWh = energyGWh(pvWind.map((v, i) => (total[i] == null ? null : v)));
      const shares = `PV + wind ${nf1.format((pvWindWithProductionGWh / totalGWh) * 100)} % · nuclear ${nf1.format((energyGWh(production.nuclear) / totalGWh) * 100)} %`;
      tiles.push({
        label: "Total production",
        value: totalGWh,
        detail: gaps ? `${shares} · ${gaps} quarter hour${gaps > 1 ? "s" : ""} without data` : shares,
      });
    }

    $("tiles").replaceChildren(
      ...tiles.map(({ label, value, detail }) => {
        const el = document.createElement("div");
        el.className = "tile";
        el.innerHTML = `<div class="label"></div><div class="value"></div><div class="detail"></div>`;
        el.querySelector(".label").textContent = label;
        el.querySelector(".value").textContent = nf1.format(value);
        el.querySelector(".value").insertAdjacentHTML("beforeend", '<span class="unit">GWh</span>');
        el.querySelector(".detail").textContent = detail;
        return el;
      })
    );
  }

  function renderTable(ts) {
    const { pv, wind, production } = payload;
    const columns = [
      ["PV measured", pv.measured],
      ["PV forecast", pv.forecast],
      ["PV capacity", pv.capacity],
      ["Wind measured", wind.measured],
      ["Wind forecast", wind.forecast],
      ["Wind capacity", wind.capacity],
    ];
    if (production) {
      PRODUCTION_GROUPS.forEach((g) => columns.push([g.name, ts.map((_, i) => sumFields(production, g.fields, i))]));
      columns.push(["All renewables + nuclear", production.allRenewablesAndNuclear]);
      columns.push(["Fossil gas", production.fossilGas], ["Fossil oil", production.fossilOil]);
    }
    const head = `<thead><tr><th>Time</th>${columns.map(([n]) => `<th>${n} (MW)</th>`).join("")}</tr></thead>`;
    const body = ts
      .map((t, i) => `<tr><td>${fmtTime(t)}</td>${columns.map(([, c]) => `<td>${c[i] == null ? "–" : nf0.format(c[i])}</td>`).join("")}</tr>`)
      .join("");
    $("data-table").innerHTML = head + `<tbody>${body}</tbody>`;
  }

  // ---------- data loading ----------
  function setStatus(text, isError = false) {
    $("status").textContent = text;
    $("status").classList.toggle("error", isError);
  }

  async function load() {
    const date = $("date").value;
    const production = $("production").checked;
    if (!date) return;

    const url = new URL(window.location.href);
    url.searchParams.set("date", date);
    url.searchParams.set("production", production);
    history.replaceState(null, "", url);

    const submit = $("controls").querySelector("button[type=submit]");
    submit.disabled = true;
    setStatus(production ? "Loading… (production data takes a few seconds)" : "Loading…");
    try {
      const response = await fetch(`/api/day?date=${encodeURIComponent(date)}&production=${production}`);
      const json = await response.json();
      if (!response.ok) throw new Error(json.error || response.statusText);
      payload = json;
      render();
      setStatus(`${new Date(date).toLocaleDateString(undefined, { weekday: "long", year: "numeric", month: "long", day: "numeric" })} — ${json.timestamps.length} samples`);
    } catch (e) {
      setStatus(e.message, true);
    } finally {
      submit.disabled = false;
    }
  }

  function shiftDay(days) {
    const d = new Date($("date").value || Date.now());
    d.setUTCDate(d.getUTCDate() + days);
    $("date").value = isoDay(d);
    load();
  }

  function init() {
    const params = new URLSearchParams(window.location.search);
    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    $("date").value = params.get("date") || isoDay(new Date(yesterday.getTime() - yesterday.getTimezoneOffset() * 60_000));
    $("date").max = isoDay(new Date());
    if (params.has("production")) $("production").checked = params.get("production") === "true";

    $("controls").addEventListener("submit", (e) => {
      e.preventDefault();
      load();
    });
    $("prev-day").addEventListener("click", () => shiftDay(-1));
    $("next-day").addEventListener("click", () => shiftDay(1));
    window.addEventListener("resize", () => Object.values(charts).forEach((c) => c.resize()));
    window.matchMedia("(prefers-color-scheme: dark)").addEventListener("change", render);

    load();
  }

  document.addEventListener("DOMContentLoaded", init);
})();
