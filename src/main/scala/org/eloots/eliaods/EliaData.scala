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

   /** The data for the day of `startDate`: from the cache if that day was retrieved before, otherwise from Elia.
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
       cache: EliaCache = EliaCache.default): Try[EliaAgregateData] =
      val date = startDate.toLocalDate
      val cached = if refreshCache then None else cache.read(date, region, addProductionData)
      cached match
         case Some(data) => Success(data)
         case None       =>
            val fetched = fetchFromElia(startDate, region, addProductionData)
            fetched.foreach { data =>
               // Best effort: a failure to write the cache must not fail the request
               if EliaCache.isComplete(date, data) then cache.write(date, region, data, addProductionData): Unit
            }
            fetched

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

   def fetchFromElia(startDate: DateTime, region: String, addProductionData: Boolean): Try[EliaAgregateData] =
      val pvData = QueriesPV.getData(
        startDate = startDate,
        region = region,
        orderBy = "datetime",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = SamplesPerDay,
        includeLinks = "false",
        include_app_metas = "false")

      val windData = QueriesWind.getData(
        startDate = startDate,
        orderBy = "datetime",
        groupBy = "datetime",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = SamplesPerDay,
        includeLinks = "false",
        include_app_metas = "false")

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

   /** PV and wind data must be available for the same sample times. Production data may be missing for some of these
     * (Elia's production data sometimes has gaps): those samples are reported without production data.
     */
   def checkConsistency(
       pvDataT: Try[EliaPVData],
       windDataT: Try[EliaWindData],
       productionDataOT: Option[Try[EliaProductionData]]): Try[Unit] =
      for {
         pvData <- pvDataT
         windData <- windDataT
         productionKeySetO <- productionDataOT match
            case Some(productionDataT) => productionDataT.map(productionData => Some(productionData.keySet))
            case None                  => Success(None)
         pvKeySet = pvData.keySet
         _ <- productionKeySetO match
            case Some(productionKeySet) if pvKeySet != windData.keySet || !productionKeySet.exists(pvKeySet.contains) =>
               Failure(InconsistentDataException("No PV/Wind energy and production data found for the specified date"))
            case None if pvKeySet != windData.keySet =>
               Failure(InconsistentDataException("No PV/Wind energy data found for the specified date"))
            case _ =>
               Success(())
      } yield ()

   def mergeData(
       pvDataT: Try[EliaPVData],
       windDataT: Try[EliaWindData],
       productionDataOT: Option[Try[EliaProductionData]]): Try[EliaAgregateData] =
      productionDataOT match
         case Some(productionDataT) =>
            for {
               pvData <- pvDataT
               windData <- windDataT
               productionData <- productionDataT
               sampleDateTimes = pvData.keySet.toVector.sorted
               mergedData =
                  for {
                     sampleDateTime <- sampleDateTimes
                     pvSample = pvData(sampleDateTime)
                     windSample = windData(sampleDateTime)
                     productionSampleO = productionData.get(sampleDateTime)
                  } yield sampleDateTime -> ((pvSample, windSample, productionSampleO))
            } yield mergedData.toMap
         case None =>
            for {
               pvData <- pvDataT
               windData <- windDataT
               sampleDateTimes = pvData.keySet.toVector.sorted
               mergedData =
                  for {
                     sampleDateTime <- sampleDateTimes
                     pvSample = pvData(sampleDateTime)
                     windSample = windData(sampleDateTime)
                  } yield sampleDateTime -> ((pvSample, windSample, None))
            } yield mergedData.toMap
