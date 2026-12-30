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

package org.eloots.eliaods

import scala.collection.mutable
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

import org.joda.time.{DateTime, LocalDate, LocalTime}

/** The data of the days that are still changing (today, yesterday, forecasts), as it was last retrieved: the web
  * application retrieves those days at an interval ([[refresh]]) and answers from the snapshot in between, so the
  * number of requests to Elia does not depend on the number of visitors. A day the snapshot does not have yet is
  * retrieved when it is first asked for, once, however many ask for it at the same time.
  *
  * @param retrieve
  *   retrieves a day's data (blocking)
  * @param retryFailureAfterMillis
  *   a day whose retrieval failed, and of which no data was retrieved before, is retrieved again when it is asked for
  *   this long after the failure; earlier, the failure is the answer
  * @param onRequest
  *   called after a day was retrieved because it was asked for ([[get]]), not by a [[refresh]]: e.g. to log it
  */
final class Snapshot[A](
    retrieve: LocalDate => Try[A],
    retryFailureAfterMillis: Long,
    now: () => DateTime = () => DateTime.now,
    onRequest: (LocalDate, Snapshot.Retrieved[A]) => Unit = (_: LocalDate, _: Snapshot.Retrieved[A]) => ()):
   import Snapshot.Retrieved

   private val entries = mutable.Map.empty[LocalDate, Retrieved[A]]
   private val inFlight = mutable.Map.empty[LocalDate, Future[Retrieved[A]]]

   /** The day's data as last retrieved; retrieved now if the snapshot does not have it, or only a failure that is older
     * than `retryFailureAfterMillis`
     */
   def get(date: LocalDate)(using ExecutionContext): Future[Retrieved[A]] = synchronized {
      entries.get(date) match
         case Some(r) if r.data.isSuccess || now().getMillis - r.at.getMillis < retryFailureAfterMillis =>
            Future.successful(r)
         case _ =>
            attempt(date, requested = true).map(r => synchronized(entries.getOrElse(date, r)))
   }

   /** Retrieves the day again. A failure does not replace the data retrieved before: that stays the answer. Gives the
     * result of this retrieval.
     */
   def refresh(date: LocalDate)(using ExecutionContext): Future[Try[A]] =
      synchronized(attempt(date, requested = false)).map(_.data)

   /** The day's data as last retrieved, without retrieving it */
   def peek(date: LocalDate): Option[Retrieved[A]] = synchronized(entries.get(date))

   /** Forgets the days that are not in `days` (e.g. a day that is cached for good now) */
   def retain(days: Set[LocalDate]): Unit = synchronized(entries.filterInPlace((day, _) => days.contains(day)))

   /** The days in the snapshot, in order */
   def days: Vector[LocalDate] = synchronized(entries.keys.toVector.sortBy(_.toDate.getTime))

   /** One retrieval of the day at a time: one that is running is shared. Called while holding the lock. `onRequest` is
     * called once per retrieval that was started by a request.
     */
   private def attempt(date: LocalDate, requested: Boolean)(using ExecutionContext): Future[Retrieved[A]] =
      inFlight.getOrElseUpdate(
        date,
        Future(Retrieved(Try(retrieve(date)).flatten, now())).map { r =>
           synchronized {
              inFlight.remove(date)
              if r.data.isSuccess || !entries.get(date).exists(_.data.isSuccess) then entries(date) = r
           }
           if requested then onRequest(date, r)
           r
        })

object Snapshot:

   /** A day's data, or why it could not be retrieved, and when it was retrieved */
   final case class Retrieved[A](data: Try[A], at: DateTime)

/** When the web application retrieves the days that are still changing (see [[Snapshot]]) */
object Prefetch:

   /** The days of PV and wind data that are still changing: from yesterday (Elia completes it after midnight; it is
     * cached from the day after) up to the last forecast day
     */
   def pvWindDays(today: LocalDate, forecastDays: Int): Vector[LocalDate] =
      EliaData.days(today.minusDays(1), today.plusDays(forecastDays.max(0)))

   /** The days of production data that are still changing: yesterday and today */
   def productionDays(today: LocalDate): Vector[LocalDate] = Vector(today.minusDays(1), today)

   /** The days of cross-border flows that are still changing: those that are not cached yet, up to today (the validated
     * flows of a border can lag a day or more)
     */
   def crossBorderDays(today: LocalDate): Vector[LocalDate] =
      EliaData.days(today.minusDays(EliaCache.MeasurementSettleDays), today)

   /** The time until the next run: at `offsetMillis` after a multiple of `intervalMillis` since midnight on the Belgian
     * clock, e.g. at 00:03, 00:18, 00:33, ... for 15 minutes and 3 minutes, so that a run comes shortly after Elia
     * published a quarter hour. The first run of a day is at `offsetMillis` after midnight. On the days the clocks
     * change, a run at a time that does not exist is at the first time after it; of a time that exists twice, the next
     * one counts.
     */
   def nextAlignedDelayMillis(now: DateTime, intervalMillis: Long, offsetMillis: Long): Long =
      val zone = EliaCache.BelgianTimeZone
      val local = now.withZone(zone).toLocalDateTime
      val runs = Math.floorDiv(local.getMillisOfDay - offsetMillis, intervalMillis) + 1
      val ofDay = runs * intervalMillis + offsetMillis
      val (date, millisOfDay) =
         if ofDay >= DayMillis then (local.toLocalDate.plusDays(1), offsetMillis) else (local.toLocalDate, ofDay)
      val time = date.toLocalDateTime(LocalTime.MIDNIGHT).plusMillis(millisOfDay.toInt)
      // A time that does not exist is moved forward by the change; of a time that exists twice, the first is taken,
      // unless it has passed
      val existing = if zone.isLocalDateTimeGap(time) then time.plusHours(1) else time
      val first = existing.toDateTime(zone)
      val next = if first.isAfter(now) then first else first.withLaterOffsetAtOverlap
      next.getMillis - now.getMillis

   private val DayMillis = 24 * 3600_000L

   /** The number of attempts that, with a pause of at least `minBackoffMillis` between them, reach up to `until` */
   def attemptsUntil(now: DateTime, until: DateTime, minBackoffMillis: Long): Int =
      (((until.getMillis - now.getMillis).max(0L) / minBackoffMillis.max(1L)) + 1).min(Int.MaxValue.toLong).toInt
