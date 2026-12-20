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

class EliaDataSuite extends munit.FunSuite:

   private val tempDir = FunFixture[Path](
     setup = _ => Files.createTempDirectory("eliaods-period-test"),
     teardown = dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

   /** A complete day of data (no production), with the day of the month as PV measurement */
   private def dayData(date: LocalDate): EliaAgregateData =
      val start = date.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      (0 until EliaCache.expectedSamples(date)).map { i =>
         val ts = DateTime.parse(IsoNoMillis.print(start.plusMinutes(15 * i)))
         val pv: EliaPVDataElements = (
           PVMeasured = date.getDayOfMonth.toDouble,
           PVMostRecentForecast = 0.0,
           PVMonitoredCapacity = 1.0,
           PVLoadFactor = date.getDayOfMonth.toDouble)
         val wind: EliaWindDataElements =
            (
              windMeasured = 1.0,
              windMeasuredOffshore = 0.5,
              windMeasuredOnshore = 0.5,
              windMostRecentForecast = 1.0,
              windMonitoredCapacity = 1.0,
              windLoadFactor = 1.0)
         ts -> ((pv, wind, None))
      }.toMap

   test("days of a period include both ends and cross daylight saving time changes") {
      val period = EliaData.days(LocalDate.parse("2026-10-24"), LocalDate.parse("2026-10-26"))
      assertEquals(period.map(_.toString), Vector("2026-10-24", "2026-10-25", "2026-10-26"))
      assertEquals(EliaData.days(LocalDate.parse("2026-10-24"), LocalDate.parse("2026-10-24")).size, 1)
      assertEquals(EliaData.days(LocalDate.parse("2026-10-24"), LocalDate.parse("2026-10-23")), Vector.empty)
   }

   test("a period ending before it starts or longer than the maximum is rejected") {
      val start = LocalDate.parse("2026-11-01")
      val reversed = EliaData.fetchPeriod(start, start.minusDays(1), "Belgium", addProductionData = false)
      assert(reversed.failed.get.isInstanceOf[IllegalArgumentException], reversed)
      val tooLong = EliaData.fetchPeriod(start, start.plusDays(EliaData.MaxPeriodDays), "Belgium", false)
      assert(tooLong.failed.get.getMessage.contains(s"at most ${EliaData.MaxPeriodDays} days"), tooLong)
   }

   test("a period outside the days Elia has data for is refused, with the reason") {
      val today = LocalDate.parse("2026-12-16")
      def check(start: String, end: String, production: Boolean = false): Option[String] =
         EliaData.outOfRange(LocalDate.parse(start), LocalDate.parse(end), production, today)

      assertEquals(check("2020-10-01", "2020-10-02", production = true), None)
      assert(check("2020-09-30", "2020-10-02").exists(_.contains("start on 2020-10-01")))
      assertEquals(check("2026-12-16", "2026-12-21"), None)
      assert(check("2026-12-16", "2026-12-22").exists(_.contains("5 days ahead (2026-12-21)")))
      assertEquals(check("2026-12-16", "2026-12-16", production = true), None)
      assert(check("2026-12-16", "2026-12-17", production = true).exists(_.contains("up to today (2026-12-16)")))
   }

   test("an incomplete day is requested again, up to a maximum number of times") {
      def sizes(results: Int*)(retries: Int): (Int, Int) =
         var calls = 0
         val result = EliaData.retryUntil[Int](_ >= 96, retries, pauseMillis = 0) {
            calls += 1
            results(calls - 1)
         }
         (result, calls)

      assertEquals(sizes(96)(retries = 6), (96, 1))
      assertEquals(sizes(0, 84, 96, 96)(retries = 6), (96, 3))
      assertEquals(sizes(0, 0, 0, 96)(retries = 2), (0, 3))
      assertEquals(sizes(0, 96)(retries = 0), (0, 1))
   }

   test("a day without any samples is reported as a day without data") {
      val none = EliaData.checkConsistency(Success(Map.empty), Success(Map.empty), None)
      assert(none.failed.get.isInstanceOf[EliaData.InconsistentDataException], none)
   }

   test("a day without wind data keeps its PV data, with wind as missing, and is not complete") {
      val date = LocalDate.parse("2026-12-19")
      val day = dayData(date)
      val pv: EliaPVData = day.map((ts, sample) => ts -> sample.eliaPVDataElement)
      // Some wind samples only, as when Elia has published part of the day
      val someWind: EliaWindData = day.toVector.sortBy(_._1).take(10).map((ts, s) => ts -> s.eliaWindDataElement).toMap

      for wind <- Seq(Map.empty, someWind) do
         assertEquals(EliaData.checkConsistency(Success(pv), Success(wind), None), Success(()))
         val merged = EliaData.mergeData(Success(pv), Success(wind), None).get
         assertEquals(merged.keySet, pv.keySet)
         assertEquals(merged.values.map(_.eliaPVDataElement.PVMeasured).toSet, Set(19.0))
         assertEquals(merged.count(!_._2.eliaWindDataElement.windMeasured.isNaN), wind.size)
         assert(!EliaCache.isComplete(date, merged, today = date.plusDays(2)))

      val withoutPV = EliaData.checkConsistency(Success(Map.empty), Success(someWind), None)
      assert(withoutPV.failed.get.isInstanceOf[EliaData.InconsistentDataException], withoutPV)
   }

   tempDir.test("a period is the merge of its days, retrieved in parallel from the cache") { dir =>
      val cache = EliaCache(Success(dir))
      val period = EliaData.days(LocalDate.parse("2026-10-23"), LocalDate.parse("2026-10-27"))
      period.foreach(day =>
         assertEquals(cache.write(day, "Belgium", dayData(day), withProduction = false), Success(())))

      val data = EliaData
         .fetchPeriod(period.head, period.last, "Belgium", addProductionData = false, parallelism = 3, cache = cache)
         .get

      // 4 days of 96 samples and 2026-10-25, the day daylight saving time ends, with 100
      assertEquals(data.size, 4 * 96 + 100)
      val measuredPerDay = data.toVector.sortBy(_._1).map(_._2.eliaPVDataElement.PVMeasured.toInt).distinct
      assertEquals(measuredPerDay, Vector(23, 24, 25, 26, 27))
   }
