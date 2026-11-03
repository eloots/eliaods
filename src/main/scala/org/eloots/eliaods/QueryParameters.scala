package org.eloots.eliaods

import scala.collection.mutable.{Map => MMap}

object QueryParameters:

   enum EliaPVPDatasetCodes:
      case Ods032
      case Ods209
      case Ods210
      def ts = this.toString.toLowerCase()
   export EliaPVPDatasetCodes._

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
           "timezone" -> timezone,
           "offset" -> offset,
           "limit" -> limit,
           "include_links" -> includeLinks,
           "include_app_metas" -> include_app_metas)
      dataSet match {
         case "ods032" =>
            genericQueryParams("where") = s"""region="${regionNameMapping(region)}" AND datetime>="$startDateTime" """
         case "ods209" =>
            genericQueryParams("where") =
               s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
         case "ods210" =>
            genericQueryParams("where") =
               s"""region="$region" AND gridconnectiontype = "Total" AND datetime>="$startDateTime" """
         case _ => throw new IllegalArgumentException(s"Unknown dataset name: $dataSet")
      }
      genericQueryParams.toMap
