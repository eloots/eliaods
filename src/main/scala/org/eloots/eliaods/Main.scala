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

import java.nio.file.Files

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

// windMeasured is the total; its offshore and onshore parts are NaN when they are not known (e.g. in older cache files)
type EliaWindDataElements = (
    windMeasured: Double,
    windMeasuredOffshore: Double,
    windMeasuredOnshore: Double,
    windMostRecentForecast: Double,
    windMonitoredCapacity: Double,
    windLoadFactor: Double)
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
    @HelpMessage(
      "Start date, default today (Belgian time). At the earliest 20201001, for prices (-pr) 20150105, for cross-border flows (-cb) 20150101")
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
    @Name("-cb")
    @HelpMessage(
      "Report the physical cross-border flows (MW) per neighbouring country and their net sum instead, as a separate CSV: positive is export, negative import")
    crossBorder: Boolean = false,
    @Name("-ak")
    @ValueDescription("key")
    @HelpMessage("ENTSO-E API key for -pr and -pp, default the environment variable ENTSOE_API_KEY (preferred)")
    apiKey: Option[String] = None,
    @Name("-rc")
    @HelpMessage("Ignore cached data: retrieve it again and update the cache")
    refreshCache: Boolean = false,
    @Name("-par")
    @ValueDescription("days")
    @HelpMessage(
      s"Number of days of Elia data retrieved in parallel, default ${EliaData.DefaultParallelism} (prices are retrieved in one request)")
    parallelism: Int = EliaData.DefaultParallelism,
    @Name("-pp")
    @HelpMessage(
      "Fill the cache: retrieve every day not cached yet, newest first, up to 2 days ago (cross-border flows up to 8 days ago), from 20150101. -sd and -ed limit the period; -pr and/or -cb fill only prices and/or cross-border flows, otherwise every source is filled")
    prepopulate: Boolean = false,
    @Name("-pi")
    @ValueDescription("seconds")
    @HelpMessage("With -pp: pause after each chunk of 31 days for which data was retrieved, default 1 second")
    pacingInterval: Option[Double] = None,
    @Name("-dfg")
    @HelpMessage(
      "Scan the cache for days with gaps, retrieve those days again and replace a cached day when that fills gaps. -sd and -ed limit the period")
    @Hidden
    detectAndFillInGaps: Boolean = false,
    @Name("-v")
    @HelpMessage("Print the version and exit")
    version: Boolean = false)

object Main extends Command[Options]:

   // The program name in the usage line of --help
   override def name: String = "eliaods"

   // --help-full (or --full-help) also lists the hidden options
   override def hasFullHelp: Boolean = true

   private def fail(message: String): Nothing =
      System.err.println(message)
      sys.exit(-1)

   def run(options: Options, args: RemainingArgs): Unit =
      if options.version then
         println(s"${BuildInfo.name} ${BuildInfo.version}")
         sys.exit(0)

      // Dates are Belgian days, whatever the time zone of this system
      val today = LocalDate.now(EliaCache.BelgianTimeZone)
      if options.pacingInterval.isDefined && !options.prepopulate then
         fail("-pi sets the pacing of -pp: use it with -pp.")
      if options.detectAndFillInGaps then runFillInGaps(options, today)
      if options.prepopulate then runPrepopulate(options, today)

      val startDate = options.startDate.fold(today)(_.toLocalDate)
      val endDate = options.endDate.fold(startDate)(_.toLocalDate)

      if options.prices && options.crossBorder then fail("-pr and -cb each report a separate CSV: use one of them.")
      if options.prices then runPrices(options, startDate, endDate, today)
      else if options.crossBorder then runCrossBorder(options, startDate, endDate, today)
      else runElia(options, startDate, endDate, today)

   /** The ENTSO-E API key: from -ak, or else from the environment */
   private def apiKey(options: Options): Option[String] =
      options.apiKey.map(_.trim).filter(_.nonEmpty).orElse(DayAheadPrices.apiKeyFromEnvironment)

   private def runPrepopulate(options: Options, today: LocalDate): Nothing =
      val conflicting =
         Vector("-ap" -> options.addProductionData, "-nh" -> options.noHeader, "-rc" -> options.refreshCache).collect {
            case (option, true) => option
         }
      if conflicting.nonEmpty then fail(s"-pp cannot be combined with ${conflicting.mkString(", ")}.")
      val pacing = options.pacingInterval.getOrElse(Prepopulate.DefaultPacingSeconds)
      if pacing < 0 then fail("-pi: the pause cannot be negative.")
      if options.parallelism < 1 then fail("-par: at least 1 day at a time.")

      val key = apiKey(options)
      // -pr and -cb select the sources; without them, every source is filled (prices only with an API key)
      val selected = options.prices || options.crossBorder
      if options.prices && key.isEmpty then
         fail(s"-pp -pr fills the prices: it needs an ENTSO-E API key (${DayAheadPrices.ApiKeyVariable} or -ak).")
      if !selected && key.isEmpty then
         System.err.println(s"No ENTSO-E API key (${DayAheadPrices.ApiKeyVariable} or -ak): prices are left out.")
      val sources =
         if selected then
            key.filter(_ => options.prices).map(Prepopulate.pricesSource(_)).toVector ++
            Option.when(options.crossBorder)(Prepopulate.crossBorderSource(options.parallelism, today))
         else
            Vector(
              Prepopulate.eliaSource(options.region, options.parallelism),
              Prepopulate.productionSource(options.region, options.parallelism)) ++
            key.map(Prepopulate.pricesSource(_)) :+
            Prepopulate.crossBorderSource(options.parallelism, today)

      val lastDay = Prepopulate.lastDay(today)
      // The period runs from the first day of the sources to the last day they are cached up to
      val firstDay = sources.map(_.firstDay).minBy(_.toDate)
      val sourcesLastDay = sources.map(_.lastDay.getOrElse(lastDay)).maxBy(_.toDate)
      val startDate = options.startDate.fold(firstDay)(_.toLocalDate)
      val endDate = options.endDate.fold(sourcesLastDay)(_.toLocalDate)
      if startDate.isBefore(firstDay) then
         fail(s"-pp starts on $firstDay at the earliest, the period starts on $startDate.")
      if endDate.isAfter(lastDay) then
         fail(
           s"-pp ends 2 days ago ($lastDay) at the latest, as later days are not cached; the period ends on $endDate.")
      if endDate.isBefore(startDate) then fail(s"The end date ($endDate) is before the start date ($startDate).")

      // Progress on stdout, problems on stderr
      println(s"Filling the cache from $endDate back to $startDate, with a pause of $pacing s per chunk.")
      val problems = Prepopulate.run(
        startDate,
        endDate,
        sources,
        pause = () => Thread.sleep((pacing * 1000).round),
        report = println)
      if problems.isEmpty then
         println("Done: every day of the period is cached.")
         sys.exit(0)
      else
         System.err.println(s"Done, but ${problems.size} day(s) are not cached; running -pp again retries them:")
         problems.foreach(p => System.err.println(s"  ${p.day} ${p.source}: ${p.reason}"))
         sys.exit(-1)

   private def runFillInGaps(options: Options, today: LocalDate): Nothing =
      val conflicting = Vector(
        "-pp" -> options.prepopulate,
        "-ap" -> options.addProductionData,
        "-nh" -> options.noHeader,
        "-rc" -> options.refreshCache,
        "-pr" -> options.prices,
        "-cb" -> options.crossBorder).collect { case (option, true) => option }
      if conflicting.nonEmpty then fail(s"-dfg cannot be combined with ${conflicting.mkString(", ")}.")
      if options.parallelism < 1 then fail("-par: at least 1 day at a time.")
      val startDate = options.startDate.map(_.toLocalDate)
      val endDate = options.endDate.map(_.toLocalDate)
      for start <- startDate; end <- endDate if end.isBefore(start) do
         fail(s"The end date ($end) is before the start date ($start).")
      val key = apiKey(options)
      if key.isEmpty then
         System.err.println(
           s"No ENTSO-E API key (${DayAheadPrices.ApiKeyVariable} or -ak): gaps in prices are reported, not filled.")

      val base = EliaCache.platformDirectory.getOrElse(fail("The cache directory cannot be determined."))
      val scratch = Files.createTempDirectory(Files.createDirectories(base), "gap-filling-")
      val kinds = Vector(
        CacheGaps.PVWind(options.region, options.parallelism, today),
        CacheGaps.Production(options.region, options.parallelism),
        CacheGaps.CrossBorderFlows(options.parallelism, today),
        CacheGaps.Prices(key))
      println(s"Scanning the cache in $base for gaps.")
      val results =
         try
            CacheGaps.run(
              kinds,
              CacheGaps.Caches(EliaCache.default, PriceCache.default),
              scratch,
              startDate,
              endDate,
              report = println)
         finally Files.walk(scratch).sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_))

      val outcomes = results.flatMap(_.outcomes.map(_._3))
      def count(p: CacheGaps.Outcome => Boolean) = outcomes.count(p)
      val filled = count(_ == CacheGaps.Outcome.Filled)
      val partly = count { case CacheGaps.Outcome.PartlyFilled(_) => true; case _ => false }
      val failed = count { case CacheGaps.Outcome.Failed(_) => true; case _ => false }
      println(
        s"Done: ${results.map(_.days).sum} cache files scanned, ${outcomes.size} with gaps: $filled filled, $partly partly " +
           s"filled, ${outcomes.size - filled - partly - failed} not filled, $failed failed.")
      sys.exit(if failed == 0 then 0 else -1)

   private def runPrices(options: Options, startDate: LocalDate, endDate: LocalDate, today: LocalDate): Unit =
      if options.addProductionData then
         fail("-pr reports prices only, as a separate CSV: it cannot be combined with -ap.")
      val apiKey = this
         .apiKey(options)
         .getOrElse(
           fail(s"-pr needs an ENTSO-E API key: set the environment variable ${DayAheadPrices.ApiKeyVariable}."))
      DayAheadPrices.outOfRange(startDate, endDate, today).foreach(fail)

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

   private def runCrossBorder(options: Options, startDate: LocalDate, endDate: LocalDate, today: LocalDate): Unit =
      if options.addProductionData then
         fail("-cb reports cross-border flows only, as a separate CSV: it cannot be combined with -ap.")
      CrossBorder.outOfRange(startDate, endDate, today).foreach(fail)

      CrossBorder.fetchPeriod(startDate, endDate, options.refreshCache, options.parallelism) match {
         case Success(data) =>
            println(CrossBorder.formatCsv(data, options.noHeader).mkString("\n"))
         case Failure(EliaData.DayFetchException(_, reason: CrossBorder.NoFlowsException)) =>
            fail(reason.getMessage)
         case Failure(EliaData.DayFetchException(date, reason)) =>
            fail(s"$date: retrieving the cross-border flows from Elia failed: $reason")
         case Failure(reason) =>
            fail(reason.getMessage)
      }

   private def runElia(options: Options, startDate: LocalDate, endDate: LocalDate, today: LocalDate): Unit =
      EliaData.outOfRange(startDate, endDate, options.addProductionData, today).foreach(fail)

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
            fail(s"$date: ${reason.getMessage}")
         case Failure(EliaData.DayFetchException(date, reason)) =>
            // E.g. a network problem. The exception itself, as its message alone can be unclear or missing
            fail(s"$date: retrieving the data from Elia failed: $reason")
         case Failure(reason) =>
            fail(reason.getMessage)
      }
