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

import scala.util.{Failure, Success, Try}

import com.typesafe.config.ConfigFactory
import org.joda.time.{DateTime, DateTimeZone, LocalDate, LocalTime}

/** Fills the cache: retrieves the data of every day that is not cached yet, from the newest day to the oldest, in
  * chunks of [[EliaData.MaxPeriodDays]] days, with a pause after each chunk for which data was retrieved. Days that are
  * cached already are not retrieved again, so an interrupted run continues where it stopped when started again.
  */
object Prepopulate:

   /** The first day Elia has production data for (its PV and wind data start on [[EliaData.FirstDay]]) */
   val ProductionFirstDay: LocalDate = LocalDate(2020, 1, 1)

   /** The default pause after a chunk, in seconds, from reference.conf (built into the command line tool) */
   lazy val DefaultPacingSeconds: Double =
      ConfigFactory.load().getDuration("eliaods.prepopulate.pacing-interval").toMillis / 1000.0

   /** The last day that can be cached: Elia data is only cached once the day ended at least a day ago */
   def lastDay(today: LocalDate): LocalDate = today.minusDays(2)

   /** The period a daily run fills (the web application's cache filling): the `days` days up to [[lastDay]] */
   def recentPeriod(today: LocalDate, days: Int): (LocalDate, LocalDate) =
      val end = lastDay(today)
      (end.minusDays(days.max(1) - 1), end)

   /** The time until the next run at `timeOfDay` (Belgian time): today if that is still ahead, otherwise tomorrow. A
     * time that does not exist on a day (when daylight saving time starts) moves an hour later.
     */
   def nextRunDelayMillis(now: DateTime, timeOfDay: LocalTime): Long =
      val zone = EliaCache.BelgianTimeZone
      val belgian = now.withZone(zone)
      def at(day: LocalDate): DateTime =
         val local = day.toLocalDateTime(timeOfDay).toDateTime(DateTimeZone.UTC).getMillis
         DateTime(zone.convertLocalToUTC(local, false), zone)
      val today = at(belgian.toLocalDate)
      val next = if today.isAfter(belgian) then today else at(belgian.toLocalDate.plusDays(1))
      next.getMillis - belgian.getMillis

   /** A kind of data that is cached per day
     *
     * @param firstDay
     *   the first day the source has data for
     * @param lastDay
     *   the last day the source is used for, if it is not used up to the end of the period
     * @param isCached
     *   the day is in the cache
     * @param fetch
     *   retrieves the given days (and caches the complete ones): per day, whether that succeeded
     */
   final case class Source(
       name: String,
       firstDay: LocalDate,
       isCached: LocalDate => Boolean,
       fetch: Vector[LocalDate] => Vector[(LocalDate, Try[Unit])],
       lastDay: Option[LocalDate] = None)

   /** A day that could not be retrieved, or was retrieved but not cached because its data is not complete */
   final case class Problem(source: String, day: LocalDate, reason: String)

   /** The chunks of the period, newest first, as (first day, last day); each has at most `size` days */
   def chunks(
       startDate: LocalDate,
       endDate: LocalDate,
       size: Int = EliaData.MaxPeriodDays): Vector[(LocalDate, LocalDate)] =
      Iterator
         .iterate(endDate)(_.minusDays(size))
         .takeWhile(!_.isBefore(startDate))
         .map { last =>
            val first = last.minusDays(size - 1)
            (if first.isBefore(startDate) then startDate else first, last)
         }
         .toVector

   /** Fills the cache for the period with the data of the sources, and returns the problems.
     *
     * @param pause
     *   called after each chunk for which data was retrieved, except the last one
     * @param report
     *   receives a line of progress per chunk, with its number and the number of chunks
     */
   def run(
       startDate: LocalDate,
       endDate: LocalDate,
       sources: Vector[Source],
       pause: () => Unit,
       report: String => Unit): Vector[Problem] =
      val all = chunks(startDate, endDate)
      all.zipWithIndex.flatMap { case ((first, last), index) =>
         val results = sources.flatMap { source =>
            val until = source.lastDay.filter(_.isBefore(last)).getOrElse(last)
            val days = EliaData.days(if first.isBefore(source.firstDay) then source.firstDay else first, until)
            if days.isEmpty then None
            else
               val missing = days.filterNot(source.isCached)
               val fetched = if missing.isEmpty then Vector.empty else source.fetch(missing)
               val problems = fetched.collect {
                  case (day, Failure(reason))                     => Problem(source.name, day, message(reason))
                  case (day, Success(_)) if !source.isCached(day) =>
                     Problem(source.name, day, "retrieved, but not complete: not cached")
               }
               Some((source.name, days.size - missing.size, missing.size, problems))
         }
         val summary = results
            .map((name, cached, fetched, problems) =>
               s"$name: ${fetched - problems.size} retrieved, $cached cached already" +
                  (if problems.isEmpty then "" else s", ${problems.size} not cached"))
            .mkString(" · ")
            .ifEmpty("none of the sources is used for these days")
         report(s"[${index + 1}/${all.size}] $first – $last: $summary")
         val anyFetched = results.exists(_._3 > 0)
         if anyFetched && index < all.size - 1 then pause()
         results.flatMap(_._4)
      }

   extension (s: String) private def ifEmpty(other: String): String = if s.isEmpty then other else s

   private def message(reason: Throwable): String = reason match
      case EliaData.DayFetchException(_, cause) => message(cause)
      case _                                    => Option(reason.getMessage).getOrElse(reason.toString)

   /** Elia's PV and wind data, with production data: one cache file serves the command line tool (with or without -ap)
     * and the web application
     */
   def eliaSource(region: String, parallelism: Int, cache: EliaCache = EliaCache.default): Source =
      Source(
        name = "PV, wind and production",
        firstDay = EliaData.FirstDay,
        isCached = day => cache.read(day, region, withProduction = true).isDefined,
        fetch = days =>
           perDay(days, parallelism)(day =>
              EliaData.fetch(day.toDateTimeAtStartOfDay, region, addProductionData = true, cache = cache)))

   /** The sources of a daily run (the web application's cache filling): PV, wind and production, the cross-border
     * flows, and the prices when there is an API key. Elia's production data of the days before its PV and wind data
     * start is left out: a daily run only fills recent days.
     */
   def recentSources(
       region: String,
       parallelism: Int,
       today: LocalDate,
       apiKey: Option[String],
       cache: EliaCache = EliaCache.default,
       priceCache: PriceCache = PriceCache.default): Vector[Source] =
      Vector(eliaSource(region, parallelism, cache), crossBorderSource(parallelism, today, cache)) ++
         apiKey.map(pricesSource(_, priceCache))

   /** Elia's production data of the days before its PV and wind data start (only the web application shows those) */
   def productionSource(region: String, parallelism: Int, cache: EliaCache = EliaCache.default): Source =
      Source(
        name = "production",
        firstDay = ProductionFirstDay,
        isCached = day => cache.readProduction(day, region).isDefined,
        fetch = days => perDay(days, parallelism)(day => EliaData.fetchProduction(day, region, cache = cache)),
        lastDay = Some(EliaData.FirstDay.minusDays(1)))

   /** Elia's cross-border flows, up to the last day that is cached: until then, its near-real-time flows can still be
     * replaced by validated ones
     */
   def crossBorderSource(parallelism: Int, today: LocalDate, cache: EliaCache = EliaCache.default): Source =
      Source(
        name = "cross-border flows",
        firstDay = CrossBorder.FirstDay,
        isCached = day => cache.readCrossBorder(day).isDefined,
        fetch = days => perDay(days, parallelism)(day => CrossBorder.fetch(day, cache = cache, today = today)),
        lastDay = Some(crossBorderLastDay(today)))

   /** The last day of which the cross-border flows are cached (see [[EliaCache.isCrossBorderComplete]]) */
   def crossBorderLastDay(today: LocalDate): LocalDate = today.minusDays(EliaCache.MeasurementSettleDays + 1)

   /** ENTSO-E's day-ahead prices: the missing days of a chunk in one request */
   def pricesSource(apiKey: String, cache: PriceCache = PriceCache.default): Source =
      Source(
        name = "prices",
        firstDay = DayAheadPrices.FirstDay,
        isCached = day => cache.read(day).isDefined,
        fetch = days =>
           DayAheadPrices.fetchPeriodPerDay(days.head, days.last, apiKey, cache = cache) match
              case Success(results) =>
                 results.filter((day, _) => days.contains(day)).map((day, r) => day -> r.map(_ => ()))
              case Failure(reason) => days.map(_ -> Failure(reason)))

   /** Retrieves the days, up to `parallelism` at the same time, and gives the result of each */
   private def perDay[A](days: Vector[LocalDate], parallelism: Int)(fetch: LocalDate => Try[A]) =
      EliaData.fetchDays(days, parallelism)(day => Success(Try(fetch(day)).flatten.map(_ => ()))).get
