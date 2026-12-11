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

import caseapp.{HelpMessage, Name, RemainingArgs, ValueDescription}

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
    @HelpMessage("Region")
    @Hidden
    region: String = "Belgium",
    @Name("-sd")
    @ValueDescription("yyyyMMdd")
    @HelpMessage("Start date, default today (Belgian time)")
    startDate: Option[DateTime] = None,
    @Name("-ed")
    @ValueDescription("yyyyMMdd")
    @HelpMessage("End date, included; default the start date. A period has at most 31 days")
    endDate: Option[DateTime] = None,
    @Name("-nh")
    @HelpMessage("No header")
    noHeader: Boolean = false,
    @Name("-ap")
    @HelpMessage("Report overall production by source")
    addProductionData: Boolean = false,
    @Name("-pr")
    @HelpMessage(
      "Report day-ahead prices (EUR/MWh) for Belgium from ENTSO-E instead, as a separate CSV. Needs an API key")
    prices: Boolean = false,
    @Name("-ak")
    @ValueDescription("key")
    @HelpMessage("ENTSO-E API key for -pr, default the environment variable ENTSOE_API_KEY (preferred)")
    apiKey: Option[String] = None,
    @Name("-rc")
    @HelpMessage("Ignore cached data: retrieve it again and update the cache")
    refreshCache: Boolean = false,
    @Name("-par")
    @ValueDescription("days")
    @HelpMessage(
      s"Number of days of Elia data retrieved in parallel, default ${EliaData.DefaultParallelism} (prices are retrieved in one request)")
    parallelism: Int = EliaData.DefaultParallelism,
    @Name("-v")
    @HelpMessage("Print the version and exit")
    version: Boolean = false)

object Main extends Command[Options]:

   // The program name in the usage line of --help
   override def name: String = "eliaods"

   private def fail(message: String): Nothing =
      System.err.println(message)
      sys.exit(-1)

   def run(options: Options, args: RemainingArgs): Unit =
      if options.version then
         println(s"${BuildInfo.name} ${BuildInfo.version}")
         sys.exit(0)

      // Dates are Belgian days, whatever the time zone of this system
      val today = LocalDate.now(EliaCache.BelgianTimeZone)
      val startDate = options.startDate.fold(today)(_.toLocalDate)
      val endDate = options.endDate.fold(startDate)(_.toLocalDate)

      if options.prices then runPrices(options, startDate, endDate, today)
      else runElia(options, startDate, endDate, today)

   private def runPrices(options: Options, startDate: LocalDate, endDate: LocalDate, today: LocalDate): Unit =
      if options.addProductionData then
         fail("-pr reports prices only, as a separate CSV: it cannot be combined with -ap.")
      val apiKey = options.apiKey
         .map(_.trim)
         .filter(_.nonEmpty)
         .orElse(DayAheadPrices.apiKeyFromEnvironment)
         .getOrElse(
           fail(s"-pr needs an ENTSO-E API key: set the environment variable ${DayAheadPrices.ApiKeyVariable}."))
      val lastDay = DayAheadPrices.lastPublishedDay(today)
      if endDate.isAfter(lastDay) then
         fail(
           s"Day-ahead prices are published up to tomorrow ($lastDay) at most, the period ends on $endDate. " +
              "Prices for tomorrow are published around 14:00.")

      DayAheadPrices.fetchPeriod(startDate, endDate, apiKey, options.refreshCache) match {
         case Success(days) =>
            println(DayAheadPrices.formatCsv(days, options.noHeader).mkString("\n"))
         case Failure(EliaData.DayFetchException(date, _: DayAheadPrices.PricesNotPublishedException)) =>
            fail(
              s"$date: day-ahead prices have not been published (yet). Prices for tomorrow are published around 14:00.")
         case Failure(EliaData.DayFetchException(date, reason)) =>
            fail(s"$date: ${reason.getMessage}")
         case Failure(reason) =>
            fail(reason.getMessage)
      }

   private def runElia(options: Options, startDate: LocalDate, endDate: LocalDate, today: LocalDate): Unit =
      // Elia publishes production data afterwards only; for days after today it only publishes PV and wind forecasts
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
