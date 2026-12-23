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

import java.util.concurrent.Executors

import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.util.{Try, Success, Failure}

import org.joda.time.{DateTime, LocalDate}

/** Retrieves PV, wind and (optionally) production data for one day or a period of days and merges them per sample time.
  *
  * Shared by the command line tool and the web application: it never exits the JVM, failures are reported as a
  * `Failure`.
  */
object EliaData:

   /** Maximum number of samples requested from each dataset. A day at a 15 minute resolution has 96 samples, 92 on the
     * day daylight saving time starts and 100 on the day it ends. 100 is also the maximum number of records the Elia
     * open data API returns without paging. The queries select exactly one day, so no samples of the next day are
     * returned.
     */
   val SamplesPerDay = 100

   /** The datasets returned samples for different sets of timestamps, typically because the requested day has no (or
     * only partial) data yet
     */
   final class InconsistentDataException(message: String) extends RuntimeException(message)

   /** The data of the given day of a period could not be retrieved */
   final case class DayFetchException(date: LocalDate, reason: Throwable)
       extends RuntimeException(s"$date: ${reason.getMessage}", reason)

   /** Maximum number of days in a period */
   val MaxPeriodDays = 31

   /** The first day Elia has PV and wind data for. Its production data starts earlier (2020-01-01), but is reported
     * together with PV and wind.
     */
   val FirstDay: LocalDate = LocalDate(2020, 10, 1)

   /** Number of days after today that can be requested. Elia's wind forecasts reach about 6 days ahead: one day less,
     * so that the last day has a forecast at any time of the day
     */
   val MaxForecastDays = 5

   /** Elia refreshes its near-real-time datasets every few minutes by emptying and refilling them, in date order. This
     * takes some 20 seconds, in which days are missing or incomplete: how often, and after how many milliseconds, to
     * ask again.
     */
   private[eliaods] val RefreshRetries = 6
   private[eliaods] val RefreshPauseMillis = 5000L

   /** Default number of days of a period that are retrieved in parallel */
   val DefaultParallelism = 4

   /** The days from `start` up to and including `end` */
   def days(start: LocalDate, end: LocalDate): Vector[LocalDate] =
      Iterator.iterate(start)(_.plusDays(1)).takeWhile(!_.isAfter(end)).toVector

   /** The data for the days from `startDate` up to and including `endDate`, retrieved day by day (so cached days are
     * reused) with up to `parallelism` days retrieved at the same time. Fails if the data of any day cannot be
     * retrieved: the failure is a [[DayFetchException]] naming the first such day.
     */
   def fetchPeriod(
       startDate: LocalDate,
       endDate: LocalDate,
       region: String,
       addProductionData: Boolean,
       refreshCache: Boolean = false,
       parallelism: Int = DefaultParallelism,
       cache: EliaCache = EliaCache.default): Try[EliaAgregateData] =
      for {
         period <- validatePeriod(startDate, endDate)
         results <- fetchDays(period, parallelism)(day =>
            fetch(day.toDateTimeAtStartOfDay, region, addProductionData, refreshCache, cache))
      } yield results.flatMap((_, data) => data).toMap

   /** The days from `startDate` up to and including `endDate`; fails when the end date is before the start date or the
     * period has more than [[MaxPeriodDays]] days
     */
   def validatePeriod(startDate: LocalDate, endDate: LocalDate): Try[Vector[LocalDate]] =
      val period = days(startDate, endDate)
      if period.isEmpty then
         Failure(IllegalArgumentException(s"The end date ($endDate) is before the start date ($startDate)"))
      else if period.size > MaxPeriodDays then
         Failure(
           IllegalArgumentException(
             s"A period can have at most $MaxPeriodDays days ($startDate - $endDate has ${period.size})"))
      else Success(period)

   /** Why Elia cannot have data for the whole period, if so: it starts too early or ends too late */
   def outOfRange(
       startDate: LocalDate,
       endDate: LocalDate,
       addProductionData: Boolean,
       today: LocalDate): Option[String] =
      val lastDay = today.plusDays(MaxForecastDays)
      if startDate.isBefore(FirstDay) then
         Some(s"Elia's PV and wind data start on $FirstDay, the period starts on $startDate.")
      else if addProductionData && endDate.isAfter(today) then
         // Elia publishes production data afterwards only; for days after today it only publishes PV and wind forecasts
         Some(
           s"Production data (-ap) is only available up to today ($today), the period ends on $endDate. " +
              "Without -ap, PV and wind forecasts can be reported for days after today.")
      else if endDate.isAfter(lastDay) then
         Some(
           s"PV and wind forecasts can be reported up to $MaxForecastDays days ahead ($lastDay), " +
              s"the period ends on $endDate.")
      else None

   /** Retrieves the given days with `fetchDay`, up to `parallelism` days at the same time. Fails if any day fails: the
     * failure is a [[DayFetchException]] naming the first such day.
     */
   def fetchDays[A](period: Vector[LocalDate], parallelism: Int)(
       fetchDay: LocalDate => Try[A]): Try[Vector[(LocalDate, A)]] =
      val executor = Executors.newFixedThreadPool(parallelism.max(1).min(period.size.max(1)))
      given ExecutionContext = ExecutionContext.fromExecutor(executor)
      try
         val results =
            Await.result(Future.sequence(period.map(day => Future(day -> Try(fetchDay(day)).flatten))), Duration.Inf)
         results
            .collectFirst { case (day, Failure(reason)) => Failure(DayFetchException(day, reason)) }
            .getOrElse(Success(results.map((day, result) => day -> result.get)))
      finally executor.shutdown()

   /** The data for the day of `startDate`: from the cache if that day was retrieved before, otherwise from Elia,
     * complemented with the PV and wind data sampled during the day ([[PVWindSamples]]) where Elia has no measurements.
     *
     * @param refreshCache
     *   ignore cached data: always retrieve the data from Elia (and update the cache)
     * @param cache
     *   where complete days are cached
     */
   def fetch(
       startDate: DateTime,
       region: String,
       addProductionData: Boolean,
       refreshCache: Boolean = false,
       cache: EliaCache = EliaCache.default,
       today: LocalDate = LocalDate.now(EliaCache.BelgianTimeZone)): Try[EliaAgregateData] =
      val date = startDate.toLocalDate
      val cached = if refreshCache then None else cache.read(date, region, addProductionData)
      cached match
         case Some(data) => Success(data)
         case None       =>
            val fetched = fetchFromElia(startDate, region, addProductionData)
            fetched.foreach { data =>
               // Best effort: a failure to write the cache must not fail the request. Only Elia's own data is cached.
               if EliaCache.isComplete(date, data, today, addProductionData) then
                  cache.write(date, region, data, addProductionData): Unit
            }
            complementWithSamples(date, region, fetched, cache, today)

   /** Elia's data of the day, complemented with the PV and wind samples of the day, if any. A day without PV data at
     * Elia consists of the samples only. Once Elia has every measurement of the day, the samples are discarded.
     */
   def complementWithSamples(
       date: LocalDate,
       region: String,
       fetched: Try[EliaAgregateData],
       cache: EliaCache,
       today: LocalDate): Try[EliaAgregateData] =
      val samples =
         if region == PVWindSamples.Region && PVWindSamples.usesSamples(date, today) then cache.readSampledPVWind(date)
         else None
      samples match
         case None          => fetched
         case Some(sampled) =>
            fetched match
               case Success(data) =>
                  if PVWindSamples.hasAllMeasurements(date, data) then cache.deleteSampledPVWind(date): Unit
                  Success(PVWindSamples.complement(data, sampled))
               case Failure(_: InconsistentDataException) => Success(sampled)
               case failure                               => failure

   /** The production data of the given day on its own, independent of PV and wind data (which start later): from the
     * cache if available, otherwise from Elia. Samples for which Elia has no production data are left out.
     */
   def fetchProduction(
       date: LocalDate,
       region: String,
       refreshCache: Boolean = false,
       cache: EliaCache = EliaCache.default): Try[EliaProductionData] =
      val cached = if refreshCache then None else cache.readProduction(date, region)
      cached match
         case Some(data) => Success(data)
         case None       =>
            val fetched = QueriesProduction.getData(
              startDate = date.toDateTimeAtStartOfDay,
              orderBy = "datetime",
              timezone = "Europe/Berlin",
              offset = 0,
              limit = SamplesPerDay,
              includeLinks = "false",
              include_app_metas = "false")
            fetched.foreach { data =>
               // Best effort: a failure to write the cache must not fail the request
               if EliaCache.isProductionComplete(date, data) then cache.writeProduction(date, region, data): Unit
            }
            fetched

   /** The result of `fetch`, repeated up to `retries` times, after a pause, while it is not complete */
   def retryUntil[A](complete: A => Boolean, retries: Int, pauseMillis: Long)(fetch: => A): A =
      val result = fetch
      if complete(result) || retries <= 0 then result
      else
         Thread.sleep(pauseMillis)
         retryUntil(complete, retries - 1, pauseMillis)(fetch)

   def fetchFromElia(startDate: DateTime, region: String, addProductionData: Boolean): Try[EliaAgregateData] =
      // Today and later days come from the datasets Elia refreshes: an incomplete day is most likely being refilled
      val date = startDate.toLocalDate
      val retries = if date.isBefore(LocalDate.now(EliaCache.BelgianTimeZone)) then 0 else RefreshRetries
      val samples = EliaCache.expectedSamples(date)

      def pvFromElia = QueriesPV.getData(
        startDate = startDate,
        region = region,
        orderBy = "datetime",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = SamplesPerDay,
        includeLinks = "false",
        include_app_metas = "false")

      def windFromElia = QueriesWind.getData(
        startDate = startDate,
        orderBy = "datetime",
        groupBy = "datetime, offshoreonshore",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = 2 * SamplesPerDay, // offshore and onshore
        includeLinks = "false",
        include_app_metas = "false")

      def complete[A](data: Try[Map[DateTime, A]]): Boolean = data.fold(_ => true, _.size >= samples)
      val pvData = retryUntil[Try[EliaPVData]](complete, retries, RefreshPauseMillis)(pvFromElia)
      val windData = retryUntil[Try[EliaWindData]](complete, retries, RefreshPauseMillis)(windFromElia)

      val productionData = if addProductionData then
         Some(
           QueriesProduction.getData(
             startDate = startDate,
             orderBy = "datetime",
             timezone = "Europe/Berlin",
             offset = 0,
             limit = SamplesPerDay,
             includeLinks = "false",
             include_app_metas = "false"))
      else None

      for {
         _ <- checkConsistency(pvData, windData, productionData)
         merged <- mergeData(pvData, windData, productionData)
      } yield merged

   /** The wind values of a sample Elia has no wind data for: shown as a gap */
   val MissingWind: EliaWindDataElements = (
     windMeasured = Double.NaN,
     windMeasuredOffshore = Double.NaN,
     windMeasuredOnshore = Double.NaN,
     windMostRecentForecast = Double.NaN,
     windMonitoredCapacity = Double.NaN,
     windLoadFactor = Double.NaN)

   /** A day needs PV data: its sample times are those of the day. Wind data may be missing for some or all of them:
     * when Elia moves a day from its near-real-time wind dataset to its historical one, a few hours after midnight, the
     * day is in neither for a while. Those samples are reported without wind data (NaN). Production data may be missing
     * for some samples as well (Elia's production data sometimes has gaps): those samples are reported without
     * production data.
     */
   def checkConsistency(
       pvDataT: Try[EliaPVData],
       windDataT: Try[EliaWindData],
       productionDataOT: Option[Try[EliaProductionData]]): Try[Unit] =
      for {
         pvData <- pvDataT
         _ <- windDataT
         productionKeySetO <- productionDataOT match
            case Some(productionDataT) => productionDataT.map(productionData => Some(productionData.keySet))
            case None                  => Success(None)
         pvKeySet = pvData.keySet
         _ <- productionKeySetO match
            case Some(productionKeySet) if pvKeySet.isEmpty || !productionKeySet.exists(pvKeySet.contains) =>
               Failure(InconsistentDataException("No PV/Wind energy and production data found for the specified date"))
            case None if pvKeySet.isEmpty =>
               Failure(InconsistentDataException("No PV/Wind energy data found for the specified date"))
            case _ =>
               Success(())
      } yield ()

   def mergeData(
       pvDataT: Try[EliaPVData],
       windDataT: Try[EliaWindData],
       productionDataOT: Option[Try[EliaProductionData]]): Try[EliaAgregateData] =
      for {
         pvData <- pvDataT
         windData <- windDataT
         productionDataO <- productionDataOT match
            case Some(productionDataT) => productionDataT.map(Some(_))
            case None                  => Success(None)
      } yield pvData.map { (sampleDateTime, pvSample) =>
         val windSample = windData.getOrElse(sampleDateTime, MissingWind)
         sampleDateTime -> ((pvSample, windSample, productionDataO.flatMap(_.get(sampleDateTime))))
      }
