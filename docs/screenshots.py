"""Screenshots of the eliaods web app for the README (docs/images), taken with headless Chrome through the DevTools
protocol; only the Python standard library is needed.

Start the web application with prices (ENTSOE_API_KEY set), e.g. on port 9000 with `sbt web/run`, then:

    python3 docs/screenshots.py http://localhost:9000 docs/images

Chrome is expected at its macOS location; set CHROME to use another one.
"""
import base64, json, os, socket, struct, subprocess, sys, tempfile, time, urllib.request

CHROME = os.environ.get("CHROME", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")
PORT = 9334
BASE, OUT = sys.argv[1].rstrip("/"), sys.argv[2]


class Page:
    def __init__(self, ws_url):
        host, rest = ws_url[len("ws://"):].split("/", 1)
        h, p = host.split(":")
        self.s = socket.create_connection((h, int(p)))
        key = base64.b64encode(os.urandom(16)).decode()
        self.s.sendall((f"GET /{rest} HTTP/1.1\r\nHost: {host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            buf += self.s.recv(1)
        self.id = 0

    def _recvn(self, n):
        b = b""
        while len(b) < n:
            b += self.s.recv(n - len(b))
        return b

    def _recv(self):
        out = b""
        while True:
            b0, b1 = self._recvn(2)
            n = b1 & 0x7F
            if n == 126: n = struct.unpack(">H", self._recvn(2))[0]
            elif n == 127: n = struct.unpack(">Q", self._recvn(8))[0]
            out += self._recvn(n)
            if b0 & 0x80:
                return out.decode()

    def send(self, method, **params):
        self.id += 1
        data = json.dumps({"id": self.id, "method": method, "params": params}).encode()
        n = len(data)
        hdr = bytes([0x81]) + (bytes([0x80 | n]) if n < 126 else
                               bytes([0x80 | 126]) + struct.pack(">H", n) if n < 65536 else
                               bytes([0x80 | 127]) + struct.pack(">Q", n))
        mask = os.urandom(4)
        self.s.sendall(hdr + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))
        while True:
            msg = json.loads(self._recv())
            if msg.get("id") == self.id:
                if "error" in msg:
                    raise RuntimeError(msg["error"])
                return msg["result"]

    def js(self, expr):
        r = self.send("Runtime.evaluate", expression=expr, returnByValue=True, awaitPromise=True)
        if "exceptionDetails" in r:
            raise RuntimeError(r["exceptionDetails"])
        return r["result"].get("value")

    def open(self, path, ready):
        self.send("Page.navigate", url=BASE + path)
        for _ in range(240):
            time.sleep(0.5)
            if self.js(ready):
                time.sleep(1.0)  # chart animations
                return
        raise RuntimeError(f"{path} did not get ready")

    def mouse(self, x, y, click=False):
        self.send("Input.dispatchMouseEvent", type="mouseMoved", x=x, y=y)
        if click:
            for t in ("mousePressed", "mouseReleased"):
                self.send("Input.dispatchMouseEvent", type=t, x=x, y=y, button="left", clickCount=1)

    def _save(self, name, clip):
        data = self.send("Page.captureScreenshot", format="png", clip=clip, captureBeyondViewport=True)["data"]
        path = os.path.join(OUT, name)
        with open(path, "wb") as f:
            f.write(base64.b64decode(data))
        print(path, os.path.getsize(path) // 1024, "KiB")

    def shot(self, name, selectors, pad=12):
        """A screenshot of the page parts matching the CSS selectors; a chart stands for its card"""
        clip = self.js("""(() => {
          const rs = %s.map((s) => { const el = document.querySelector(s); return (el.closest('figure') || el).getBoundingClientRect(); });
          const pad = %d, left = Math.min(...rs.map((r) => r.left)) - pad, top = Math.min(...rs.map((r) => r.top)) - pad;
          return {x: left + window.scrollX, y: top + window.scrollY,
                  width: Math.max(...rs.map((r) => r.right)) + pad - left, height: Math.max(...rs.map((r) => r.bottom)) + pad - top,
                  scale: 1}; })()""" % (json.dumps(selectors), pad))
        self._save(name, clip)

    def viewport_shot(self, name, height):
        """A screenshot of the top of the window as it is (e.g. with the sticky bar)"""
        clip = self.js("({x: 0, y: window.scrollY, width: window.innerWidth, height: %d, scale: 1})" % height)
        self._save(name, clip)

    def hover_chart(self, chart_id, when, y_value):
        """Moves the mouse to a time and value in a time chart (scrolled into view)"""
        self.js(f"document.getElementById('{chart_id}').scrollIntoView({{block: 'center'}})")
        time.sleep(0.5)
        x, y = self.js(f"""(() => {{ const el = document.getElementById('{chart_id}'); const r = el.getBoundingClientRect();
          const [x, y] = echarts.getInstanceByDom(el).convertToPixel({{gridIndex: 0}}, [Date.parse('{when}'), {y_value}]);
          return [r.left + x, r.top + y]; }})()""")
        self.mouse(x, y)
        time.sleep(1.0)


# All sources are shown: production data and prices arrive after PV and wind, and the status line names what is loading
LOADED = """(() => { const status = document.getElementById('status').textContent;
  return status.length > 0 && !/Loading/.test(status)
    && !document.querySelector('#controls button[type=submit]').disabled; })()"""


STATS_READY = """(() => { const el = document.getElementById('chart-price-stats');
  const i = el && echarts.getInstanceByDom(el);
  return !!(i && !document.getElementById('card-price-stats').hidden && i.getOption().xAxis[0].data.length
            && %s); })()""" % LOADED


def stats_column(page, index):
    """Viewport coordinates of a day's column in the daily price statistics, below its bar"""
    return page.js(f"""(() => {{ const el = document.getElementById('chart-price-stats');
      const r = el.getBoundingClientRect();
      const [x, y] = echarts.getInstanceByDom(el).convertToPixel({{gridIndex: 0}}, [{index}, 5]);
      return [r.left + x, r.top + y]; }})()""")


profile = tempfile.mkdtemp(prefix="eliaods-screens-")
chrome = subprocess.Popen([CHROME, "--headless=new", f"--remote-debugging-port={PORT}", f"--user-data-dir={profile}",
                           "--hide-scrollbars", "about:blank"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    for _ in range(50):
        try:
            tabs = json.load(urllib.request.urlopen(f"http://127.0.0.1:{PORT}/json"))
            break
        except OSError:
            time.sleep(0.2)
    page = Page(next(t for t in tabs if t["type"] == "page")["webSocketDebuggerUrl"])
    page.send("Page.enable")
    page.send("Emulation.setDeviceMetricsOverride", width=1400, height=2000, deviceScaleFactor=2, mobile=False)
    page.send("Emulation.setEmulatedMedia", features=[{"name": "prefers-color-scheme", "value": "light"}])

    week = "/?date=2025-12-09&end=2025-12-16"

    # The page: heading, period controls, status, tiles and the first charts
    page.open(week, STATS_READY)
    page.js("window.scrollTo(0, 0)")
    page.mouse(5, 5)
    time.sleep(0.5)
    page.shot("overview.png", [".page-header", "#tiles", "#chart-pv", "#chart-wind"], pad=16)

    # The production mix, stacked by fuel type
    page.shot("production-mix.png", ["#chart-production"])

    # Hovering a chart shows the time line, and a tooltip, in all time charts
    page.hover_chart("chart-pv", "2025-12-13T13:00:00", 300)
    page.shot("linked-time.png", ["#chart-pv", "#chart-wind", "#chart-agregate", "#chart-loadfactor"])
    page.mouse(5, 5)

    # The compact bar at the top of the window once the options have scrolled out of view
    # (a window of usual height, so the page can scroll that far)
    page.send("Emulation.setDeviceMetricsOverride", width=1400, height=900, deviceScaleFactor=2, mobile=False)
    time.sleep(0.5)
    page.js("""(() => { const card = document.getElementById('chart-agregate').closest('figure');
      window.scrollTo(0, card.getBoundingClientRect().top + window.scrollY - 64); })()""")
    time.sleep(1.0)
    page.viewport_shot("sticky-bar.png", 300)
    page.send("Emulation.setDeviceMetricsOverride", width=1400, height=2000, deviceScaleFactor=2, mobile=False)
    time.sleep(0.5)

    # Focus on a day: the price charts of a week, then with Saturday picked
    page.js("window.scrollTo(0, 0)")
    time.sleep(0.5)
    page.js("document.getElementById('card-price-stats').scrollIntoView({block: 'center'})")
    time.sleep(0.5)
    page.mouse(5, 5)
    time.sleep(0.5)
    page.shot("zoom-period.png", ["#chart-prices", "#chart-price-stats"])
    x, y = stats_column(page, 4)
    page.mouse(x, y, click=True)
    time.sleep(1.2)
    page.mouse(5, 5)
    time.sleep(0.8)
    page.shot("zoom-day.png", ["#chart-prices", "#chart-price-stats"])

    # The cross-border flows of that day per quarter hour, and per day for the week, with the day highlighted
    page.js("document.getElementById('card-cross-border-flows').scrollIntoView({block: 'start'})")
    time.sleep(0.8)
    page.mouse(5, 5)
    time.sleep(0.5)
    page.shot("cross-border.png", ["#chart-cross-border-flows", "#chart-cross-border"])

    # From three days ago to four days ahead: forecasts for the days to come, and where each source ends
    page.open("/?view=today", LOADED)
    page.js("window.scrollTo(0, 0)")
    page.mouse(5, 5)
    time.sleep(0.5)
    page.shot("availability.png", ["#chart-timeline"])
    page.shot("forecast.png", ["#controls", "#chart-pv", "#chart-wind"], pad=16)
finally:
    chrome.terminate()
