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

import scala.util.{Try, Success, Failure}

import sttp.client4.quick.*
import scala.xml.NodeSeq
import com.github.nscala_time.time.Imports.*
import org.joda.time.DateTime

import ujson.Value

import QueryParametersProduction._

object QueriesProduction:
   // Assumption: Data elements for a fuel type may not be available for (some of) the samples of the given start
   // date. In that case, the missing data for that fuel type are set to 0.0d. The sample times of the overall
   // reported data are those for which data is available for at least one fuel type.
   def getData(
       startDate: DateTime,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): Try[EliaProductionData] =

      val eliaProductionBiomassT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Biomass",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionEnergyStorageT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Energy Storage",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionNuclearT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Nuclear",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionWindOffshoreT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Wind Offshore",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionWindOnshoreT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Wind Onshore",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionFossilOilT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Fossil Oil",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionFossilGasT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Fossil Gas",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionHydroPumpedStorageT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Hydro Pumped Storage",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionHydroRunOfRiverAndPoundageT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Hydro Run-of-river and poundage",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionOtherT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Other",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionWasteT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Waste",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)
      val eliaProductionSolarT = getDataElement(
        startDate = startDate,
        fueltypeentsoe = "Solar",
        orderBy = orderBy,
        timezone = timezone,
        offset = offset,
        limit = limit,
        includeLinks = includeLinks,
        include_app_metas = include_app_metas)

      for {
         eliaProductionBiomass <- eliaProductionBiomassT
         eliaProductionEnergyStorage <- eliaProductionEnergyStorageT
         eliaProductionNuclear <- eliaProductionNuclearT
         eliaProductionWindOffshore <- eliaProductionWindOffshoreT
         eliaProductionWindOnshore <- eliaProductionWindOnshoreT
         eliaProductionFossilGas <- eliaProductionFossilGasT
         eliaProductionFossilOil <- eliaProductionFossilOilT
         eliaProductionHydroPumpedStorage <- eliaProductionHydroPumpedStorageT
         eliaProductionHydroRunOfRiverAndPoundage <- eliaProductionHydroRunOfRiverAndPoundageT
         eliaProductionOther <- eliaProductionOtherT
         eliaProductionWaste <- eliaProductionWasteT
         eliaProductionSolar <- eliaProductionSolarT
         data: EliaProductionData =
            (for {
               dt <- Vector(
                 eliaProductionBiomass,
                 eliaProductionEnergyStorage,
                 eliaProductionNuclear,
                 eliaProductionWindOffshore,
                 eliaProductionWindOnshore,
                 eliaProductionFossilGas,
                 eliaProductionFossilOil,
                 eliaProductionHydroPumpedStorage,
                 eliaProductionHydroRunOfRiverAndPoundage,
                 eliaProductionOther,
                 eliaProductionWaste,
                 eliaProductionSolar).flatMap(_.keySet).distinct.sorted
            } yield dt -> {
               val eliaProductionBiomassElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionBiomass, dt)
               val eliaProductionEnergyStorageElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionEnergyStorage, dt)
               val eliaProductionNuclearElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionNuclear, dt)
               val eliaProductionWindOffshoreElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionWindOffshore, dt)
               val eliaProductionWindOnshoreElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionWindOnshore, dt)
               val eliaProductionFossilGasElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionFossilGas, dt)
               val eliaProductionFossilOilElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionFossilOil, dt)
               val eliaProductionHydroPumpedStorageElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionHydroPumpedStorage, dt)
               val eliaProductionHydroRunOfRiverAndPoundageElement =
                  productionElementGeneratedPowerWithDefaultZero(eliaProductionHydroRunOfRiverAndPoundage, dt)
               val eliaProductionOtherElement = productionElementGeneratedPowerWithDefaultZero(eliaProductionOther, dt)
               val eliaProductionWasteElement = productionElementGeneratedPowerWithDefaultZero(eliaProductionWaste, dt)
               val eliaProductionSolarElement = productionElementGeneratedPowerWithDefaultZero(eliaProductionSolar, dt)
               val eliaProductionAllRenewablesElement =
                  eliaProductionBiomassElement + eliaProductionEnergyStorageElement +
                     eliaProductionWindOffshoreElement + eliaProductionWindOnshoreElement +
                     eliaProductionHydroPumpedStorageElement + eliaProductionHydroRunOfRiverAndPoundageElement +
                     eliaProductionWasteElement + eliaProductionSolarElement
               val eliaProductionAllRenewablesAndNuclearElement =
                  eliaProductionAllRenewablesElement + eliaProductionNuclearElement
               (
                 eliaProductionBiomass = eliaProductionBiomassElement,
                 eliaProductionEnergyStorage = eliaProductionEnergyStorageElement,
                 eliaProductionNuclear = eliaProductionNuclearElement,
                 eliaProductionWindOffshore = eliaProductionWindOffshoreElement,
                 eliaProductionWindOnshore = eliaProductionWindOnshoreElement,
                 eliaProductionFossilGas = eliaProductionFossilGasElement,
                 eliaProductionFossilOil = eliaProductionFossilOilElement,
                 eliaProductionHydroPumpedStorage = eliaProductionHydroPumpedStorageElement,
                 eliaProductionHydroRunOfRiverAndPoundage = eliaProductionHydroRunOfRiverAndPoundageElement,
                 eliaProductionOther = eliaProductionOtherElement,
                 eliaProductionWaste = eliaProductionWasteElement,
                 eliaProductionSolar = eliaProductionSolarElement,
                 eliaProductionAllRenewables = eliaProductionAllRenewablesElement,
                 eliaProductionAllRenewablesAndNuclear = eliaProductionAllRenewablesAndNuclearElement)
            }).toMap
      } yield data

   def productionElementGeneratedPowerWithDefaultZero(
       data: Map[DateTime, EliaProductionDataElementPower],
       dt: DateTime): Double =
      Try(data(dt).generatedPower) match
         case Success(value) => value
         case Failure(_)     => 0.0d

   def getDataElement(
       startDate: DateTime,
       fueltypeentsoe: String,
       orderBy: String,
       offset: Int,
       limit: Int,
       timezone: String,
       includeLinks: String,
       include_app_metas: String): Try[Map[DateTime, EliaProductionDataElementPower]] =

      val dataSet = selectDataset(startDate)
      val startDateTime = formattedPeriodDate(startDate)
      val endDateTime = formattedPeriodDate(startDate.plusDays(1))

      val queryParams = QueryParametersProduction.queryParams(
        dataSet = dataSet,
        startDateTime = startDateTime,
        endDateTime = endDateTime,
        fueltypeentsoe = fueltypeentsoe,
        orderBy = orderBy,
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
         responseProduction <- Try(getRequest.send().body)
         responseProductionJson = ujson.read(responseProduction)

         dataProduction: Map[DateTime, EliaProductionDataElementPower] = (for {
            row <- responseProductionJson("results").arr
            sampleDateTime = DateTime.parse(row("datetime").str)
            generatedPower = realtimeValue(row("generatedpower"))
         } yield sampleDateTime -> (generatedPower = generatedPower)).toMap
      } yield dataProduction
   end getDataElement

   @annotation.nowarn
   def selectDataset(startDate: DateTime): EliaProductionDatasetCodes =
      ODS201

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

   val productionHeader =
      "Production Biomass;Production Energy Storage;Production Nuclear;Production Wind Offshore;Production Wind Onshore;Production Fossil Gas;Production Fossil Oil;Production Hydro Pumped Storage;Production Hydro RunOf River And Poundage;Production Other;Production Waste;Production Solar;Production All Renewables;Production All Renewables And Nuclear"
