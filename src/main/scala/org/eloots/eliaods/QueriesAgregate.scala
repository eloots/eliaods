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

import org.eloots.eliaods.QueriesPV
import org.eloots.eliaods.QueriesWind

import org.joda.time.format.ISODateTimeFormat

val IsoNoMillis = ISODateTimeFormat.dateTimeNoMillis()

object QueriesAgregate:
   def formatResultsAgregate(data: EliaAgregateData, noHeader: Boolean, addProductionData: Boolean): Vector[String] =
      val dates = data.keySet.toVector.sorted
      val results = for {
         date <- dates
         pvMeasured = data(date).eliaPVDataElement.PVMeasured
         pvMonitoredCapacity = data(date).eliaPVDataElement.PVMonitoredCapacity
         pvMostRecentForecast = data(date).eliaPVDataElement.PVMostRecentForecast
         pvLoadFactor = data(date).eliaPVDataElement.PVLoadFactor
         windMeasured = data(date).eliaWindDataElement.windMeasured
         windMonitoredCapacity = data(date).eliaWindDataElement.windMonitoredCapacity
         windMostRecentForecast = data(date).eliaWindDataElement.windMostRecentForecast
         windLoadFactor = data(date).eliaWindDataElement.windLoadFactor
         agregateMeasured = pvMeasured + windMeasured
         agregateMostRecentForecast = pvMostRecentForecast + windMostRecentForecast
         agregateMonitoredCapacity = pvMonitoredCapacity + windMonitoredCapacity
         agregateLoadFactor = agregateMeasured / agregateMonitoredCapacity
         productionDataO: Option[EliaProductionDataElements] =
            data(date).eliaProductionElementsO match
               case Some(eliaProductionElements) =>
                  Some(
                    (
                      eliaProductionBiomass = eliaProductionElements.eliaProductionBiomass,
                      eliaProductionEnergyStorage = eliaProductionElements.eliaProductionEnergyStorage,
                      eliaProductionNuclear = eliaProductionElements.eliaProductionNuclear,
                      eliaProductionWindOffshore = eliaProductionElements.eliaProductionWindOffshore,
                      eliaProductionWindOnshore = eliaProductionElements.eliaProductionWindOnshore,
                      eliaProductionFossilGas = eliaProductionElements.eliaProductionFossilGas,
                      eliaProductionFossilOil = eliaProductionElements.eliaProductionFossilOil,
                      eliaProductionHydroPumpedStorage = eliaProductionElements.eliaProductionHydroPumpedStorage,
                      eliaProductionHydroRunOfRiverAndPoundage =
                         eliaProductionElements.eliaProductionHydroRunOfRiverAndPoundage,
                      eliaProductionOther = eliaProductionElements.eliaProductionOther,
                      eliaProductionWaste = eliaProductionElements.eliaProductionWaste,
                      eliaProductionSolar = eliaProductionElements.eliaProductionSolar,
                      eliaProductionAllRenewables = eliaProductionElements.eliaProductionAllRenewables,
                      eliaProductionAllRenewablesAndNuclear =
                         eliaProductionElements.eliaProductionAllRenewablesAndNuclear))
               case None =>
                  None
      } yield {
         f"""${date.toString(CsvOutputDateTimeFmt)};""" +
         f"""${IsoNoMillis.print(date)};""" +
         // Photovoltaic stats
         s"""${plain(pvMeasured)};${plain(pvMostRecentForecast)};${plain(pvMonitoredCapacity)};${decimals6(
              pvLoadFactor)};""" +
         // Wind stats
         s"""${decimals3(windMeasured)};${decimals3(windMostRecentForecast)};${decimals3(
              windMonitoredCapacity)};${decimals6(windLoadFactor)};""" +
         // Aggregate Photovoltaic/Wind stats
         s"""${decimals3(agregateMeasured)};${decimals3(agregateMostRecentForecast)};${decimals3(
              agregateMonitoredCapacity)};${decimals6(agregateLoadFactor)}""" +
         // Maybe Production stats
         (
           productionDataO match
              case Some(productionData) =>
                 ";" +
                 f"""${productionData.eliaProductionBiomass}%.3f;${productionData.eliaProductionEnergyStorage}%.3f;${productionData.eliaProductionNuclear}%.3f;""" +
                 f"""${productionData.eliaProductionWindOffshore}%.3f;${productionData.eliaProductionWindOnshore}%.3f;${productionData.eliaProductionFossilGas}%.3f;""" +
                 f"""${productionData.eliaProductionFossilOil}%.3f;${productionData.eliaProductionHydroPumpedStorage}%.3f;${productionData.eliaProductionHydroRunOfRiverAndPoundage}%.3f;""" +
                 f"""${productionData.eliaProductionOther}%.3f;${productionData.eliaProductionWaste}%.3f;${productionData.eliaProductionSolar}%.3f;""" +
                 f"""${productionData.eliaProductionAllRenewables}%.3f;${productionData.eliaProductionAllRenewablesAndNuclear}%.3f"""
              case None if addProductionData =>
                 // No production data for this sample: pgfplots skips "nan" values (e.g. with unbounded coords=jump)
                 ";" + Vector.fill(ProductionColumns)("nan").mkString(";")
              case None =>
                 ""
         )
      }

      if noHeader then results
      else ("DateTime;DateTime UTC;" + agregateFullHeader(addProductionData)) +: results

   // A value that is not available, e.g. a measurement that has not been published yet, is reported as "nan":
   // pgfplots skips such values (e.g. with unbounded coords=jump)
   private def plain(value: Double): String = if value.isNaN then "nan" else value.toString
   private def decimals3(value: Double): String = if value.isNaN then "nan" else f"$value%.3f"
   private def decimals6(value: Double): String = if value.isNaN then "nan" else f"$value%.6f"

   private val ProductionColumns = QueriesProduction.productionHeader.split(";").length

   val agregateHeader =
      """PVW Agregate Measured;PVW Agregate Most Recent Forecast;PVW Agregate Monitored Capacity;PVW Agregate Load Factor"""
   def agregateFullHeader(addProductionHeader: Boolean) =
      if addProductionHeader then
         QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader + ";" + QueriesProduction.productionHeader
      else QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader
