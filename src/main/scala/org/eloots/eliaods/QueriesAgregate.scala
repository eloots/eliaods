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
      } yield f"""${date.toString(CsvOutputDateTimeFmt)};""" +
         f"""$pvMeasured;$pvMostRecentForecast;$pvMonitoredCapacity;$pvLoadFactor%.6f;""" +
         f"""$windMeasured%.3f;$windMostRecentForecast%.3f;$windMonitoredCapacity%.3f;$windLoadFactor%.6f;""" +
         f"""$agregateMeasured%.3f;$agregateMostRecentForecast%.3f;$agregateMonitoredCapacity%.3f;$agregateLoadFactor%.6f"""
      if noHeader then results
      else ("DateTime;" + agregateFullHeader) +: results

   val agregateHeader =
      """Agregate Measured;Agregate Most Recent Forecast;Agregate Monitored Capacity;Agregate Load Factor"""
   val agregateFullHeader = QueriesPV.PVHeader + ";" + QueriesWind.windHeader + ";" + agregateHeader
