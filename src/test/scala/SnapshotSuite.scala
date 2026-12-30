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

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch

import scala.concurrent.duration.*
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.util.{Failure, Success, Try}

import org.joda.time.{DateTime, DateTimeZone, LocalDate}

import org.eloots.eliaods.{EliaCache, Prefetch, Snapshot}

class SnapshotSuite extends munit.FunSuite:

   given ExecutionContext = ExecutionContext.global

   private val day = LocalDate(2026, 12, 30)
   private def await[A](f: Future[A]): A = Await.result(f, 5.seconds)

   /** A clock that the test moves */
   private class Clock(var millis: Long = DateTime(2026, 12, 30, 12, 0).getMillis):
      def now(): DateTime = DateTime(millis)

   test("A day is retrieved once and then answered from the snapshot") {
      val calls = AtomicInteger()
      val snapshot = Snapshot[Int](_ => Success(calls.incrementAndGet()), 60_000)
      assertEquals(await(snapshot.get(day)).data, Success(1))
      assertEquals(await(snapshot.get(day)).data, Success(1))
      assertEquals(calls.get, 1)
   }

   test("Requests for a day that is being retrieved share the retrieval") {
      val calls = AtomicInteger()
      val release = CountDownLatch(1)
      val snapshot = Snapshot[Int](
        _ =>
           release.await()
           Success(calls.incrementAndGet())
        ,
        60_000)
      val requests = Vector.fill(5)(snapshot.get(day))
      release.countDown()
      assertEquals(requests.map(r => await(r).data), Vector.fill(5)(Success(1)))
      assertEquals(calls.get, 1)
   }

   test("A refresh replaces the data, and gives when it was retrieved") {
      val clock = Clock()
      val calls = AtomicInteger()
      val snapshot = Snapshot[Int](_ => Success(calls.incrementAndGet()), 60_000, () => clock.now())
      await(snapshot.get(day))
      clock.millis += 15 * 60_000
      assertEquals(await(snapshot.refresh(day)), Success(2))
      val r = await(snapshot.get(day))
      assertEquals(r.data, Success(2))
      assertEquals(r.at, clock.now())
   }

   test("A failed refresh keeps the data retrieved before") {
      var answer: Try[Int] = Success(1)
      val snapshot = Snapshot[Int](_ => answer, 60_000)
      await(snapshot.get(day))
      answer = Failure(RuntimeException("Elia is down"))
      assert(await(snapshot.refresh(day)).isFailure)
      assertEquals(await(snapshot.get(day)).data, Success(1))
   }

   test("A failure is the answer until it is older than retry-failure-after") {
      val clock = Clock()
      val calls = AtomicInteger()
      val snapshot = Snapshot[Int](
        _ =>
           calls.incrementAndGet()
           Failure(RuntimeException("Elia is down"))
        ,
        60_000,
        () => clock.now())
      assert(await(snapshot.get(day)).data.isFailure)
      clock.millis += 30_000
      assert(await(snapshot.get(day)).data.isFailure)
      assertEquals(calls.get, 1)
      clock.millis += 31_000
      await(snapshot.get(day))
      assertEquals(calls.get, 2)
   }

   test("onRequest is called once per retrieval started by a request, not for a refresh") {
      val requested = AtomicInteger()
      val release = CountDownLatch(1)
      val snapshot = Snapshot[Int](
        _ =>
           release.await()
           Success(1)
        ,
        60_000,
        onRequest = (_, _) => requested.incrementAndGet(): Unit)
      val requests = Vector.fill(3)(snapshot.get(day))
      release.countDown()
      requests.foreach(await)
      await(snapshot.refresh(day))
      assertEquals(requested.get, 1)
   }

   test("An exception thrown while retrieving is a failure") {
      val snapshot = Snapshot[Int](_ => throw RuntimeException("boom"), 60_000)
      assert(await(snapshot.get(day)).data.isFailure)
   }

   test("retain forgets the other days") {
      val snapshot = Snapshot[Int](d => Success(d.getDayOfMonth), 60_000)
      await(snapshot.get(day))
      await(snapshot.get(day.minusDays(1)))
      snapshot.retain(Set(day))
      assertEquals(snapshot.days, Vector(day))
   }

   private def belgian(y: Int, m: Int, d: Int, h: Int, min: Int) = DateTime(y, m, d, h, min, EliaCache.BelgianTimeZone)

   test("Runs are aligned on the interval since midnight, plus the offset") {
      val quarter = 15 * 60_000L
      val offset = 3 * 60_000L
      assertEquals(Prefetch.nextAlignedDelayMillis(belgian(2026, 12, 30, 12, 0), quarter, offset), offset)
      assertEquals(Prefetch.nextAlignedDelayMillis(belgian(2026, 12, 30, 12, 3), quarter, offset), quarter)
      assertEquals(Prefetch.nextAlignedDelayMillis(belgian(2026, 12, 30, 12, 10), quarter, offset), 8 * 60_000L)
      val sixHours = 6 * 3600_000L
      assertEquals(
        Prefetch.nextAlignedDelayMillis(belgian(2026, 12, 30, 7, 0), sixHours, offset),
        5 * 3600_000L + offset)
   }

   test("The last run of a day is followed by the first of the next, at the offset after midnight") {
      val offset = 3 * 60_000L
      val sixHours = 6 * 3600_000L
      assertEquals(
        Prefetch.nextAlignedDelayMillis(belgian(2026, 12, 30, 19, 0), sixHours, offset),
        5 * 3600_000L + offset)
      // 25 October 2026 has 25 hours: the next day's first run is still at 00:03
      val delay = Prefetch.nextAlignedDelayMillis(belgian(2026, 10, 25, 19, 0), sixHours, offset)
      assertEquals(belgian(2026, 10, 25, 19, 0).plus(delay), belgian(2026, 10, 26, 0, 3))
   }

   test("On the days the clocks change, runs stay on the Belgian clock") {
      val quarter = 15 * 60_000L
      val offset = 3 * 60_000L
      // 25 October 2026: 02:00-03:00 twice. In the second 02:10, the next run is the second 02:18
      val secondTwoTen = DateTime(2026, 10, 25, 0, 10, DateTimeZone.UTC) // 02:10 summer time is 00:10 UTC
      val secondOne = secondTwoTen.plusHours(1)
      assertEquals(Prefetch.nextAlignedDelayMillis(secondOne, quarter, offset), 8 * 60_000L)
      assertEquals(Prefetch.nextAlignedDelayMillis(secondTwoTen, quarter, offset), 8 * 60_000L)
      // 29 March 2026: 02:00-03:00 does not exist. After 01:50, the next run is at 03:03
      val delay = Prefetch.nextAlignedDelayMillis(belgian(2026, 3, 29, 1, 50), quarter, offset)
      assertEquals(belgian(2026, 3, 29, 1, 50).plus(delay), belgian(2026, 3, 29, 3, 3))
   }

   test("The days that are still changing") {
      assertEquals(Prefetch.pvWindDays(day, 2), Vector(day.minusDays(1), day, day.plusDays(1), day.plusDays(2)))
      assertEquals(Prefetch.productionDays(day), Vector(day.minusDays(1), day))
      assertEquals(Prefetch.crossBorderDays(day).head, day.minusDays(EliaCache.MeasurementSettleDays))
      assertEquals(Prefetch.crossBorderDays(day).last, day)
   }

   test("attemptsUntil covers the time until the end, at the shortest pause") {
      val now = belgian(2026, 12, 30, 14, 0)
      assertEquals(Prefetch.attemptsUntil(now, belgian(2026, 12, 31, 0, 0), 5 * 60_000L), 10 * 12 + 1)
      assertEquals(Prefetch.attemptsUntil(now, now.minusHours(1), 5 * 60_000L), 1)
   }
