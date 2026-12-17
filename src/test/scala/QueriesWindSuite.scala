import org.joda.time.DateTime

import org.eloots.eliaods.*

class QueriesWindSuite extends munit.FunSuite:

   private val ts = "2026-12-17T06:00:00+01:00"

   private def row(part: String, measured: Double, count: Int, capacity: ujson.Value): ujson.Value =
      ujson.Obj(
        "datetime" -> ts,
        "offshoreonshore" -> part,
        "windMeasured" -> measured,
        "windMeasuredCount" -> count,
        "windMonitoredCapacity" -> capacity,
        "windMostRecentForecast" -> 10.0)

   private def sample(rows: ujson.Value*): EliaWindDataElements =
      QueriesWind.fromRows(rows.toVector)(DateTime.parse(ts))

   test("offshore and onshore wind are kept apart and added up") {
      val wind = sample(row("Offshore", 100.0, 1, 2000.0), row("Onshore", 300.0, 4, 3000.0))
      assertEquals(wind.windMeasuredOffshore, 100.0)
      assertEquals(wind.windMeasuredOnshore, 300.0)
      assertEquals(wind.windMeasured, 400.0)
      assertEquals(wind.windMostRecentForecast, 20.0)
      assertEquals(wind.windMonitoredCapacity, 5000.0)
      assertEquals(wind.windLoadFactor, 0.08)
   }

   test("a part without measurements is not available, and left out of the total") {
      val wind = sample(row("Offshore", 0.0, 0, ujson.Null), row("Onshore", 300.0, 4, 3000.0))
      assert(wind.windMeasuredOffshore.isNaN)
      assertEquals(wind.windMeasured, 300.0)
      assertEquals(wind.windMonitoredCapacity, 3000.0)
   }

   test("without any measurement, the total is not available either") {
      val wind = sample(row("Offshore", 0.0, 0, 2000.0), row("Onshore", 0.0, 0, 3000.0))
      assert(wind.windMeasured.isNaN)
      assert(wind.windMeasuredOnshore.isNaN)
   }
