package org.eloots.eliaods

import scala.collection.mutable.{Map => MMap}

object QueryParameters:
   def queryParams(
       dataSet: String,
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
           "region" -> region,
           "timezone" -> timezone,
           "offset" -> offset,
           "limit" -> limit,
           "include_links" -> includeLinks,
           "include_app_metas" -> include_app_metas)
      dataSet match {
         case "ods032" => genericQueryParams("where") = s"""region="$region" AND datetime>="$startDateTime" """
         case "ods209" => genericQueryParams("where") = s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
         case "ods210" => genericQueryParams("where") = s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
         case _        => throw new IllegalArgumentException(s"Unknown dataset name: $dataSet")
      }
      ???
