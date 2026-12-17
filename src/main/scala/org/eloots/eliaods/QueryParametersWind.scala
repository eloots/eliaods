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

import scala.collection.mutable.{Map => MMap}

object QueryParametersWind:

   enum EliaWindDatasetCodes:
      case ODS086 // Wind power production on Belgian grid (Near real-time)
      case ODS031 // Wind power production on Belgian grid (Historical)
      def name = this.toString.toLowerCase()
   export EliaWindDatasetCodes._

   def queryParams(
       dataSet: EliaWindDatasetCodes,
       startDateTime: String,
       endDateTime: String,
       orderBy: String,
       groupBy: String,
       timezone: String,
       offset: Int,
       limit: Int,
       includeLinks: String,
       include_app_metas: String): Map[String, String | Int] =
      val genericQueryParams: MMap[String, String | Int] =
         MMap(
           "select" -> "",
           "where" -> s"""datetime>="$startDateTime" AND datetime<"$endDateTime" """,
           "order_by" -> orderBy,
           "group_by" -> groupBy,
           "timezone" -> timezone,
           "offset" -> offset,
           "limit" -> limit,
           "include_links" -> includeLinks,
           "include_app_metas" -> include_app_metas)
      dataSet match {
         case ODS086 =>
            genericQueryParams("select") =
               s"""datetime, offshoreonshore, sum(realtime) as windMeasured, count(realtime) as windMeasuredCount, sum(monitoredcapacity) as windMonitoredCapacity, sum(mostrecentforecast) as windMostRecentForecast"""
         case ODS031 =>
            genericQueryParams("select") =
               s"""datetime, offshoreonshore, sum(measured) as windMeasured, count(measured) as windMeasuredCount, sum(monitoredcapacity) as windMonitoredCapacity, sum(mostrecentforecast) as windMostRecentForecast"""
      }
      genericQueryParams.toMap
