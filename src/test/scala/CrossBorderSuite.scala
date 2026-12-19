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
