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

package services

import scala.concurrent.duration.*

class RequestStatsSuite extends munit.FunSuite:

   /** A clock that starts at an arbitrary time, set by the test */
   final class Clock:
      var nanos: Long = 1_000_000_000_000L
      def advance(d: FiniteDuration): Unit = nanos += d.toNanos

   private def stats(window: FiniteDuration = 2.seconds) =
      val clock = Clock()
      (RequestStats(window, () => clock.nanos), clock)

   private def assertClose(obtained: Double, expected: Double)(using munit.Location) =
      assert(math.abs(obtained - expected) < 1e-9, s"$obtained is not $expected")

   test("no requests: rate and busyness 0"):
      val (s, clock) = stats()
      clock.advance(5.seconds)
      assertEquals(s.load(), RequestStats.Load(0, 0, 0))

   test("the rate: requests started over the window, per second"):
      val (s, clock) = stats()
      clock.advance(10.seconds)
      (1 to 4).foreach { _ =>
         s.finished(s.started())
         clock.advance(100.millis)
      }
      assertClose(s.load().rate, 2.0)
      clock.advance(2.seconds)
      assertClose(s.load().rate, 0.0)

   test("busyness: the requests in progress, on average over the window"):
      val (s, clock) = stats()
      clock.advance(10.seconds)
      val a = s.started()
      clock.advance(1.second)
      s.finished(a)
      clock.advance(1.second)
      assertClose(s.load().busyness, 0.5)

      // Two in progress over the whole window
      val b = s.started()
      val c = s.started()
      clock.advance(3.seconds)
      val load = s.load()
      assertClose(load.busyness, 2.0)
      assertEquals(load.inProgress, 2)
      s.finished(b)
      s.finished(c)
      clock.advance(500.millis)
      assertClose(s.load().busyness, 1.5)

   test("a request that started before the window counts for its time in the window only"):
      val (s, clock) = stats()
      clock.advance(10.seconds)
      val a = s.started()
      clock.advance(2500.millis)
      s.finished(a)
      clock.advance(1.second)
      // In the window [1.5 s, 3.5 s]: 1.5 s to 2.5 s
      assertClose(s.load().busyness, 0.5)
      assertClose(s.load().rate, 0.0)

   test("early on, the window counts from the start"):
      val (s, clock) = stats()
      val a = s.started()
      clock.advance(1.second)
      s.finished(a)
      assertClose(s.load().busyness, 0.5)
      assertClose(s.load().rate, 0.5)

   test("a period: requests, response times, most in progress and the peaks"):
      val (s, clock) = stats()
      clock.advance(10.seconds)
      val a = s.started()
      val b = s.started()
      clock.advance(100.millis)
      s.finished(a)
      clock.advance(1900.millis)
      s.finished(b)
      val c = s.started()
      clock.advance(58.seconds)
      val p = s.takePeriod()
      assertEquals(p.length, 70.seconds)
      assertEquals((p.started, p.finished), (3L, 2L))
      assertEquals(p.averageResponse, Some(1050.millis))
      assertEquals(p.longestResponse, Some(2.seconds))
      assertEquals(p.mostInProgress, 2)
      // At 10 s, two started in the window [8 s, 10 s]; at 12 s, one in (10 s, 12 s]
      assertClose(p.peakRate, 1.0)
      // At 2 s: 0.1 s with two in progress, 1.9 s with one, over 2 s
      assertClose(p.peakBusyness, 1.05)
      assertClose(p.averageBusyness, 2 * 1.05 / 70)

      s.finished(c)
      val next = s.takePeriod()
      assertEquals((next.started, next.finished), (0L, 1L))
      assertEquals(next.mostInProgress, 1, "c was still in progress")
      assertEquals(s.takePeriod().mostInProgress, 0)

   test("the peaks between requests are caught by load()"):
      val (s, clock) = stats()
      clock.advance(10.seconds)
      val a = s.started()
      clock.advance(1.second)
      s.load(): Unit
      clock.advance(1.second)
      s.load(): Unit
      s.finished(a)
      clock.advance(10.seconds)
      assertClose(s.takePeriod().peakBusyness, 1.0)

   test("a period without requests"):
      val (s, clock) = stats()
      clock.advance(1.minute)
      val p = s.takePeriod()
      assertEquals((p.started, p.finished, p.averageResponse), (0L, 0L, None))
      assertClose(p.averageBusyness, 0)

   test("the statistics' log line"):
      val p = RequestStats.Period(1.minute, 130, 129, Some(14.millis), Some(1900.millis), 9, 12.5, 2.8)
      assertEquals(
        RequestMonitor.describe(p, 8, 2.seconds),
        "Requests to the JSON API in the last 1.0 min: 130 started, 129 finished; response time average 14 ms, " +
           "longest 1.9 s; at most 9 in progress; over 2 seconds at most 12.5 requests/s and busyness 2.80 (35%); " +
           "average busyness 0.03 (0%) of capacity 8")
