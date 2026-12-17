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

class EliaCacheSuite extends munit.FunSuite:

   private val tempDir = FunFixture[Path](
     setup = _ => Files.createTempDirectory("eliaods-cache-test"),
     teardown = dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

   private val day = LocalDate.parse("2026-10-25") // daylight saving time ends: 100 quarter hours

   private def sampleData(date: LocalDate, withProduction: Boolean): EliaAgregateData =
      val start = date.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      (0 until EliaCache.expectedSamples(date)).map { i =>
         // Parsed back from its ISO representation, like the timestamps in Elia's responses
         val ts = DateTime.parse(IsoNoMillis.print(start.plusMinutes(15 * i).withZone(EliaCache.BelgianTimeZone)))
         val pv: EliaPVDataElements = (
           PVMeasured = i.toDouble,
           PVMostRecentForecast = i + 0.5,
           PVMonitoredCapacity = 1000.0,
           PVLoadFactor = i / 1000.0)
         val wind: EliaWindDataElements =
            (
              windMeasured = 0.0,
              windMeasuredOffshore = 2.0,
              windMeasuredOnshore = 3.0,
              windMostRecentForecast = 1.25,
              windMonitoredCapacity = 6000.0,
              windLoadFactor = 0.0)
         val production: Option[EliaProductionDataElements] =
            if withProduction then
               Some(
                 (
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
                   eliaProductionAllRenewablesAndNuclear = 14.0))
            else None
         ts -> ((pv, wind, production))
      }.toMap

   /** NaN != NaN, so compare the printed representation */
   private def assertSameData(obtained: Option[EliaAgregateData], expected: EliaAgregateData)(using munit.Location) =
      assertEquals(
        obtained.map(_.toVector.sortBy(_._1).map(_.toString)),
        Some(expected.toVector.sortBy(_._1).map(_.toString)))

   test("expected samples per day account for daylight saving time") {
      assertEquals(EliaCache.expectedSamples(LocalDate.parse("2026-03-29")), 92)
      assertEquals(EliaCache.expectedSamples(LocalDate.parse("2026-10-25")), 100)
      assertEquals(EliaCache.expectedSamples(LocalDate.parse("2026-12-08")), 96)
   }

   test("only days that ended at least a day ago and have all samples are complete") {
      val data = sampleData(day, withProduction = false)
      assert(EliaCache.isComplete(day, data, today = day.plusDays(2)))
      assert(!EliaCache.isComplete(day, data, today = day), "today is never complete")
      assert(!EliaCache.isComplete(day, data, today = day.plusDays(1)), "yesterday may still be completed by Elia")
      assert(!EliaCache.isComplete(day, data.tail, today = day.plusDays(2)), "a missing sample")
      assert(!EliaCache.isComplete(day, Map.empty, today = day.plusDays(2)))
   }

   tempDir.test("data with production round-trips and also serves requests without production") { dir =>
      val cache = EliaCache(Success(dir))
      val data = sampleData(day, withProduction = true)
      assertEquals(cache.write(day, "Belgium", data, withProduction = true), Success(()))

      assertSameData(cache.read(day, "Belgium", withProduction = true), data)
      assertSameData(
        cache.read(day, "Belgium", withProduction = false),
        data.map((ts, s) => ts -> ((s.eliaPVDataElement, s.eliaWindDataElement, None))))
      assertEquals(cache.read(day.plusDays(1), "Belgium", withProduction = false), None)
      assertEquals(cache.read(day, "Flanders", withProduction = false), None)
   }

   tempDir.test("data without production does not serve requests with production") { dir =>
      val cache = EliaCache(Success(dir))
      val data = sampleData(day, withProduction = false)
      assertEquals(cache.write(day, "Belgium", data, withProduction = false), Success(()))

      assertSameData(cache.read(day, "Belgium", withProduction = false), data)
      assertEquals(cache.read(day, "Belgium", withProduction = true), None)
   }

   tempDir.test("an unreadable cache file is a cache miss") { dir =>
      val cache = EliaCache(Success(dir))
      val file = cache.file(day, "Belgium").get
      Files.createDirectories(file.getParent)
      Files.writeString(file, """{"samples": [{"datetime": "not a date"}]}""")
      assertEquals(cache.read(day, "Belgium", withProduction = false), None)
   }

   test("a cache without directory is always a miss") {
      val cache = EliaCache(scala.util.Failure(RuntimeException("no home directory")))
      assertEquals(cache.read(day, "Belgium", withProduction = false), None)
      assert(cache.write(day, "Belgium", sampleData(day, withProduction = false), withProduction = false).isFailure)
   }

   /** Production data without samples at the given indices, as for a gap in Elia's production data */
   private def withProductionGaps(data: EliaAgregateData, gaps: Set[Int]): EliaAgregateData =
      data.toVector
         .sortBy(_._1)
         .zipWithIndex
         .map { case ((ts, s), i) =>
            ts -> (if gaps(i) then (s.eliaPVDataElement, s.eliaWindDataElement, None) else s)
         }
         .toMap

   tempDir.test("data with gaps in the production data round-trips and serves requests with production") { dir =>
      val cache = EliaCache(Success(dir))
      val data = withProductionGaps(sampleData(day, withProduction = true), Set(40, 41))
      assertEquals(cache.write(day, "Belgium", data, withProduction = true), Success(()))

      assertSameData(cache.read(day, "Belgium", withProduction = true), data)
   }

   test("samples without production data are kept and reported as nan") {
      val all = sampleData(day, withProduction = true)
      val pv: EliaPVData = all.map((ts, s) => ts -> s.eliaPVDataElement)
      val wind: EliaWindData = all.map((ts, s) => ts -> s.eliaWindDataElement)
      val sortedTimes = all.keySet.toVector.sorted
      val production: EliaProductionData =
         all.collect { case (ts, s) if ts != sortedTimes(40) => ts -> s.eliaProductionElementsO.get }

      assertEquals(EliaData.checkConsistency(Success(pv), Success(wind), Some(Success(production))), Success(()))
      val merged = EliaData.mergeData(Success(pv), Success(wind), Some(Success(production))).get
      assertEquals(merged.size, all.size)
      assertEquals(merged(sortedTimes(40)).eliaProductionElementsO, None)

      val csv = QueriesAgregate.formatResultsAgregate(merged, noHeader = false, addProductionData = true)
      val columns = csv.head.split(";").length
      assert(csv.forall(_.split(";").length == columns), "every row has all columns")
      assert(csv(41).endsWith(Vector.fill(14)("nan").mkString(";", ";", "")), csv(41))
      assert(!csv(40).contains("nan"), csv(40))
   }

   test("production data without any sample of the day is an error") {
      val all = sampleData(day, withProduction = false)
      val pv: EliaPVData = all.map((ts, s) => ts -> s.eliaPVDataElement)
      val wind: EliaWindData = all.map((ts, s) => ts -> s.eliaWindDataElement)
      assert(EliaData.checkConsistency(Success(pv), Success(wind), Some(Success(Map.empty))).isFailure)
   }

   /** Data of which the PV and wind measurements of the given samples were not published (NaN) */
   private def withoutMeasurements(data: EliaAgregateData, missing: Set[Int]): EliaAgregateData =
      data.toVector
         .sortBy(_._1)
         .zipWithIndex
         .map { case ((ts, s), i) =>
            if missing(i) then
               val pv = s.eliaPVDataElement
               val wind = s.eliaWindDataElement
               ts -> ((
                 (pv.PVMeasured * Double.NaN, pv.PVMostRecentForecast, pv.PVMonitoredCapacity, Double.NaN),
                 (
                   Double.NaN,
                   Double.NaN,
                   Double.NaN,
                   wind.windMostRecentForecast,
                   wind.windMonitoredCapacity,
                   Double.NaN),
                 s.eliaProductionElementsO))
            else ts -> s
         }
         .toMap

   test("a recent day with measurements that were not published is not complete") {
      val data = withoutMeasurements(sampleData(day, withProduction = false), Set(99))
      assert(!EliaCache.isComplete(day, data, today = day.plusDays(2)))
      assert(!EliaCache.isComplete(day, data, today = day.plusDays(EliaCache.MeasurementSettleDays)))
   }

   test("an older day with measurements that were never published is complete: the gap is permanent") {
      val data = withoutMeasurements(sampleData(day, withProduction = false), Set(99))
      assert(EliaCache.isComplete(day, data, today = day.plusDays(EliaCache.MeasurementSettleDays + 1)))
      assert(!EliaCache.isComplete(day, data.tail, today = day.plusDays(30)), "a missing sample")
   }

   tempDir.test("measurements that were not published round-trip as NaN") { dir =>
      val cache = EliaCache(Success(dir))
      val data = withoutMeasurements(sampleData(day, withProduction = true), Set(0, 50))
      assertEquals(cache.write(day, "Belgium", data, withProduction = true), Success(()))
      assert(Files.readString(cache.file(day, "Belgium").get).contains("null"), "stored as JSON null")
      assertSameData(cache.read(day, "Belgium", withProduction = true), data)
   }

   test("measurements that were not published are reported as nan") {
      val data = withoutMeasurements(sampleData(day, withProduction = false), Set(1))
      val csv = QueriesAgregate.formatResultsAgregate(data, noHeader = true, addProductionData = false)
      val columns = csv.head.split(";")
      val missing = csv(1).split(";")
      assertEquals(missing.length, columns.length)
      // PV measured, PV load factor, wind measured, wind load factor, PV + wind measured and load factor
      assertEquals(Vector(2, 5, 6, 9, 10, 13).map(missing(_)), Vector.fill(6)("nan"))
      assertEquals(missing(3), "1.5", "the forecast is still reported")
      assert(!csv.head.contains("nan"), csv.head)
   }

   /** The production data of a day cached with production data */
   private def productionOf(data: EliaAgregateData): EliaProductionData =
      data.flatMap((ts, sample) => sample.eliaProductionElementsO.map(ts -> _))

   private def assertSameProduction(obtained: Option[EliaProductionData], expected: EliaProductionData)(using
       munit.Location) =
      assertEquals(
        obtained.map(_.toVector.sortBy(_._1).map(_.toString)),
        Some(expected.toVector.sortBy(_._1).map(_.toString)))

   tempDir.test("production data on its own round-trips") { dir =>
      val cache = EliaCache(Success(dir))
      val production = productionOf(sampleData(day, withProduction = true))
      assertEquals(cache.writeProduction(day, "Belgium", production), Success(()))
      assertSameProduction(cache.readProduction(day, "Belgium"), production)
      assertEquals(cache.readProduction(day.plusDays(1), "Belgium"), None)
      assertEquals(cache.read(day, "Belgium", withProduction = false), None, "no PV and wind data was cached")
   }

   tempDir.test("production data is also read from a day cached with production data") { dir =>
      val cache = EliaCache(Success(dir))
      val data = sampleData(day, withProduction = true)
      assertEquals(cache.write(day, "Belgium", data, withProduction = true), Success(()))
      assertSameProduction(cache.readProduction(day, "Belgium"), productionOf(data))
   }

   tempDir.test("a day cached without production data does not serve production data") { dir =>
      val cache = EliaCache(Success(dir))
      assertEquals(
        cache.write(day, "Belgium", sampleData(day, withProduction = false), withProduction = false),
        Success(()))
      assertEquals(cache.readProduction(day, "Belgium"), None)
   }

   test("production data is complete when the day ended a day ago, with all samples or settled") {
      val production = productionOf(sampleData(day, withProduction = true))
      assert(EliaCache.isProductionComplete(day, production, today = day.plusDays(2)))
      assert(!EliaCache.isProductionComplete(day, production, today = day.plusDays(1)), "yesterday")
      assert(!EliaCache.isProductionComplete(day, production.tail, today = day.plusDays(2)), "a recent gap")
      val settled = day.plusDays(EliaCache.MeasurementSettleDays + 1)
      assert(EliaCache.isProductionComplete(day, production.tail, today = settled), "an older gap is permanent")
      assert(!EliaCache.isProductionComplete(day, Map.empty, today = settled), "no data at all")
   }

   tempDir.test("a file without offshore and onshore wind can still be read") { dir =>
      val cache = EliaCache(Success(dir))
      cache.write(day, "Belgium", sampleData(day, withProduction = false), withProduction = false).get
      val file = cache.file(day, "Belgium").get
      val json = ujson.read(Files.readString(file))
      json("samples").arr.foreach { sample =>
         sample("wind").obj.remove("measuredOffshore"): Unit
         sample("wind").obj.remove("measuredOnshore"): Unit
      }
      Files.writeString(file, ujson.write(json)): Unit
      val winds = cache.read(day, "Belgium", withProduction = false).get.values.map(_.eliaWindDataElement)
      assertEquals(winds.size, EliaCache.expectedSamples(day))
      assert(winds.forall(wind => wind.windMeasured == 0.0))
      assert(winds.forall(wind => wind.windMeasuredOffshore.isNaN && wind.windMeasuredOnshore.isNaN))
   }
