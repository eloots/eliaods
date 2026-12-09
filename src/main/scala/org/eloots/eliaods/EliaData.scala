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

import scala.util.{Try, Success, Failure}

import org.joda.time.DateTime

/** Retrieves PV, wind and (optionally) production data for one day and merges them per sample time.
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

   def fetch(startDate: DateTime, region: String, addProductionData: Boolean): Try[EliaAgregateData] =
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
            case Some(productionKeySet) if pvKeySet != windData.keySet || pvKeySet != productionKeySet =>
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
                     productionSample = productionData(sampleDateTime)
                  } yield sampleDateTime -> ((pvSample, windSample, Some(productionSample)))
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
