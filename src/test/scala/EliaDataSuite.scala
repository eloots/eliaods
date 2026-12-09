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
            (windMeasured = 1.0, windMostRecentForecast = 1.0, windMonitoredCapacity = 1.0, windLoadFactor = 1.0)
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
