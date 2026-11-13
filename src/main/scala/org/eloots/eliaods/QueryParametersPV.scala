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

object QueryParametersPV:

   enum EliaPVPDatasetCodes:
      case ODS032 // Photovoltaic power production on Belgian grid (Historical) - data up to 26/10/2026
      case ODS209 // Photovoltaic power production on Belgian grid (Historical) - data from 26/10/2026 onwards
      case ODS210 // Photovoltaic power production on Belgian grid (Near real-time)
      def name = this.toString.toLowerCase()
   export EliaPVPDatasetCodes._

   enum EliaWindDatasetCodes:
      case ODS086 // Wind power production on Belgian grid (Near real-time)
      case ODS031 // Wind power production on Belgian grid (Historical)
      def name = this.toString.toLowerCase()
   export EliaWindDatasetCodes._

   type EliaDatasetCodes = EliaPVPDatasetCodes | EliaWindDatasetCodes

   private val regionNameMapping = Map(
     "Antwerpen" -> "Antwerp",
     "VlaamsBrabant" -> "Flemish-Brabant",
     "Limburg" -> "Limburg",
     "Luxembourg" -> "Luxembourg",
     "OostVlaanderen" -> "East-Flanders",
     "WestVlaanderen" -> "West-Flanders",
     "Vlaanderen" -> "Flanders",
     "VlaamsBrabant" -> "Flemish-Brabant",
     "Liege" -> "Liège",
     "Hainaut" -> "Hainaut",
     "BrabantWallon" -> "Walloon-Brabant",
     "Brussel" -> "Brussels",
     "Namur" -> "Namur",
     "Belgium" -> "Belgium",
     "Wallonia" -> "Wallonia",
     "Flanders" -> "Flanders")

   def queryParams(
       dataSet: EliaDatasetCodes,
       startDateTime: String,
       orderBy: String,
       timezone: String,
       region: String,
       offset: Int,
       limit: Int,
       includeLinks: String,
       include_app_metas: String): Map[String, String | Int] =
      val genericQueryParams: MMap[String, String | Int] =
         MMap(
           "where" -> "",
           "order_by" -> orderBy,
           "timezone" -> timezone,
           "offset" -> offset,
           "limit" -> limit,
           "include_links" -> includeLinks,
           "include_app_metas" -> include_app_metas)
      dataSet match {
         case ODS032 =>
            genericQueryParams("where") = s"""region="${regionNameMapping(region)}" AND datetime>="$startDateTime" """
         case ODS209 | ODS210 =>
            genericQueryParams("where") =
               s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
         case _ =>
            genericQueryParams("where") =
               s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
      }
      genericQueryParams.toMap
