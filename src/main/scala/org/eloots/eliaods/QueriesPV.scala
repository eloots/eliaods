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
import scala.xml.NodeSeq
import com.github.nscala_time.time.Imports.*
import org.joda.time.format.DateTimeFormatter
import org.joda.time.DateTime

import ujson.Value

import QueryParametersPV._

val outputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd/HH:mm")

/** A measurement that has not been published (yet), e.g. for the rest of today or for a day in the future, of which
  * only forecasts are available
  */
def measuredValue(in: Value): Double = valueOrNaN(in)

/** A value that may be missing (null), e.g. in a dataset that does not have the day's values yet: NaN, reported as not
  * available
  */
def valueOrNaN(in: Value): Double =
   if in.isNull then Double.NaN else in.num

/** A PV measurement: like [[measuredValue]], except that a quarter hour of the night that has ended is 0, as PV panels
  * produce nothing then. Elia's history has unpublished measurements at night (e.g. 23:45 on 2024-10-15).
  */
def measuredPVValue(in: Value, start: DateTime, now: DateTime = DateTime.now()): Double =
   if in.isNull && !start.plusMinutes(15).isAfter(now) && SolarDay.isNight(start) then 0.0 else measuredValue(in)

def realtimeValue(in: Value): Double =
   if in.isNull then 0 else in.num

object QueriesPV:

   def getData(
       startDate: DateTime,
       region: String,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): Try[EliaPVData] =
      def from(dataSet: EliaPVPDatasetCodes): Try[EliaPVData] =
         getDataFrom(dataSet, startDate, region, orderBy, offset, limit, timezone, includeLinks, include_app_metas)
      val dataSet = selectDataset(startDate)
      from(dataSet).flatMap { data =>
         fallbackDataset(dataSet) match
            case Some(other) if !hasData(data) =>
               from(other).map(otherData => if hasData(otherData) then otherData else data)
            case _ => Success(data)
      }
   end getData

   /** Elia publishes a day in its near-real-time dataset (ods210) first, and moves it to its historical dataset
     * (ods209) some hours after the day has ended: until then, the historical dataset has the day's samples without
     * values, and the near-real-time dataset still has them. The dataset to try when the selected one has no values for
     * the day.
     */
   def fallbackDataset(dataSet: EliaPVPDatasetCodes): Option[EliaPVPDatasetCodes] = dataSet match
      case ODS209 => Some(ODS210)
      case ODS210 => Some(ODS209)
      case ODS032 => None

   /** The dataset has values for the day: a monitored capacity for at least one sample */
   def hasData(data: EliaPVData): Boolean = data.values.exists(sample => !sample.PVMonitoredCapacity.isNaN)

   private def getDataFrom(
       dataSet: EliaPVPDatasetCodes,
       startDate: DateTime,
       region: String,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): Try[EliaPVData] =
      val startDateTime = formattedPeriodDate(startDate)
      val endDateTime = formattedPeriodDate(startDate.plusDays(1))

      val queryParams = QueryParametersPV.queryParams(
        dataSet = dataSet,
        startDateTime = startDateTime,
        endDateTime = endDateTime,
        orderBy = orderBy,
        timezone = timezone,
        region = region,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)

      val getRequest =
         quickRequest
            .get(uri"https://opendata.elia.be/api/explore/v2.1/catalog/datasets/${dataSet.name}/records?$queryParams")
            .contentType("application/json")

      for {
         responsePV <- Try(getRequest.send().body)
         responsePVJson = ujson.read(responsePV)
         measuredPVField = dataSet match {
            case ODS032 | ODS210 => "measured"
            case ODS209          => "measured_upscaled"
         }
         dataPV: EliaPVData = (for {
            row <- responsePVJson("results").arr
            sampleDateTime = DateTime.parse(row("datetime").str)
            measured = measuredPVValue(row(measuredPVField), sampleDateTime)
            monitoredCapacity = valueOrNaN(row("monitoredcapacity"))
            mostRecentForecast = valueOrNaN(row("mostrecentforecast"))
         } yield sampleDateTime -> (
           PVMeasured = measured,
           PVMostRecentForecast = mostRecentForecast,
           PVMonitoredCapacity = monitoredCapacity,
           PVLoadFactor = measured / monitoredCapacity)).toMap
      } yield dataPV
   end getDataFrom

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

   def selectDataset(startDate: DateTime): EliaPVPDatasetCodes =
      if startDate < DateTime.parse("20261026", inputDateFmt) then ODS032
      else if startDate >= DateTime.now().withTimeAtStartOfDay() then ODS210
      else ODS209

   def formatResultsPV(data: EliaPVData, noHeader: Boolean): Vector[String] =
      val results = for {
         dates = data.keySet.toVector.sorted
         date <- dates
         measured = data(date).PVMeasured
         monitoredCapacity = data(date).PVMonitoredCapacity
         mostRecentForecast = data(date).PVMostRecentForecast
         loadFactor = data(date).PVLoadFactor

      } yield f"""${date.toString(
           CsvOutputDateTimeFmt)};$measured;$mostRecentForecast;$monitoredCapacity;$loadFactor%.3f"""
      if noHeader then results
      else ("DateTime;" + PVHeader) +: results

   val PVHeader = "PV Measured;PV Most Recent Forecast;PV Monitored capacity;PV Loadfactor"
