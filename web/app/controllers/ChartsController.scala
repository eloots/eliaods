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

package controllers

import javax.inject.{Inject, Singleton}

import scala.concurrent.Future
import scala.util.{Failure, Success, Try}

import org.joda.time.{DateTime, LocalDate}
import play.api.{Configuration, Logging}
import play.api.libs.json.*
import play.api.mvc.*

import org.eloots.eliaods.*
import services.{EliaExecutionContext, EntsoeExecutionContext, LiveData}

@Singleton
class ChartsController @Inject() (
    cc: ControllerComponents,
    eliaEc: EliaExecutionContext,
    entsoeEc: EntsoeExecutionContext,
    live: LiveData,
    config: Configuration)
    extends AbstractController(cc)
    with Logging:

   def index: Action[AnyContent] = Action { implicit request =>
      Ok(
        views.html.index(
          parallelism,
          maxPeriodDays,
          forecastDays,
          pricesEnabled = entsoeApiKey.isDefined,
          earliestDate = earliestDate.toString,
          pvWindStart = pvWindStart.toString,
          productionStart = productionStart.toString,
          pricesStart = pricesStart.toString,
          crossBorderStart = crossBorderStart.toString))
   }

   private def configuredDate(key: String): LocalDate = LocalDate.parse(config.get[String](key))

   /** The first day of each source: earlier days are not requested */
   private val pvWindStart = configuredDate("eliaods.data-start.pv-wind")
   private val productionStart = configuredDate("eliaods.data-start.production")
   private val pricesStart = configuredDate("eliaods.data-start.prices")
   private val crossBorderStart = configuredDate("eliaods.data-start.cross-border")

   /** ENTSO-E API key: without it, there are no day-ahead prices */
   private val entsoeApiKey: Option[String] =
      config.getOptional[String]("eliaods.entsoe-api-key").map(_.trim).filter(_.nonEmpty)

   /** Nothing can be shown before this date: the configured one, or the first day of the sources the page has if that
     * is later (prices go back further than Elia's data, but need an API key)
     */
   private val earliestDate: LocalDate =
      val firstDay = (Vector(pvWindStart, productionStart, crossBorderStart) ++ entsoeApiKey.map(_ => pricesStart))
         .reduce((a, b) => if b.isBefore(a) then b else a)
      val configured = configuredDate("eliaods.earliest-date")
      if configured.isBefore(firstDay) then firstDay else configured

   /** Why the day cannot be requested from a source starting at `sourceStart`, if it cannot: before the earliest date,
     * the request is invalid; before the source starts, there is no data
     */
   private def unavailable(date: LocalDate, sourceStart: LocalDate, source: String): Option[Result] =
      if date.isBefore(earliestDate) then Some(BadRequest(Json.obj("error" -> s"No data before $earliestDate")))
      else if date.isBefore(sourceStart) then Some(NotFound(Json.obj("error" -> s"$source data start on $sourceStart")))
      else None

   /** Number of days of a period the web page retrieves in parallel */
   private val parallelism = config.get[Int]("eliaods.parallelism").max(1)

   /** Maximum number of days of a period the web page shows */
   private val maxPeriodDays = config.get[Int]("eliaods.max-period-days").max(1)

   /** Number of days after today the web page can show (forecasts only) */
   private val forecastDays = config.get[Int]("eliaods.forecast-days").max(0)

   /** Whether `refresh=true` is honoured: it makes requests to Elia or ENTSO-E whoever asks. The days that are still
     * changing are always answered from memory (see `services.LiveData`).
     */
   private val refreshAllowed = config.get[Boolean]("eliaods.allow-refresh")

   /** When the data of a day that is still changing was retrieved, for the page to show */
   private def withRetrievedAt(json: JsObject, at: Option[DateTime]): JsObject =
      at.fold(json)(at => json + ("retrievedAt" -> JsString(IsoNoMillis.print(at))))

   /** Merged PV and wind data for one day.
     *
     * @param date
     *   the day, formatted as yyyy-MM-dd
     * @param refresh
     *   ignore cached data: retrieve the data from Elia again (and update the cache)
     */
   def day(date: String, refresh: Boolean): Action[AnyContent] = Action.async {
      Try(LocalDate.parse(date)) match
         case Failure(_) =>
            Future.successful(BadRequest(Json.obj("error" -> s"Invalid date '$date', expected yyyy-MM-dd")))
         case Success(localDate) if unavailable(localDate, pvWindStart, "PV and wind").isDefined =>
            Future.successful(unavailable(localDate, pvWindStart, "PV and wind").get)
         case Success(localDate) if live.coversPVWind(localDate) =>
            live.pvWindDay(localDate).map(r => dayResult(date, localDate, r.data, Some(r.at)))(using eliaEc)
         case Success(localDate) =>
            Future {
               // PV data is reported for the whole of Belgium so that it can be combined with the (national) wind data
               val data = Try(
                 EliaData.fetch(
                   localDate.toDateTimeAtStartOfDay,
                   "Belgium",
                   addProductionData = false,
                   refresh && refreshAllowed)).flatten
               dayResult(date, localDate, data, None)
            }(using eliaEc)
   }

   private def dayResult(date: String, localDate: LocalDate, data: Try[EliaAgregateData], at: Option[DateTime]) =
      data match
         case Success(data) if data.isEmpty =>
            NotFound(Json.obj("error" -> s"No data available (yet) for $date"))
         case Success(data) =>
            Ok(withRetrievedAt(DayJson(localDate, data), at))
         case Failure(e: EliaData.InconsistentDataException) =>
            NotFound(Json.obj("error" -> e.getMessage))
         case Failure(e) =>
            logger.error(s"Retrieving Elia data for $date failed", e)
            BadGateway(Json.obj("error" -> s"Retrieving data from Elia failed: ${e.getMessage}"))

   /** The production per fuel type for one day, on its own: it is available from an earlier date than PV and wind data,
     * and takes 12 requests to Elia, so the web page retrieves it after them.
     *
     * @param date
     *   the day, formatted as yyyy-MM-dd
     * @param refresh
     *   ignore cached data: retrieve the data from Elia again (and update the cache)
     */
   def production(date: String, refresh: Boolean): Action[AnyContent] = Action.async {
      Try(LocalDate.parse(date)) match
         case Failure(_) =>
            Future.successful(BadRequest(Json.obj("error" -> s"Invalid date '$date', expected yyyy-MM-dd")))
         case Success(localDate) if unavailable(localDate, productionStart, "Production").isDefined =>
            Future.successful(unavailable(localDate, productionStart, "Production").get)
         case Success(localDate) if live.coversProduction(localDate) =>
            live.productionDay(localDate).map(r => productionResult(date, localDate, r.data, Some(r.at)))(using eliaEc)
         case Success(localDate) =>
            Future {
               val data = Try(EliaData.fetchProduction(localDate, "Belgium", refresh && refreshAllowed)).flatten
               productionResult(date, localDate, data, None)
            }(using eliaEc)
   }

   private def productionResult(
       date: String,
       localDate: LocalDate,
       data: Try[EliaProductionData],
       at: Option[DateTime]) =
      data match
         case Success(data) if data.isEmpty =>
            NotFound(Json.obj("error" -> s"No production data available (yet) for $date"))
         case Success(data) =>
            Ok(withRetrievedAt(ProductionJson(localDate, data), at))
         case Failure(e) =>
            logger.error(s"Retrieving Elia production data for $date failed", e)
            BadGateway(Json.obj("error" -> s"Retrieving production data from Elia failed: ${e.getMessage}"))

   /** The physical cross-border flows of one day, per border. Days after today are refused: there are no flows yet.
     *
     * @param date
     *   the day, formatted as yyyy-MM-dd
     * @param refresh
     *   ignore cached data: retrieve the data from Elia again (and update the cache)
     */
   def crossBorder(date: String, refresh: Boolean): Action[AnyContent] = Action.async {
      Try(LocalDate.parse(date)) match
         case Failure(_) =>
            Future.successful(BadRequest(Json.obj("error" -> s"Invalid date '$date', expected yyyy-MM-dd")))
         case Success(localDate) if unavailable(localDate, crossBorderStart, "Cross-border flow").isDefined =>
            Future.successful(unavailable(localDate, crossBorderStart, "Cross-border flow").get)
         case Success(localDate) if localDate.isAfter(LocalDate.now(EliaCache.BelgianTimeZone)) =>
            Future.successful(NotFound(Json.obj("error" -> s"No cross-border flows yet for $date")))
         case Success(localDate) if live.coversCrossBorder(localDate) =>
            live
               .crossBorderDay(localDate)
               .map(r => crossBorderResult(date, localDate, r.data, Some(r.at)))(using eliaEc)
         case Success(localDate) =>
            Future {
               val data = Try(CrossBorder.fetch(localDate, refresh && refreshAllowed)).flatten
               crossBorderResult(date, localDate, data, None)
            }(using eliaEc)
   }

   private def crossBorderResult(
       date: String,
       localDate: LocalDate,
       data: Try[CrossBorder.Data],
       at: Option[DateTime]) =
      data match
         case Success(data) =>
            Ok(withRetrievedAt(CrossBorderJson(localDate, data), at))
         case Failure(e: CrossBorder.NoFlowsException) =>
            NotFound(Json.obj("error" -> e.getMessage))
         case Failure(e) =>
            logger.error(s"Retrieving Elia cross-border flows for $date failed", e)
            BadGateway(Json.obj("error" -> s"Retrieving cross-border flows from Elia failed: ${e.getMessage}"))

   /** Day-ahead prices for the days from `start` up to and including `end` (yyyy-MM-dd), per day: its prices or why
     * they are not available. Days after tomorrow are not requested: their prices cannot have been published yet.
     * Tomorrow's prices are not requested either: `services.LiveData` retrieves them once they are published, and then
     * they are cached.
     */
   def prices(start: String, end: String, refresh: Boolean): Action[AnyContent] = Action.async {
      (Try(LocalDate.parse(start)), Try(LocalDate.parse(end)), entsoeApiKey) match
         case (Failure(_), _, _) | (_, Failure(_), _) =>
            Future.successful(BadRequest(Json.obj("error" -> s"Invalid period '$start' - '$end', expected yyyy-MM-dd")))
         case (_, _, None) =>
            Future.successful(ServiceUnavailable(Json.obj("error" -> "No ENTSO-E API key configured")))
         case (Success(startDate), _, _) if startDate.isBefore(earliestDate) =>
            Future.successful(BadRequest(Json.obj("error" -> s"No data before $earliestDate")))
         case (Success(startDate), Success(endDate), Some(apiKey)) =>
            Future {
               // Only the days from the start of the prices up to the last day with published prices are requested
               val tomorrow = DayAheadPrices.lastPublishedDay()
               val lastDay = if PriceCache.default.read(tomorrow).isDefined then tomorrow else tomorrow.minusDays(1)
               val fetchFrom = if startDate.isBefore(pricesStart) then pricesStart else startDate
               val fetchTo = if endDate.isAfter(lastDay) then lastDay else endDate
               val requested = EliaData.validatePeriod(startDate, endDate).flatMap { _ =>
                  if fetchFrom.isAfter(fetchTo) then Success(Vector.empty)
                  else DayAheadPrices.fetchPeriodPerDay(fetchFrom, fetchTo, apiKey, refresh && refreshAllowed)
               }
               requested.map { days =>
                  val beforeStart = EliaData
                     .days(startDate, fetchFrom.minusDays(1))
                     .filterNot(_.isAfter(endDate))
                     .map(day => day -> Failure(RuntimeException(s"Day-ahead prices start on $pricesStart")))
                  beforeStart ++ days ++ EliaData
                     .days(days.lastOption.fold(fetchFrom)(_._1.plusDays(1)), endDate)
                     .map(day => day -> Failure(DayAheadPrices.PricesNotPublishedException(day)))
               } match
                  case Success(days) =>
                     Ok(Json.obj("days" -> days.map((day, prices) => PricesJson(day, prices))))
                  case Failure(e: IllegalArgumentException) =>
                     BadRequest(Json.obj("error" -> e.getMessage))
                  case Failure(e) =>
                     // The message never contains the API key
                     logger.error(s"Retrieving day-ahead prices for $start - $end failed: ${e.getMessage}")
                     BadGateway(
                       Json.obj("error" -> s"Retrieving day-ahead prices from ENTSO-E failed: ${e.getMessage}"))
            }(using entsoeEc)
   }

/** One day of day-ahead prices: the start of each price's period (UTC) and the prices in EUR/MWh, or why the prices are
  * not available
  */
object PricesJson:

   def apply(date: LocalDate, prices: Try[DayAheadPrices.DayPrices]): JsValue = prices match
      case Success(day) =>
         Json.obj(
           "date" -> date.toString,
           "resolutionMinutes" -> day.resolutionMinutes,
           "starts" -> day.prices.map((ts, _) => IsoNoMillis.print(ts)),
           "prices" -> day.prices.map((_, price) => price))
      case Failure(_: DayAheadPrices.PricesNotPublishedException) =>
         Json.obj(
           "date" -> date.toString,
           "error" -> "Not published (yet): prices for tomorrow are published around 14:00")
      case Failure(e) =>
         Json.obj("date" -> date.toString, "error" -> e.getMessage)

/** Column oriented JSON: one array of timestamps and one array of values per series, all of equal length. Values that
  * are not available (e.g. a measurement that was not published) are null.
  */
object DayJson:

   def apply(date: LocalDate, data: EliaAgregateData): JsObject =
      val timestamps = data.keySet.toVector.sorted
      val samples = timestamps.map(data)

      def column(value: EliaAgregateDataElements => Double): JsArray =
         JsArray(samples.map(sample => JsonNumber(value(sample))))

      val pv = Json.obj(
        "measured" -> column(_.eliaPVDataElement.PVMeasured),
        "forecast" -> column(_.eliaPVDataElement.PVMostRecentForecast),
        "capacity" -> column(_.eliaPVDataElement.PVMonitoredCapacity),
        "loadFactor" -> column(_.eliaPVDataElement.PVLoadFactor))

      val wind = Json.obj(
        "measured" -> column(_.eliaWindDataElement.windMeasured),
        "measuredOffshore" -> column(_.eliaWindDataElement.windMeasuredOffshore),
        "measuredOnshore" -> column(_.eliaWindDataElement.windMeasuredOnshore),
        "forecast" -> column(_.eliaWindDataElement.windMostRecentForecast),
        "capacity" -> column(_.eliaWindDataElement.windMonitoredCapacity),
        "loadFactor" -> column(_.eliaWindDataElement.windLoadFactor))

      Json.obj(
        "date" -> date.toString,
        "timestamps" -> JsArray(timestamps.map(ts => JsString(IsoNoMillis.print(ts)))),
        "pv" -> pv,
        "wind" -> wind)

/** The production per fuel type of one day, column oriented like [[DayJson]]. Only the samples for which Elia has
  * production data are included: the gaps in Elia's production data are missing timestamps.
  */
object ProductionJson:

   def apply(date: LocalDate, data: EliaProductionData): JsObject =
      val timestamps = data.keySet.toVector.sorted
      val samples = timestamps.map(data)

      def column(value: EliaProductionDataElements => Double): JsArray =
         JsArray(samples.map(sample => JsonNumber(value(sample))))

      Json.obj(
        "date" -> date.toString,
        "timestamps" -> JsArray(timestamps.map(ts => JsString(IsoNoMillis.print(ts)))),
        "production" -> Json.obj(
          "biomass" -> column(_.eliaProductionBiomass),
          "energyStorage" -> column(_.eliaProductionEnergyStorage),
          "nuclear" -> column(_.eliaProductionNuclear),
          "windOffshore" -> column(_.eliaProductionWindOffshore),
          "windOnshore" -> column(_.eliaProductionWindOnshore),
          "fossilGas" -> column(_.eliaProductionFossilGas),
          "fossilOil" -> column(_.eliaProductionFossilOil),
          "hydroPumpedStorage" -> column(_.eliaProductionHydroPumpedStorage),
          "hydroRunOfRiver" -> column(_.eliaProductionHydroRunOfRiverAndPoundage),
          "other" -> column(_.eliaProductionOther),
          "waste" -> column(_.eliaProductionWaste),
          "solar" -> column(_.eliaProductionSolar),
          "allRenewables" -> column(_.eliaProductionAllRenewables),
          "allRenewablesAndNuclear" -> column(_.eliaProductionAllRenewablesAndNuclear)))

/** The cross-border flows of one day, column oriented like [[DayJson]], in MW: positive is export, negative import. A
  * border without interconnection yet on the day has no column; a value Elia has not published is null, and so is the
  * net flow then.
  */
object CrossBorderJson:

   def apply(date: LocalDate, data: CrossBorder.Data): JsObject =
      val timestamps = data.keySet.toVector.sorted
      val samples = timestamps.map(data)
      val borders = CrossBorder.Border.values.toVector.filter(b => samples.exists(_.contains(b)))
      Json.obj(
        "date" -> date.toString,
        "timestamps" -> JsArray(timestamps.map(ts => JsString(IsoNoMillis.print(ts)))),
        "flows" -> JsObject(
          borders.map(b => b.key -> JsArray(samples.map(s => JsonNumber(s.getOrElse(b, Double.NaN)))))),
        "net" -> JsArray(samples.map(s => JsonNumber(CrossBorder.net(s)))))

/** A value as a JSON number, or null when it is NaN (not published) or infinite (a load factor when the monitored
  * capacity is 0)
  */
object JsonNumber:

   def apply(value: Double): JsValue =
      if value.isNaN || value.isInfinite then JsNull
      else JsNumber(BigDecimal(value).setScale(4, BigDecimal.RoundingMode.HALF_UP))
