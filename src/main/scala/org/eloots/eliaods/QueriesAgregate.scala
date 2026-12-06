package org.eloots.eliaods

import org.eloots.eliaods.QueriesPV
import org.eloots.eliaods.QueriesWind

object QueriesAgregate:
   def formatResultsAgregate(data: EliaAgregateData, noHeader: Boolean): Vector[String] =
      val results = for {
         dates = data.keySet.toVector.sorted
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
         eliaProductionBiomass = data(date).eliaProductionElements.eliaProductionBiomass
         eliaProductionEnergyStorage = data(date).eliaProductionElements.eliaProductionEnergyStorage
         eliaProductionNuclear = data(date).eliaProductionElements.eliaProductionNuclear
         eliaProductionWindOffshore = data(date).eliaProductionElements.eliaProductionWindOffshore
         eliaProductionWindOnshore = data(date).eliaProductionElements.eliaProductionWindOnshore
         eliaProductionFossilGas = data(date).eliaProductionElements.eliaProductionFossilGas
         eliaProductionFossilOil = data(date).eliaProductionElements.eliaProductionFossilOil
         eliaProductionHydroPumpedStorage = data(date).eliaProductionElements.eliaProductionHydroPumpedStorage
         eliaProductionHydroRunOfRiverAndPoundage = data(date).eliaProductionElements.eliaProductionHydroRunOfRiverAndPoundage
         eliaProductionOther = data(date).eliaProductionElements.eliaProductionOther
         eliaProductionWaste = data(date).eliaProductionElements.eliaProductionWaste
         eliaProductionSolar = data(date).eliaProductionElements.eliaProductionSolar
      } yield f"""${date.toString(CsvOutputDateTimeFmt)};""" +
         // Photovoltaic stats
         f"""$pvMeasured;$pvMostRecentForecast;$pvMonitoredCapacity;$pvLoadFactor%.6f;""" +
         // Wind stats
         f"""$windMeasured%.3f;$windMostRecentForecast%.3f;$windMonitoredCapacity%.3f;$windLoadFactor%.6f;""" +
         // Aggregate Photovoltaic/Wind stats
         f"""$agregateMeasured%.3f;$agregateMostRecentForecast%.3f;$agregateMonitoredCapacity%.3f;$agregateLoadFactor%.6f;""" +
         // Production stats
         f"""$eliaProductionBiomass%.3f;$eliaProductionEnergyStorage%.3f;$eliaProductionNuclear%.3f;""" +
         f"""$eliaProductionWindOffshore%.3f;$eliaProductionWindOnshore%.3f;$eliaProductionFossilGas%.3f;""" +
         f"""$eliaProductionFossilOil%.3f;$eliaProductionHydroPumpedStorage%.3f;$eliaProductionHydroRunOfRiverAndPoundage%.3f;""" +
         f"""$eliaProductionOther%.3f;$eliaProductionWaste%.3f;$eliaProductionSolar%.3f"""
      if noHeader then results
      else ("DateTime;" + agregateFullHeader) +: results

   val agregateHeader =
      """PVW Agregate Measured;PVW Agregate Most Recent Forecast;PVW Agregate Monitored Capacity;PVW Agregate Load Factor"""
   val agregateFullHeader = QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader + ";" + QueriesProduction.productionHeader
