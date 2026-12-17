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

import scala.util.{Success, Try}

import sttp.client4.quick.*
import ujson.Value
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
      def from(dataSet: EliaWindDatasetCodes): Try[EliaWindData] =
         getDataFrom(dataSet, startDate, orderBy, groupBy, offset, limit, timezone, includeLinks, include_app_metas)
      val dataSet = selectDataset(startDate)
      from(dataSet).flatMap { data =>
         if hasData(data) then Success(data)
         else from(fallbackDataset(dataSet)).map(otherData => if hasData(otherData) then otherData else data)
      }
   end getData

   /** Elia publishes a day in its near-real-time dataset (ods086) first, and moves it to its historical dataset
     * (ods031) some hours after the day has ended: until then, the historical dataset has no samples for the day, and
     * the near-real-time dataset still has them. The dataset to try when the selected one has no values for the day.
     */
   def fallbackDataset(dataSet: EliaWindDatasetCodes): EliaWindDatasetCodes = dataSet match
      case ODS031 => ODS086
      case ODS086 => ODS031

   /** The dataset has values for the day: a monitored capacity for at least one sample */
   def hasData(data: EliaWindData): Boolean = data.values.exists(sample => !sample.windMonitoredCapacity.isNaN)

   private def getDataFrom(
       dataSet: EliaWindDatasetCodes,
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
         dataWind = fromRows(responseWindJson("results").arr.toVector)
      } yield dataWind
   end getDataFrom

   /** The wind data per sample time, from a row for offshore and one for onshore wind. The totals are sums of the
     * values that are available, and NaN when none is.
     */
   def fromRows(rows: Vector[Value]): EliaWindData =
      // The sum of the measurements of the wind farms is 0 when none of them was published (yet): count them
      def measured(row: Value): Double =
         if row.obj.get("windMeasuredCount").exists(_.num == 0) then Double.NaN
         else measuredValue(row("windMeasured"))

      rows.groupBy(row => DateTime.parse(row("datetime").str)).map { (sampleDateTime, parts) =>
         def total(value: Value => Double): Double =
            parts.map(value).filterNot(_.isNaN).reduceOption(_ + _).getOrElse(Double.NaN)
         def measuredPart(name: String): Double =
            parts.find(_("offshoreonshore").strOpt.contains(name)).fold(Double.NaN)(measured)

         val windMeasured = total(measured)
         val windMonitoredCapacity = total(row => valueOrNaN(row("windMonitoredCapacity")))
         sampleDateTime -> (
           windMeasured = windMeasured,
           windMeasuredOffshore = measuredPart("Offshore"),
           windMeasuredOnshore = measuredPart("Onshore"),
           windMostRecentForecast = total(row => valueOrNaN(row("windMostRecentForecast"))),
           windMonitoredCapacity = windMonitoredCapacity,
           windLoadFactor = windMeasured / windMonitoredCapacity)
      }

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
