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

import QueryParameters.{Ods032, Ods209, Ods210}

val outputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd/HH:mm")

object Queries:

   def parseResponse(response: String) =
      scala.xml.XML.loadStringDocument(response)

   def getPrices(
       dataset: String,
       startDateTime: String,
       region: String,
       // gridconnectiontype: String,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): String =

      // val whereClause =
      //    s"""region="$region" AND gridconnectiontype = "$gridconnectiontype" AND datetime>="$startDateTime" """
      // println(s"WHERE CLAUSE: $whereClause")

      val queryParams = QueryParameters.queryParams(dataSet = dataset, startDateTime = startDateTime, orderBy = orderBy, timezone = timezone, region = region, offset = offset, limit = limit,includeLinks = includeLinks, include_app_metas = include_app_metas)
      println(s"QuetyParams = $queryParams")
      // val queryParams = Map(
      //   "where" -> whereClause,
      //   "order_by" -> orderBy,
      //   "timezone" -> timezone,
      //   "offset" -> offset,
      //   "limit" -> limit,
      //   "include_links" -> includeLinks,
      //   "include_app_metas" -> include_app_metas)

      // Data sets:
      // ODS032: Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data up to 26/10/2026
      // ODS209: Photovoltaic power production estimation and forecast on Belgian grid (Historical) - data from 26/10/2026 onwards
      // ODS210: Photovoltaic power production estimation and forecast on Belgian grid (Near real-time)
      val getRequest =
         quickRequest
            .get(uri"https://opendata.elia.be/api/explore/v2.1/catalog/datasets/$dataset/records?$queryParams")
            .contentType("application/json")
      println(s"GET request:\n$getRequest\n")
      val responseRaw = getRequest.send().body

      responseRaw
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

   def selectDataset(startDate: DateTime): String =
      println(s"startDate = $startDate\nNow       = ${DateTime.now()}\n")
      if startDate < DateTime.parse("20261026", inputDateFmt) then "ods032"
      else if startDate >= DateTime.now().withTimeAtStartOfDay() then "ods210"
      else "ods209"
