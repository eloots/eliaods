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
import java.util.Locale

import scala.util.{Failure, Success}

import org.eloots.eliaods.*
import org.eloots.eliaods.DayAheadPrices.*
import org.joda.time.{DateTime, DateTimeZone, LocalDate}

class DayAheadPricesSuite extends munit.FunSuite:

   /** Real ENTSO-E responses (curve type A01) */
   private def sample(date: String): String =
      scala.io.Source.fromResource(s"entsoe/$date.xml").mkString

   private val tempDir = FunFixture[Path](
     setup = _ => Files.createTempDirectory("eliaods-prices-test"),
     teardown = dir => Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete))

   private def acknowledgement(reason: String) =
      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<Acknowledgement_MarketDocument xmlns="urn:iec62325.351:tc57wg16:451-1:acknowledgementdocument:7:0">
         |  <Reason><code>999</code><text>$reason</text></Reason>
         |</Acknowledgement_MarketDocument>""".stripMargin

   private def utc(s: String) = DateTime.parse(s).withZone(DateTimeZone.UTC)

   test("a Belgian day starts at 23:00 or 22:00 UTC the day before") {
      assertEquals(dayStart(LocalDate(2026, 12, 11)), utc("2026-12-10T23:00:00Z"))
      assertEquals(dayStart(LocalDate(2025, 9, 29)), utc("2025-09-28T22:00:00Z"))
      assertEquals(dayEnd(LocalDate(2025, 10, 26)), utc("2025-10-26T23:00:00Z"))
   }

   test("the number of prices of a day depends on the resolution and daylight saving time") {
      assertEquals(expectedPrices(LocalDate(2024, 10, 1), 60), 24)
      assertEquals(expectedPrices(LocalDate(2025, 3, 30), 60), 23)
      assertEquals(expectedPrices(LocalDate(2026, 12, 11), 15), 96)
      assertEquals(expectedPrices(LocalDate(2026, 3, 29), 15), 92)
      assertEquals(expectedPrices(LocalDate(2025, 10, 26), 15), 100)
   }

   test("an hourly day (before 30 September 2025) is parsed at its own resolution") {
      val day = LocalDate(2025, 9, 29)
      val prices = parse(day, sample("2025-09-29")).get
      assertEquals(prices.resolutionMinutes, 60)
      assertEquals(prices.prices.size, 24)
      assertEquals(prices.prices.head._1, utc("2025-09-28T22:00:00Z"))
      assert(prices.isComplete)
   }

   test("a quarter-hourly day is parsed at its own resolution") {
      val day = LocalDate(2026, 12, 11)
      val prices = parse(day, sample("2026-12-11")).get
      assertEquals(prices.resolutionMinutes, 15)
      assertEquals(prices.prices.size, 96)
      assertEquals(prices.prices.last._1, utc("2026-12-11T22:45:00Z"))
      assert(prices.isComplete)
   }

   test("a response for several days is split per Belgian day, each at its own resolution") {
      val (start, end) = (LocalDate(2025, 9, 28), LocalDate(2025, 9, 30))
      val days = parse(start, end, sample("2025-09-28_2025-09-30")).get
      assertEquals(days.keySet, Set(start, start.plusDays(1), end))
      assertEquals(days.view.mapValues(_.resolutionMinutes).toMap, Map(start -> 60, start.plusDays(1) -> 60, end -> 15))
      assert(days.values.forall(_.isComplete))
      assertEquals(days(end).prices.head._1, utc("2025-09-29T22:00:00Z"))
   }

   test("days of the requested period without prices are absent") {
      // e.g. tomorrow before the prices are published
      val day = LocalDate(2026, 12, 11)
      val days = parse(day, day.plusDays(1), sample("2026-12-11")).get
      assertEquals(days.keySet, Set(day))
      assertEquals(parse(day, day, acknowledgement("No matching data found")).get, Map.empty)
   }

   test("a day with a missing price is not complete") {
      val day = LocalDate(2026, 12, 11)
      val withoutPosition5 = sample("2026-12-11").replaceFirst("(?s)<Point>\\s*<position>5</position>.*?</Point>", "")
      val prices = parse(day, withoutPosition5).get
      assertEquals(prices.prices.size, 95)
      assert(!prices.isComplete)
   }

   test("prices that have not been published are reported as such") {
      val day = LocalDate(2026, 12, 13)
      parse(day, acknowledgement("No matching data found for Data item Day-ahead Prices [12.1.D]")) match
         case Failure(_: PricesNotPublishedException) => ()
         case other                                   => fail(s"unexpected $other")
   }

   test("a refused request is reported with ENTSO-E's reason") {
      parse(LocalDate(2026, 12, 11), acknowledgement("Authentication failed.")) match
         case Failure(e: EntsoeException) => assert(e.getMessage.contains("Authentication failed."))
         case other                       => fail(s"unexpected $other")
      assert(parse(LocalDate(2026, 12, 11), "<html>Service unavailable</html>").isFailure)
      assert(parse(LocalDate(2026, 12, 11), "not xml").isFailure)
   }

   test("the CSV has Belgian time, UTC and a price with a decimal point, whatever the locale") {
      val prices = parse(LocalDate(2025, 9, 29), sample("2025-09-29")).get
      val default = Locale.getDefault
      Locale.setDefault(Locale.forLanguageTag("nl-BE"))
      try
         val csv = formatCsv(Vector(prices), noHeader = false)
         assertEquals(csv.head, CsvHeader)
         assertEquals(csv.size, 25)
         val first = csv(1).split(";")
         assertEquals(first.take(2).toSeq, Seq("2025-09-29 00:00", "2025-09-28T22:00:00Z"))
         assert(first(2).matches("-?\\d+\\.\\d{2}"), first(2))
      finally Locale.setDefault(default)
   }

   tempDir.test("complete days round-trip through the cache; incomplete files are ignored") { dir =>
      val cache = PriceCache(Success(dir))
      val prices = parse(LocalDate(2026, 12, 11), sample("2026-12-11")).get
      assertEquals(cache.read(prices.date), None)
      assertEquals(cache.write(prices), Success(()))
      assertEquals(cache.read(prices.date), Some(prices))
      assertEquals(cache.read(prices.date.plusDays(1)), None)

      cache.write(prices.copy(prices = prices.prices.tail)).get
      assertEquals(cache.read(prices.date), None, "an incomplete day is not served from the cache")
   }

   tempDir.test("a period is served from the cache without contacting ENTSO-E") { dir =>
      val cache = PriceCache(Success(dir))
      val hourly = parse(LocalDate(2025, 9, 29), sample("2025-09-29")).get
      cache.write(hourly).get
      // An invalid key: any request to ENTSO-E would fail
      val result = fetchPeriod(hourly.date, hourly.date, apiKey = "invalid", cache = cache)
      assertEquals(result, Success(Vector(hourly)))
   }

   tempDir.test("only days that are not cached are requested; a period with all days cached needs no request") { dir =>
      val cache = PriceCache(Success(dir))
      val days = parse(LocalDate(2025, 9, 28), LocalDate(2025, 9, 30), sample("2025-09-28_2025-09-30")).get
      days.values.foreach(cache.write(_).get)
      val result = fetchPeriodPerDay(LocalDate(2025, 9, 28), LocalDate(2025, 9, 30), apiKey = "invalid", cache = cache)
      assertEquals(
        result.get.map((day, prices) => day -> prices.get.resolutionMinutes),
        Vector(LocalDate(2025, 9, 28) -> 60, LocalDate(2025, 9, 29) -> 60, LocalDate(2025, 9, 30) -> 15))
   }

   test("a period outside the days with prices is refused, with the reason") {
      val today = LocalDate.parse("2026-12-16")
      def check(start: String, end: String): Option[String] =
         DayAheadPrices.outOfRange(LocalDate.parse(start), LocalDate.parse(end), today)

      assertEquals(check("2015-01-05", "2015-01-06"), None)
      assert(check("2015-01-04", "2015-01-06").exists(_.contains("start on 2015-01-05")))
      assertEquals(check("2026-12-16", "2026-12-17"), None)
      assert(check("2026-12-16", "2026-12-18").exists(_.contains("up to tomorrow (2026-12-17)")))
   }
