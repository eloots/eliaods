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
