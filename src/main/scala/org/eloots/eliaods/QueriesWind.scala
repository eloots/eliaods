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

import scala.util.Try

import sttp.client4.quick.*
import scala.xml.NodeSeq

import com.github.nscala_time.time.Imports.*

import QueryParametersWind._
import org.joda.time.DateTime

object QueriesWind:
   def getData(
       startDate: DateTime,
       orderBy: String,
       groupBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): Try[EliaWindData] =

      val startDateTime = formattedPeriodDate(startDate)
      val endDateTime = formattedPeriodDate(startDate.plusDays(1))
      val dataSet: EliaWindDatasetCodes = selectDataset(startDate)

      val queryParams = QueryParametersWind.queryParams(
        dataSet = dataSet,
        startDateTime = startDateTime,
        endDateTime = endDateTime,
        orderBy = orderBy,
        groupBy = groupBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)

      val getRequest =
         quickRequest
            .get(uri"https://opendata.elia.be/api/explore/v2.1/catalog/datasets/${dataSet.name}/records?$queryParams")
            .contentType("application/json")
      for {
         responseWind <- Try(getRequest.send().body)
         responseWindJson = ujson.read(responseWind)
         dataWind: EliaWindData = (for {
            row <- responseWindJson("results").arr
            sampleDateTime = DateTime.parse(row("datetime").str)
            // The sum of the measurements of all wind farms is 0 when none of them was published (yet): count them
            windMeasured =
               if row.obj.get("windMeasuredCount").exists(_.num == 0) then Double.NaN
               else measuredValue(row("windMeasured"))
            windMonitoredCapacity = row("windMonitoredCapacity").num
            windMostRecentForecast = row("windMostRecentForecast").num
         } yield sampleDateTime -> (
           windMeasured = windMeasured,
           windMostRecentForecast = windMostRecentForecast,
           windMonitoredCapacity = windMonitoredCapacity,
           windLoadFactor = windMeasured / windMonitoredCapacity)).toMap
      } yield dataWind
   end getData

   def getElement(xml: NodeSeq, key: String): String =
      (xml \\ key).text

   def getTimestampFromPosition(startTime: DateTime, timeResolution: String, positions: Vector[Int]): Vector[String] =
      val timeIncrement = timeResolution match {
         case "PT15M"    => 15
         case "PT60M"    => 60
         case resolution =>
            throw IllegalArgumentException(s"Unknown time resolution: $resolution")
      }
      positions.map(position => (startTime + (timeIncrement * (position - 1)).minutes).toString(outputDateTimeFmt))

   def selectDataset(startDate: DateTime): EliaWindDatasetCodes =
      if startDate >= DateTime.now().withTimeAtStartOfDay() then ODS086 else ODS031

   def formatResultsWind(data: EliaWindData, noHeader: Boolean): Vector[String] =
      val results = for {
         dates = data.keySet.toVector.sorted
         date <- dates
         measured = data(date).windMeasured
         monitoredCapacity = data(date).windMonitoredCapacity
         mostRecentForecast = data(date).windMostRecentForecast
         loadFactor = data(date).windLoadFactor

      } yield f"""${date.toString(
           CsvOutputDateTimeFmt)};$measured%.3f;$mostRecentForecast%.3f;$monitoredCapacity%.3f;$loadFactor%.3f"""
      if noHeader then results.toVector
      else ("DateTime;" + windHeader) +: results.toVector

   val windHeader = "Wind Measured;Wind Most Recent Forecast;Wind Monitored capacity;Wind Loadfactor"
