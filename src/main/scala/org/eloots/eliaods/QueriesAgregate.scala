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
         pDat: Option[EliaProductionDataElements] =
            if data(date).eliaProductionElements.isDefined then
               Some(
                  (eliaProductionBiomass = data(date).eliaProductionElements.get.eliaProductionBiomass,
                  eliaProductionEnergyStorage = data(date).eliaProductionElements.get.eliaProductionEnergyStorage,
                  eliaProductionNuclear = data(date).eliaProductionElements.get.eliaProductionNuclear,
                  eliaProductionWindOffshore = data(date).eliaProductionElements.get.eliaProductionWindOffshore,
                  eliaProductionWindOnshore = data(date).eliaProductionElements.get.eliaProductionWindOnshore,
                  eliaProductionFossilGas = data(date).eliaProductionElements.get.eliaProductionFossilGas,
                  eliaProductionFossilOil = data(date).eliaProductionElements.get.eliaProductionFossilOil,
                  eliaProductionHydroPumpedStorage = data(date).eliaProductionElements.get.eliaProductionHydroPumpedStorage,
                  eliaProductionHydroRunOfRiverAndPoundage = data(date).eliaProductionElements.get.eliaProductionHydroRunOfRiverAndPoundage,
                  eliaProductionOther = data(date).eliaProductionElements.get.eliaProductionOther,
                  eliaProductionWaste = data(date).eliaProductionElements.get.eliaProductionWaste,
                  eliaProductionSolar = data(date).eliaProductionElements.get.eliaProductionSolar))
            else
               None
      } yield {
         f"""${date.toString(CsvOutputDateTimeFmt)};""" +
         // Photovoltaic stats
         f"""$pvMeasured;$pvMostRecentForecast;$pvMonitoredCapacity;$pvLoadFactor%.6f;""" +
         // Wind stats
         f"""$windMeasured%.3f;$windMostRecentForecast%.3f;$windMonitoredCapacity%.3f;$windLoadFactor%.6f;""" +
         // Aggregate Photovoltaic/Wind stats
         f"""$agregateMeasured%.3f;$agregateMostRecentForecast%.3f;$agregateMonitoredCapacity%.3f;$agregateLoadFactor%.6f""" +
         // Maybe Production stats
         (if pDat.isDefined then
            val productionData = pDat.get
            ";" +
            f"""${productionData.eliaProductionBiomass}%.3f;${productionData.eliaProductionEnergyStorage}%.3f;${productionData.eliaProductionNuclear}%.3f;""" +
            f"""${productionData.eliaProductionWindOffshore}%.3f;${productionData.eliaProductionWindOnshore}%.3f;${productionData.eliaProductionFossilGas}%.3f;""" +
            f"""${productionData.eliaProductionFossilOil}%.3f;${productionData.eliaProductionHydroPumpedStorage}%.3f;${productionData.eliaProductionHydroRunOfRiverAndPoundage}%.3f;""" +
            f"""${productionData.eliaProductionOther}%.3f;${productionData.eliaProductionWaste}%.3f;${productionData.eliaProductionSolar}%.3f"""
         else
            "")
      }
         
      if noHeader then results
      else ("DateTime;" + agregateFullHeader(addProductionData)) +: results

   val agregateHeader =
      """PVW Agregate Measured;PVW Agregate Most Recent Forecast;PVW Agregate Monitored Capacity;PVW Agregate Load Factor"""
   def agregateFullHeader(addProductionHeader: Boolean) = 
      if addProductionHeader then
         QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader + ";" + QueriesProduction.productionHeader
      else
         QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader
