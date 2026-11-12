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

import sttp.client4.quick.*
import scala.xml.NodeSeq
import com.github.nscala_time.time.Imports.*
import org.joda.time.format.DateTimeFormatter
import org.joda.time.DateTime

import QueryParameters._

val outputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd/HH:mm")

object Queries:

   def parseResponse(response: String) =
      scala.xml.XML.loadStringDocument(response)

   def getPrices(
       dataset: EliaPVPDatasetCodes,
       startDateTime: String,
       region: String,
       // gridconnectiontype: String,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): String =

      val queryParams = QueryParameters.queryParams(
        dataSet = dataset,
        startDateTime = startDateTime,
        orderBy = orderBy,
        timezone = timezone,
        region = region,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)

      val getRequest =
         quickRequest
            .get(uri"https://opendata.elia.be/api/explore/v2.1/catalog/datasets/${dataset.name}/records?$queryParams")
            .contentType("application/json")
      // println(s"GET request:\n$getRequest\n")
      getRequest.send().body
   end getPrices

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
      // println(s"startDate = $startDate\nNow       = ${DateTime.now()}\n")
      if startDate < DateTime.parse("20261026", inputDateFmt) then ODS032
      else if startDate >= DateTime.now().withTimeAtStartOfDay() then ODS210
      else ODS209
