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

import scala.util.{Success, Failure}
import com.github.nscala_time.time.Imports.*
import org.joda.time.format.DateTimeFormatter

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

final case class Options(
    @Name("-region")
    @ValueDescription("Region")
    @Hidden
    region: String = "Belgium",
    @Name("-sd")
    @ValueDescription("Start date (yyyyMMdd), default today")
    startDate: DateTime = DateTime.now(),
    @Name("-ed")
    @ValueDescription("End date (yyyyMMdd), included; default the start date. A period has at most 31 days")
    endDate: Option[DateTime] = None,
    @Name("-nh")
    @ValueDescription("No header")
    noHeader: Boolean = false,
    @Name("-ap")
    @ValueDescription("Report overall production by source")
    addProductionData: Boolean = false,
    @Name("-rc")
    @ValueDescription("Ignore cached data: retrieve it from Elia and update the cache")
    refreshCache: Boolean = false,
    @Name("-par")
    @ValueDescription("Number of days retrieved in parallel")
    parallelism: Int = EliaData.DefaultParallelism)

object Main extends Command[Options]:

   def run(options: Options, args: RemainingArgs): Unit =
      val startDate = options.startDate.toLocalDate
      val endDate = options.endDate.fold(startDate)(_.toLocalDate)

      // Elia publishes production data afterwards only; for days after today it only publishes PV and wind forecasts
      val today = org.joda.time.LocalDate.now(EliaCache.BelgianTimeZone)
      if options.addProductionData && endDate.isAfter(today) then
         System.err.println(
           s"Production data (-ap) is only available up to today ($today), the period ends on $endDate. " +
              "Without -ap, PV and wind forecasts can be reported for days after today.")
         System.exit(-1)

      EliaData.fetchPeriod(
        startDate,
        endDate,
        options.region,
        options.addProductionData,
        options.refreshCache,
        options.parallelism) match {
         case Success(value) =>
            println(s"""${QueriesAgregate
                  .formatResultsAgregate(value, options.noHeader, options.addProductionData)
                  .mkString("\n")}""")
         case Failure(EliaData.DayFetchException(date, reason: EliaData.InconsistentDataException)) =>
            System.err.println(s"$date: ${reason.getMessage()}")
            System.exit(-1)
         case Failure(reason: IllegalArgumentException) =>
            System.err.println(reason.getMessage())
            System.exit(-1)
         case Failure(reason) =>
            println(reason.getMessage()); println(reason.getCause())
      }
