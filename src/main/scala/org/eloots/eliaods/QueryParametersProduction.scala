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

object QueryParametersProduction:

   enum EliaProductionDatasetCodes:
      case ODS201 // Elia electrical energy production data
      def name = this.toString.toLowerCase()
   export EliaProductionDatasetCodes._

   def queryParams(
       dataSet: EliaProductionDatasetCodes,
       startDateTime: String,
       endDateTime: String,
       fueltypeentsoe: String,
       orderBy: String,
       timezone: String,
       offset: Int,
       limit: Int,
       includeLinks: String,
       include_app_metas: String): Map[String, String | Int] =
      val genericQueryParams: MMap[String, String | Int] =
         MMap(
           "select" -> "datetime, resolutioncode, fueltypeentsoe, fueltypepublication, generatedpower",
           "where" -> "",
           "order_by" -> orderBy,
           "timezone" -> timezone,
           "offset" -> offset,
           "limit" -> limit,
           "include_links" -> includeLinks,
           "include_app_metas" -> include_app_metas)
      dataSet match {
         case ODS201 =>
            genericQueryParams("where") =
               s"""datetime>="$startDateTime" AND datetime<"$endDateTime" AND fueltypeentsoe = "$fueltypeentsoe""""
      }
      genericQueryParams.toMap
