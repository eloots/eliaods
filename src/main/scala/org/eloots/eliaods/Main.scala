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
import com.github.nscala_time.time.Imports.*
import org.joda.time.format.DateTimeFormatter
import org.joda.time.Instant

import caseapp.core.app.Command
import caseapp.core.argparser.{ArgParser, SimpleArgParser}
import caseapp.core.Error
import caseapp.Hidden

import caseapp.{Name, RemainingArgs, ValueDescription}

import org.joda.time.DateTime

val CsvOutputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd HH:mm")

type EliaPVDataElements =
   (PVMeasured: Double, PVMostRecentForecast: Double, PVMonitoredCapacity: Double, PVLoadFactor: Double)
type EliaPVData = Map[DateTime, EliaPVDataElements]

type EliaWindDataElements =
   (windMeasured: Double, windMostRecentForecast: Double, windMonitoredCapacity: Double, windLoadFactor: Double)
type EliaWindData = Map[DateTime, EliaWindDataElements]

type EliaAgregateDataElements = (
    eliaPVDataElement: EliaPVDataElements,
    eliaWindDataElement: EliaWindDataElements,
    eliaProductionElementsO: Option[EliaProductionDataElements])
type EliaAgregateData = Map[DateTime, EliaAgregateDataElements]

type EliaProductionDataElementPower = (generatedPower: Double)
type EliaProductionDataElement = Map[DateTime, EliaProductionDataElementPower]

type EliaProductionDataElements = (
    eliaProductionBiomass: Double,
    eliaProductionEnergyStorage: Double,
    eliaProductionNuclear: Double,
    eliaProductionWindOffshore: Double,
    eliaProductionWindOnshore: Double,
    eliaProductionFossilGas: Double,
    eliaProductionFossilOil: Double,
    eliaProductionHydroPumpedStorage: Double,
    eliaProductionHydroRunOfRiverAndPoundage: Double,
    eliaProductionOther: Double,
    eliaProductionWaste: Double,
    eliaProductionSolar: Double,
    eliaProductionAllRenewables: Double,
    eliaProductionAllRenewablesAndNuclear: Double)
type EliaProductionData = Map[DateTime, EliaProductionDataElements]

val inputDateFmt: DateTimeFormatter = DateTimeFormat.forPattern("yyyyMMdd")

def formattedPeriodDate(dt: DateTime): String =
   val outputDateTimeFmt: DateTimeFormatter =
      DateTimeFormat.forPattern("yyyyMMdd")
   dt.toString(outputDateTimeFmt)

implicit lazy val myDateTimeParser: ArgParser[DateTime] =
   SimpleArgParser.from("my-int") { input =>
      try Right(DateTime.parse(input, inputDateFmt))
      catch {
         case _: IllegalArgumentException =>
            Left(Error.MalformedValue("date", input))
      }
   }

val epochDT = DateTime(Instant.EPOCH)

final case class Options(
    @Name("-region")
    @ValueDescription("Region")
    @Hidden
    region: String = "Belgium",
    @Name("-sd")
    @ValueDescription("Start date for pricing")
    startDate: DateTime = DateTime.now(),
    //  @Name("-ed")
    //  @ValueDescription("End date for pricing")
    //  endDate: DateTime = epochDT,
    @Name("-nh")
    @ValueDescription("No header")
    noHeader: Boolean = false,
    @Name("-ap")
    @ValueDescription("Report overall production by source")
    addProductionData: Boolean = false)

object Main extends Command[Options]:

   def run(options: Options, args: RemainingArgs): Unit = {
      val nSamples = 96
      val region = options.region

      val PVData = QueriesPV.getData(
        startDate = options.startDate,
        region = region,
        orderBy = "datetime",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = nSamples,
        includeLinks = "false",
        include_app_metas = "false")

      val windData = QueriesWind.getData(
        startDate = options.startDate,
        orderBy = "datetime",
        groupBy = "datetime",
        timezone = "Europe/Berlin",
        offset = 0,
        limit = nSamples,
        includeLinks = "false",
        include_app_metas = "false")

      val productionData = if options.addProductionData then
         Some(
           QueriesProduction.getData(
             startDate = options.startDate,
             orderBy = "datetime",
             timezone = "Europe/Berlin",
             offset = 0,
             limit = nSamples,
             includeLinks = "false",
             include_app_metas = "false"))
      else None

      exitOnInconsistenciesInData(PVData, windData, productionData)

      val mergedData = mergeData(PVData, windData, productionData)

      mergedData match {
         case Success(value) =>
            println(s"""${QueriesAgregate
                  .formatResultsAgregate(value, options.noHeader, options.addProductionData)
                  .mkString("\n")}""")
         case Failure(reason) =>
            println(reason.getMessage()); println(reason.getCause())
      }
   }

   def exitOnInconsistenciesInData(
       pvData: Try[EliaPVData],
       windData: Try[EliaWindData],
       productionDataO: Option[Try[EliaProductionData]]): Unit =
      val PVKeySet = pvData.get.keySet
      val windKeySet = windData.get.keySet

      productionDataO match
         case Some(productionData) =>
            val productionKeySet = productionData.get.keySet
            if PVKeySet != windKeySet || PVKeySet != productionKeySet then
               System.err.println(s"No PV/Wind energy and production data found for the specified date")
               System.exit(-1)
         case None =>
            if PVKeySet != windKeySet then
               System.err.println(s"No PV/Wind energy data found for the specified date")
               System.exit(-1)

   def mergeData(
       pvDataT: Try[EliaPVData],
       windDataT: Try[EliaWindData],
       productionDataOT: Option[Try[EliaProductionData]]): Try[Map[DateTime, EliaAgregateDataElements]] =
      productionDataOT match
         case Some(productionDataT) =>
            for {
               pvData <- pvDataT
               windData <- windDataT
               productionData <- productionDataT
               sampleDateTimes = pvData.keySet.toVector.sorted
               mergedData =
                  for {
                     sampleDateTime <- sampleDateTimes
                     pvSample = pvData(sampleDateTime)
                     windSample = windData(sampleDateTime)
                     productionSample = productionData(sampleDateTime)
                  } yield sampleDateTime -> ((pvSample, windSample, Some(productionSample)))
            } yield mergedData.toMap
         case None =>
            for {
               pvData <- pvDataT
               windData <- windDataT
               sampleDateTimes = pvData.keySet.toVector.sorted
               mergedData =
                  for {
                     sampleDateTime <- sampleDateTimes
                     pvSample = pvData(sampleDateTime)
                     windSample = windData(sampleDateTime)
                  } yield sampleDateTime -> ((pvSample, windSample, None))
            } yield mergedData.toMap
