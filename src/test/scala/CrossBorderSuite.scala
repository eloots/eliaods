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
import org.eloots.eliaods.CrossBorder.Border
import org.joda.time.{DateTime, LocalDate}

class CrossBorderSuite extends munit.FunSuite:

   private val tempDir = FunFixture[Path](
     setup = _ => Files.createTempDirectory("eliaods-cross-border-test"),
     teardown = dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_)))

   private val ts = DateTime.parse("2026-12-17T00:00:00+01:00")
   private val ts2 = DateTime.parse("2026-12-17T00:15:00+01:00")
   private val day = LocalDate.parse("2026-12-17")

   private def row(controlArea: String, flow: ujson.Value, datetime: String = "2026-12-17T00:00:00+01:00") =
      ujson.Obj("datetime" -> datetime, "controlarea" -> controlArea, "flow" -> flow)

   test("control area names are matched whatever their spaces and case") {
      assertEquals(Border.fromControlArea("UnitedKingdom"), Some(Border.UnitedKingdom))
      assertEquals(Border.fromControlArea("United Kingdom"), Some(Border.UnitedKingdom))
      assertEquals(Border.fromControlArea("france"), Some(Border.France))
      assertEquals(Border.fromControlArea("Norway"), None)
   }

   test("parse groups the rows per quarter hour; an unknown border is left out, a null flow is NaN") {
      val json = ujson.Obj(
        "results" -> ujson.Arr(
          row("France", -486.5),
          row("United Kingdom", ujson.Null),
          row("Norway", 1.0),
          row("Germany", 12.0, "2026-12-17T00:15:00+01:00")))
      val parsed = CrossBorder.parse(json)
      assertEquals(parsed.keySet, Set(ts, ts2))
      assertEquals(parsed(ts)(Border.France), -486.5)
      assert(parsed(ts)(Border.UnitedKingdom).isNaN)
      assertEquals(parsed(ts).size, 2)
      assertEquals(parsed(ts2), Map(Border.Germany -> 12.0))
   }

   test("combine prefers the validated flows, fills in the near-real-time ones, and NaN for the rest") {
      val primary = Map(ts -> Map(Border.France -> 1.0, Border.Germany -> Double.NaN))
      val secondary = Map(
        ts -> Map(Border.France -> 100.0, Border.Germany -> 2.0, Border.Netherlands -> 3.0),
        ts2 -> Map(Border.France -> 4.0))
      val data = CrossBorder.combine(day, primary, secondary)
      assertEquals(data.keySet, Set(ts, ts2))
      assertEquals(data(ts)(Border.France), 1.0)
      assertEquals(data(ts)(Border.Germany), 2.0)
      assertEquals(data(ts)(Border.Netherlands), 3.0)
      assert(data(ts)(Border.Luxembourg).isNaN)
      assertEquals(data(ts).keySet, Border.values.toSet)
      assertEquals(data(ts2)(Border.France), 4.0)
   }

   test("a border without interconnection yet has no value, and counts as 0 in the net flow") {
      val early = LocalDate.parse("2016-03-01")
      val t = DateTime.parse("2016-03-01T00:00:00+01:00")
      val data = CrossBorder.combine(early, Map(t -> Map(Border.France -> -100.0, Border.Netherlands -> 40.0)), Map())
      assertEquals(data(t).keySet, Set(Border.France, Border.Netherlands))
      assertEquals(CrossBorder.net(data(t)), -60.0)
      assertEquals(
        CrossBorder.formatCsv(data, noHeader = true),
        Vector("2016-03-01 00:00;2016-03-01T00:00:00+01:00;40.000;0.000;0.000;-100.000;0.000;-60.000"))
   }

   test("a missing value is nan in the CSV, and makes the net flow nan") {
      val data = Map(ts -> Border.values.map(b => b -> (if b == Border.France then Double.NaN else 1.0)).toMap)
      val lines = CrossBorder.formatCsv(data, noHeader = false)
      assertEquals(lines.head, CrossBorder.CsvHeader)
      assertEquals(lines(1), "2026-12-17 00:00;2026-12-17T00:00:00+01:00;1.000;1.000;1.000;nan;1.000;nan")
   }

   tempDir.test("the cache returns the flows as stored, NaN and absent borders included") { dir =>
      val cache = EliaCache(Success(dir))
      val data = Map(
        ts -> Map(Border.France -> -1.5, Border.Germany -> Double.NaN),
        ts2 -> Map(Border.France -> 2.0, Border.Germany -> 3.0))
      assertEquals(cache.readCrossBorder(day), None)
      assert(cache.writeCrossBorder(day, data).isSuccess)
      val read = cache.readCrossBorder(day).get
      assertEquals(read.keySet, data.keySet)
      assertEquals(read(ts)(Border.France), -1.5)
      assert(read(ts)(Border.Germany).isNaN)
      assertEquals(read(ts).keySet, Set(Border.France, Border.Germany))
      assertEquals(read(ts2), data(ts2))
   }

   tempDir.test("fetch serves a cached day without contacting Elia") { dir =>
      val cache = EliaCache(Success(dir))
      val data = Map(ts -> Map(Border.France -> 7.0))
      cache.writeCrossBorder(day, data).get
      assertEquals(CrossBorder.fetch(day, cache = cache), Success(data))
   }

   test("a day is complete once older than the settle days, and with flows") {
      val today = LocalDate.parse("2026-12-25")
      val data = Map(ts -> Map(Border.France -> 1.0))
      assert(!EliaCache.isCrossBorderComplete(day, data, today.minusDays(1))) // 7 days ago: may still change
      assert(EliaCache.isCrossBorderComplete(day, data, today))
      assert(!EliaCache.isCrossBorderComplete(day, Map(), today))
      assertEquals(Prepopulate.crossBorderLastDay(today), day)
   }

   test("the period starts on the first day and ends today at the latest") {
      val today = LocalDate.parse("2026-12-19")
      assertEquals(CrossBorder.FirstDay, LocalDate.parse("2015-01-01"))
      assertEquals(CrossBorder.outOfRange(LocalDate.parse("2015-01-01"), today, today), None)
      assert(CrossBorder.outOfRange(LocalDate.parse("2014-12-31"), today, today).isDefined)
      assert(CrossBorder.outOfRange(today, today.plusDays(1), today).isDefined)
   }

   test("no flows are asked from Elia for a day after today") {
      val today = LocalDate.parse("2026-12-19")
      assert(CrossBorder.fromElia(today.plusDays(1), today).isFailure)
   }

   test("merge keeps the values of the first, and those of the second where the first has none") {
      val first = Map(ts -> Map(Border.France -> 1.0, Border.Germany -> Double.NaN))
      val second = Map(
        ts -> Map(Border.France -> 9.0, Border.Germany -> 2.0, Border.Netherlands -> Double.NaN),
        ts2 -> Map(Border.France -> 4.0))
      val merged = CrossBorder.merge(first, second)
      assertEquals(merged(ts)(Border.France), 1.0)
      assertEquals(merged(ts)(Border.Germany), 2.0)
      assert(merged(ts)(Border.Netherlands).isNaN)
      assertEquals(merged(ts2), Map(Border.France -> 4.0))
   }

   test("combine takes each value from the first source that has one") {
      val data = CrossBorder.combine(
        day,
        Map(ts -> Map(Border.France -> 1.0)),
        Map(ts -> Map(Border.France -> 2.0, Border.Germany -> Double.NaN)),
        Map(ts -> Map(Border.Germany -> 3.0), ts2 -> Map(Border.Netherlands -> 4.0)))
      assertEquals(data(ts)(Border.France), 1.0)
      assertEquals(data(ts)(Border.Germany), 3.0)
      assertEquals(data(ts2)(Border.Netherlands), 4.0)
      assert(data(ts2)(Border.France).isNaN)
   }

   tempDir.test("the sampled flows are stored per day, listed in order, and deleted") { dir =>
      val cache = EliaCache(Success(dir))
      val data = Map(ts -> Map(Border.Germany -> -12.5, Border.France -> Double.NaN))
      assertEquals(cache.sampledCrossBorderDays, Vector())
      cache.writeSampledCrossBorder(day, data).get
      cache.writeSampledCrossBorder(day.minusDays(1), data).get
      assertEquals(cache.sampledCrossBorderDays, Vector(day.minusDays(1), day))
      assertEquals(cache.readSampledCrossBorder(day).get(ts)(Border.Germany), -12.5)
      assertEquals(cache.readCrossBorder(day), None)
      cache.deleteSampledCrossBorder(day).get
      assertEquals(cache.readSampledCrossBorder(day), None)
      assertEquals(cache.sampledCrossBorderDays, Vector(day.minusDays(1)))
      assert(cache.deleteSampledCrossBorder(day).isSuccess)
   }

   test("the validated flows are complete with every quarter hour of every border that existed") {
      val start = day.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      val all = (0 until 96).map(i => start.plusMinutes(15 * i) -> Border.values.map(_ -> 1.0).toMap).toMap
      assert(CrossBorder.isValidatedComplete(day, all))
      assert(!CrossBorder.isValidatedComplete(day, all - start))
      assert(!CrossBorder.isValidatedComplete(day, all.updated(start, all(start) - Border.Germany)))
      assert(!CrossBorder.isValidatedComplete(day, all.updated(start, all(start).updated(Border.Germany, Double.NaN))))
      val early = LocalDate.parse("2016-03-01")
      val earlyStart = early.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      val beforeAlegro = (0 until 96)
         .map(i => earlyStart.plusMinutes(15 * i) -> Map(Border.France -> 1.0, Border.Netherlands -> 2.0))
         .toMap
      assert(CrossBorder.isValidatedComplete(early, beforeAlegro))
   }

   tempDir.test("the samples of a day too old to be complemented are discarded without contacting Elia") { dir =>
      val cache = EliaCache(Success(dir))
      val today = day.plusDays(EliaCache.MeasurementSettleDays + 1)
      assert(CrossBorder.usesSamples(day, today.minusDays(1)))
      assert(!CrossBorder.usesSamples(day, today))
      cache.writeSampledCrossBorder(day, Map(ts -> Map(Border.France -> 1.0))).get
      assertEquals(CrossBorder.discardSamples(day, today, cache), Success(CrossBorder.Sampling.Discarded))
      assertEquals(cache.sampledCrossBorderDays, Vector())
   }

   test("yesterday is sampled in the first hour after midnight, Belgian time") {
      assert(CrossBorder.isYesterdaySampled(DateTime.parse("2026-12-20T00:00:00+01:00")))
      assert(CrossBorder.isYesterdaySampled(DateTime.parse("2026-12-20T00:59:00+01:00")))
      assert(!CrossBorder.isYesterdaySampled(DateTime.parse("2026-12-20T01:00:00+01:00")))
      assert(CrossBorder.isYesterdaySampled(DateTime.parse("2026-12-19T23:30:00Z"))) // 00:30 in Brussels
   }

   test("samples follow each other at the interval, more often after midnight, and never skip past it") {
      val minute = 60000L
      def delay(at: String) = CrossBorder.nextSampleDelayMillis(DateTime.parse(at), 15 * minute, 5 * minute)
      assertEquals(delay("2026-12-19T14:00:00+01:00"), 15 * minute)
      assertEquals(delay("2026-12-19T23:50:00+01:00"), 15 * minute)
      assertEquals(delay("2026-12-19T23:58:00+01:00"), 7 * minute) // 00:05, not 00:13
      assertEquals(delay("2026-12-20T00:20:00+01:00"), 5 * minute)
      assertEquals(delay("2026-12-20T01:00:00+01:00"), 15 * minute)
   }
