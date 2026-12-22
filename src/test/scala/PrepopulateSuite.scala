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

import scala.collection.mutable
import scala.util.{Failure, Success}

import org.joda.time.LocalDate

import org.eloots.eliaods.*

class PrepopulateSuite extends munit.FunSuite:

   private def d(s: String) = LocalDate.parse(s)

   test("chunks of at most 31 days, newest first, covering the period exactly") {
      val chunks = Prepopulate.chunks(d("2026-01-01"), d("2026-03-10"))
      assertEquals(
        chunks,
        Vector(
          (d("2026-02-08"), d("2026-03-10")),
          (d("2026-01-08"), d("2026-02-07")),
          (d("2026-01-01"), d("2026-01-07"))))
      assertEquals(Prepopulate.chunks(d("2026-01-01"), d("2026-01-01")), Vector((d("2026-01-01"), d("2026-01-01"))))
   }

   test("the last day filled is 2 days ago, and the default pause is 1 second") {
      assertEquals(Prepopulate.lastDay(d("2026-12-18")), d("2026-12-16"))
      assertEquals(Prepopulate.DefaultPacingSeconds, 1.0)
   }

   /** A source with an in-memory cache; days in `failing` fail, days in `incomplete` are retrieved but not cached */
   private class FakeSource(
       name: String,
       first: LocalDate,
       failing: Set[LocalDate] = Set.empty,
       incomplete: Set[LocalDate] = Set.empty):
      val cached = mutable.Set.empty[LocalDate]
      val requests = mutable.Buffer.empty[Vector[LocalDate]]
      def source = Prepopulate.Source(
        name,
        first,
        cached.contains,
        days =>
           requests += days
           days.map { day =>
              if failing(day) then day -> Failure(RuntimeException("unreachable"))
              else
                 if !incomplete(day) then cached += day
                 day -> Success(())
           })

   test("only the days not cached are retrieved, from the source's first day, newest chunk first") {
      val elia = FakeSource("elia", d("2026-01-20"))
      elia.cached += d("2026-03-01")
      val prices = FakeSource("prices", d("2026-01-01"))
      var pauses = 0
      val lines = mutable.Buffer.empty[String]
      val problems =
         Prepopulate.run(
           d("2026-01-01"),
           d("2026-03-10"),
           Vector(elia.source, prices.source),
           () => pauses += 1,
           lines += _)
      assertEquals(problems, Vector.empty)
      assertEquals(
        elia.requests.map(r => (r.head, r.last, r.size)).toVector,
        Vector((d("2026-02-08"), d("2026-03-10"), 30), (d("2026-01-20"), d("2026-02-07"), 19)))
      assertEquals(prices.requests.map(_.size).toVector, Vector(31, 31, 7))
      assertEquals(pauses, 2, "no pause after the last chunk")
      assert(lines.head.startsWith("[1/3] 2026-02-08 – 2026-03-10: elia: 30 retrieved, 1 cached already"), lines.head)
   }

   test("a source is not used after its last day") {
      val early = FakeSource("early", d("2026-01-01"))
      val lines = mutable.Buffer.empty[String]
      Prepopulate.run(
        d("2026-01-01"),
        d("2026-03-10"),
        Vector(early.source.copy(lastDay = Some(d("2026-01-15")))),
        () => (),
        lines += _)
      assertEquals(early.cached.toSet, EliaData.days(d("2026-01-01"), d("2026-01-15")).toSet)
      assertEquals(lines.head, "[1/3] 2026-02-08 – 2026-03-10: none of the sources is used for these days")
   }

   test("a run over a cache that is full retrieves nothing and does not pause") {
      val elia = FakeSource("elia", d("2026-01-01"))
      elia.cached ++= EliaData.days(d("2026-01-01"), d("2026-03-10"))
      var pauses = 0
      assertEquals(
        Prepopulate.run(d("2026-01-01"), d("2026-03-10"), Vector(elia.source), () => pauses += 1, _ => ()),
        Vector.empty)
      assertEquals(elia.requests.size, 0)
      assertEquals(pauses, 0)
   }

   test("days that fail or are not complete are reported, and the other days are still filled") {
      val elia = FakeSource("elia", d("2026-01-01"), failing = Set(d("2026-01-05")), incomplete = Set(d("2026-01-06")))
      val problems = Prepopulate.run(d("2026-01-01"), d("2026-01-10"), Vector(elia.source), () => (), _ => ())
      assertEquals(
        problems,
        Vector(
          Prepopulate.Problem("elia", d("2026-01-05"), "unreachable"),
          Prepopulate.Problem("elia", d("2026-01-06"), "retrieved, but not complete: not cached")))
      assertEquals(elia.cached.size, 8)
   }

   test("a daily run fills the given number of days up to 2 days ago") {
      assertEquals(Prepopulate.recentPeriod(d("2026-12-22"), 14), (d("2026-12-07"), d("2026-12-20")))
      assertEquals(Prepopulate.recentPeriod(d("2026-12-22"), 0), (d("2026-12-20"), d("2026-12-20")))
   }

   test("a daily run's sources: prices only with an API key, cross-border flows up to 8 days ago") {
      val today = d("2026-12-22")
      val without = Prepopulate.recentSources("Belgium", 2, today, None)
      assertEquals(without.map(_.name), Vector("PV, wind and production", "cross-border flows"))
      assertEquals(without.last.lastDay, Some(d("2026-12-14")))
      assertEquals(Prepopulate.recentSources("Belgium", 2, today, Some("key")).map(_.name).last, "prices")
   }

   test("the next daily run is today if its time is still ahead, otherwise tomorrow, in Belgian time") {
      val zone = EliaCache.BelgianTimeZone
      val at13 = org.joda.time.LocalTime(13, 0)
      def delay(now: String, time: org.joda.time.LocalTime = at13) =
         Prepopulate.nextRunDelayMillis(org.joda.time.DateTime(now, zone), time)
      val hour = 3600 * 1000L
      assertEquals(delay("2026-12-22T09:00"), 4 * hour)
      assertEquals(delay("2026-12-22T13:00"), 24 * hour)
      assertEquals(delay("2026-12-22T20:00"), 17 * hour)
      // From UTC: the time of day is Belgian
      assertEquals(Prepopulate.nextRunDelayMillis(org.joda.time.DateTime("2026-12-22T11:00Z"), at13), hour)
      // Daylight saving time starts on 2027-03-28: 02:30 does not exist, the run moves an hour later, to 03:30
      assertEquals(delay("2027-03-28T00:00", org.joda.time.LocalTime(2, 30)), 2 * hour + hour / 2)
      // Daylight saving time ends on 2026-10-25: that day has 25 hours
      assertEquals(delay("2026-10-24T13:00"), 25 * hour)
   }
