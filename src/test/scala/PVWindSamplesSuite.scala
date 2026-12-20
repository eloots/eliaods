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

import scala.util.{Failure, Success}

import org.eloots.eliaods.*
import org.joda.time.{DateTime, LocalDate}

class PVWindSamplesSuite extends munit.FunSuite:

   private val tempDir = FunFixture[Path](
     setup = _ => Files.createTempDirectory("eliaods-pv-wind-samples-test"),
     teardown = dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

   private val date = LocalDate.parse("2026-12-19")
   private val today = LocalDate.parse("2026-12-20")

   /** A day with the given PV and wind measurements (NaN: not measured) for every quarter hour */
   private def day(pv: Int => Double, wind: Int => Double): EliaAgregateData =
      val start = date.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      (0 until EliaCache.expectedSamples(date)).map { i =>
         val ts = DateTime.parse(IsoNoMillis.print(start.plusMinutes(15 * i)))
         val pvSample: EliaPVDataElements =
            (PVMeasured = pv(i), PVMostRecentForecast = 1.0, PVMonitoredCapacity = 10.0, PVLoadFactor = pv(i) / 10)
         val windSample: EliaWindDataElements = (
           windMeasured = wind(i),
           windMeasuredOffshore = Double.NaN,
           windMeasuredOnshore = Double.NaN,
           windMostRecentForecast = 1.0,
           windMonitoredCapacity = 10.0,
           windLoadFactor = wind(i) / 10)
         ts -> ((pvSample, windSample, None))
      }.toMap

   private def measured(data: EliaAgregateData): Vector[(Double, Double)] =
      data.toVector.sortBy(_._1).map((_, s) => (s.eliaPVDataElement.PVMeasured, s.eliaWindDataElement.windMeasured))

   test("Elia's measurements are complemented with the sampled ones where Elia has none") {
      // Elia: PV up to quarter hour 80, no wind at all. Samples: PV (other values) and wind up to quarter hour 90.
      val elia = day(i => if i < 80 then 1.0 else Double.NaN, _ => Double.NaN)
      val samples = day(i => if i < 90 then 2.0 else Double.NaN, i => if i < 90 then 3.0 else Double.NaN)
      val values = measured(PVWindSamples.complement(elia, samples))

      assertEquals(values.take(80).distinct, Vector((1.0, 3.0)))
      assertEquals(values.slice(80, 90).distinct, Vector((2.0, 3.0)))
      assert(values.drop(90).forall((pv, wind) => pv.isNaN && wind.isNaN))
      assertEquals(PVWindSamples.measuredQuarterHours(samples), 90)
      assert(!PVWindSamples.hasAllMeasurements(date, elia))
      assert(PVWindSamples.hasAllMeasurements(date, day(_ => 1.0, _ => 1.0)))
   }

   test("samples are used for the days before today, up to the days whose measurements may still change") {
      assert(PVWindSamples.usesSamples(today.minusDays(1), today))
      assert(PVWindSamples.usesSamples(today.minusDays(EliaCache.MeasurementSettleDays), today))
      assert(!PVWindSamples.usesSamples(today.minusDays(EliaCache.MeasurementSettleDays + 1), today))
      assert(!PVWindSamples.usesSamples(today, today))
   }

   tempDir.test("a day is complemented with its samples, which are discarded once Elia has every measurement") { dir =>
      val cache = EliaCache(Success(dir))
      val samples = day(_ => 2.0, _ => 3.0)
      assertEquals(cache.writeSampledPVWind(date, samples), Success(()))
      assertEquals(cache.sampledPVWindDays, Vector(date))
      assertEquals(cache.readSampledPVWind(date).map(measured), Some(measured(samples)))

      def complemented(fetched: scala.util.Try[EliaAgregateData], region: String = "Belgium") =
         EliaData.complementWithSamples(date, region, fetched, cache, today).map(measured)

      val withoutWind = day(_ => 1.0, _ => Double.NaN)
      assertEquals(complemented(Success(withoutWind)).map(_.distinct), Success(Vector((1.0, 3.0))))
      // Samples are for the whole of Belgium only
      assert(complemented(Success(withoutWind), region = "Flanders").get.forall(_._2.isNaN))
      // A day without PV data at Elia: the samples alone
      val noPV = Failure(EliaData.InconsistentDataException("No PV/Wind energy data found for the specified date"))
      assertEquals(complemented(noPV).map(_.distinct), Success(Vector((2.0, 3.0))))
      // Other failures are reported
      assert(complemented(Failure(RuntimeException("network"))).isFailure)
      assertEquals(cache.sampledPVWindDays, Vector(date))

      // Elia has every measurement: its data, and the samples are discarded
      val complete = day(_ => 1.0, _ => 1.0)
      assertEquals(complemented(Success(complete)).map(_.distinct), Success(Vector((1.0, 1.0))))
      assertEquals(cache.sampledPVWindDays, Vector.empty)
   }

   tempDir.test("the samples of a day that is cached, or too old to be complemented, are discarded") { dir =>
      val cache = EliaCache(Success(dir))
      val old = today.minusDays(EliaCache.MeasurementSettleDays + 1)
      assertEquals(cache.writeSampledPVWind(old, day(_ => 2.0, _ => 3.0)), Success(()))
      assertEquals(cache.writeSampledPVWind(date, day(_ => 2.0, _ => 3.0)), Success(()))
      assertEquals(cache.write(date, "Belgium", day(_ => 1.0, _ => 1.0), withProduction = false), Success(()))

      assertEquals(PVWindSamples.discardSamples(old, today, cache), Success(Sampling.Discarded))
      assertEquals(PVWindSamples.discardSamples(date, today, cache), Success(Sampling.Discarded))
      assertEquals(cache.sampledPVWindDays, Vector.empty)
   }
