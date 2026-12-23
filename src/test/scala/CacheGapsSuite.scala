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

import java.nio.file.{Files, Path}

import scala.util.Success

import org.eloots.eliaods.*
import org.joda.time.{DateTime, LocalDate}

class CacheGapsSuite extends munit.FunSuite:

   /** A directory with the cache and one for the scratch cache */
   private val dirs = FunFixture[(Path, Path)](
     setup = _ =>
        val dir = Files.createTempDirectory("eliaods-cache-gaps-test")
        (Files.createDirectory(dir.resolve("cache")), Files.createDirectory(dir.resolve("scratch")))
     ,
     teardown =
        (cache, _) => Files.walk(cache.getParent).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

   private val day = LocalDate.parse("2026-12-07")
   private val today = day.plusDays(16)
   private val start = day.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)

   private def caches(dir: Path) = CacheGaps.Caches(EliaCache(Success(dir)), PriceCache(Success(dir)))

   private val production: EliaProductionDataElements = (
     eliaProductionBiomass = 1.0,
     eliaProductionEnergyStorage = -2.0,
     eliaProductionNuclear = 3.0,
     eliaProductionWindOffshore = 4.0,
     eliaProductionWindOnshore = 5.0,
     eliaProductionFossilGas = 6.0,
     eliaProductionFossilOil = 7.0,
     eliaProductionHydroPumpedStorage = 8.0,
     eliaProductionHydroRunOfRiverAndPoundage = 9.0,
     eliaProductionOther = 10.0,
     eliaProductionWaste = 11.0,
     eliaProductionSolar = 12.0,
     eliaProductionAllRenewables = 13.0,
     eliaProductionAllRenewablesAndNuclear = 14.0)

   /** A day with production; `pv` and `production` per quarter hour: NaN or None where Elia has none */
   private def data(pv: Int => Double, withProduction: Int => Boolean): EliaAgregateData =
      (0 until 96).map { i =>
         val ts = DateTime.parse(IsoNoMillis.print(start.plusMinutes(15 * i)))
         val pvSample: EliaPVDataElements = (
           PVMeasured = pv(i),
           PVMostRecentForecast = if i >= 32 && i < 68 then 100.0 else 0.0,
           PVMonitoredCapacity = 10000.0,
           PVLoadFactor = pv(i) / 10000.0)
         val wind: EliaWindDataElements = (
           windMeasured = 500.0,
           windMeasuredOffshore = 300.0,
           windMeasuredOnshore = 200.0,
           windMostRecentForecast = 450.0,
           windMonitoredCapacity = 6000.0,
           windLoadFactor = 500.0 / 6000.0)
         ts -> ((pvSample, wind, Option.when(withProduction(i))(production)))
      }.toMap

   private val pvWind = CacheGaps.PVWind("Belgium", parallelism = 1, today)

   /** PV and wind with production as `pvWind`, but retrieving the day again gives `again` */
   private def retrievedAgain(again: EliaAgregateData) = new CacheGaps.Kind:
      val name = pvWind.name
      val origin = "the test"
      def file(caches: CacheGaps.Caches, day: LocalDate) = pvWind.file(caches, day)
      def gaps(caches: CacheGaps.Caches, day: LocalDate) = pvWind.gaps(caches, day)
      def fetch(from: CacheGaps.Caches, into: CacheGaps.Caches, days: Vector[LocalDate]) =
         days.map(d => d -> into.elia.write(d, "Belgium", again, withProduction = true))

   test("a day with production is only complete with production for every quarter hour") {
      val complete = data(_ => 1.0, _ => true)
      val withHole = data(_ => 1.0, i => i < 48 || i >= 52)
      assert(EliaCache.isComplete(day, withHole, today.minusDays(14)), "without production")
      assert(EliaCache.isComplete(day, complete, today.minusDays(14), withProduction = true))
      assert(!EliaCache.isComplete(day, withHole, today.minusDays(14), withProduction = true))
      assert(
        EliaCache.isComplete(day, withHole, today, withProduction = true),
        "a permanent gap in an older day's production data")
   }

   dirs.test("gaps in production and daytime PV are found; PV missing at night is not a gap") { (dir, _) =>
      val c = caches(dir)
      val pv = (i: Int) => if i == 95 || i == 40 then Double.NaN else 1.0
      c.elia.write(day, "Belgium", data(pv, i => i < 48 || i >= 52), withProduction = true)
      val gaps = pvWind.gaps(c, day)
      assertEquals(gaps.map(_.what).distinct, Vector("PV", "production"))
      assertEquals(
        CacheGaps.describe(gaps),
        "PV at 10:00–10:15 (1 quarter hour); production at 12:00–13:00 (4 quarter hours)")
   }

   dirs.test("a file that cannot be read is a gap") { (dir, _) =>
      val c = caches(dir)
      val file = pvWind.file(c, day).get
      Files.createDirectories(file.getParent)
      Files.writeString(file, "{")
      assertEquals(CacheGaps.describe(pvWind.gaps(c, day)), "the file cannot be read")
   }

   dirs.test("a day retrieved again without gaps replaces the cached day") { (dir, scratch) =>
      val c = caches(dir)
      c.elia.write(day, "Belgium", data(_ => 1.0, _ < 90), withProduction = true)
      val lines = Vector.newBuilder[String]
      val results = CacheGaps.run(Vector(retrievedAgain(data(_ => 1.0, _ => true))), c, scratch, None, None, lines += _)
      assertEquals(results.flatMap(_.outcomes.map(_._3)), Vector(CacheGaps.Outcome.Filled))
      assertEquals(pvWind.gaps(c, day), Vector.empty)
      assertEquals(
        lines.result(),
        Vector(
          "PV, wind and production: 1 days in the cache, 1 with gaps",
          "  Gap detected on 2026-12-07: production at 22:30–24:00 (6 quarter hours)",
          "  2026-12-07: gap filled: retrieved again from the test, no gaps left"))
   }

   dirs.test("a day retrieved again with more gaps does not replace the cached day") { (dir, scratch) =>
      val c = caches(dir)
      c.elia.write(day, "Belgium", data(_ => 1.0, _ < 95), withProduction = true)
      val results =
         CacheGaps.run(Vector(retrievedAgain(data(_ => 1.0, _ < 90))), c, scratch, None, None, _ => ())
      assertEquals(
        results.flatMap(_.outcomes.map(_._3)),
        Vector(CacheGaps.Outcome.NotFilled("the test has no more data for it")))
      assertEquals(pvWind.gaps(c, day).size, 1)
   }

   dirs.test("the period limits the days scanned") { (dir, scratch) =>
      val c = caches(dir)
      c.elia.write(day, "Belgium", data(_ => 1.0, _ < 95), withProduction = true)
      val results = CacheGaps.run(
        Vector(retrievedAgain(data(_ => 1.0, _ => true))),
        c,
        scratch,
        Some(day.plusDays(1)),
        None,
        _ => ())
      assertEquals(results.map(r => (r.days, r.outcomes.size)), Vector((0, 0)))
   }

   dirs.test("on the day daylight saving time ends, times have their offset") { (dir, _) =>
      val c = caches(dir)
      val autumn = LocalDate.parse("2021-10-31")
      val first = autumn.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      val flows: CrossBorder.Data = (0 until 100).map { i =>
         val all = CrossBorder.Border.values.map(_ -> 100.0).toMap
         first.plusMinutes(15 * i) -> (if i >= 8 && i < 12 then all.updated(CrossBorder.Border.France, Double.NaN)
                                       else all)
      }.toMap
      c.elia.writeCrossBorder(autumn, flows)
      val kind = CacheGaps.CrossBorderFlows(parallelism = 1, today)
      assertEquals(
        CacheGaps.describe(kind.gaps(c, autumn)),
        "flow with France at 02:00+02:00–02:00+01:00 (4 quarter hours)")
   }

   dirs.test("a cross-border flow missing for a border that existed is a gap") { (dir, _) =>
      val c = caches(dir)
      val flows: CrossBorder.Data = (0 until 96).map { i =>
         val all = CrossBorder.Border.values.map(_ -> 100.0).toMap
         start.plusMinutes(15 * i) -> (if i == 0 then all - CrossBorder.Border.Germany else all)
      }.toMap
      c.elia.writeCrossBorder(day, flows)
      val kind = CacheGaps.CrossBorderFlows(parallelism = 1, today)
      assertEquals(CacheGaps.describe(kind.gaps(c, day)), "flow with Germany at 00:00–00:15 (1 quarter hour)")
   }

   dirs.test("a missing price is a gap") { (dir, _) =>
      val c = caches(dir)
      val first = DayAheadPrices.dayStart(day)
      val prices = DayAheadPrices.DayPrices(day, 60, Vector.tabulate(24)(i => first.plusHours(i) -> 50.0))
      c.prices.write(prices.copy(prices = prices.prices.patch(5, Nil, 1)))
      val kind = CacheGaps.Prices(apiKey = None)
      assertEquals(CacheGaps.describe(kind.gaps(c, day)), "price at 05:00–06:00 (1 period of 60 minutes)")
      assertEquals(CacheGaps.cachedDays(kind, c), Vector(day))
   }
