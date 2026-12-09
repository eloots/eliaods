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

import org.joda.time.LocalDate
import play.api.{Configuration, Logging}
import play.api.libs.json.*
import play.api.mvc.*

import org.eloots.eliaods.*
import services.EliaExecutionContext

@Singleton
class ChartsController @Inject() (cc: ControllerComponents, eliaEc: EliaExecutionContext, config: Configuration)
    extends AbstractController(cc)
    with Logging:

   def index: Action[AnyContent] = Action { implicit request =>
      Ok(views.html.index(parallelism, maxPeriodDays, forecastDays))
   }

   /** Number of days of a period the web page retrieves in parallel */
   private val parallelism = config.get[Int]("eliaods.parallelism").max(1)

   /** Maximum number of days of a period the web page shows */
   private val maxPeriodDays = config.get[Int]("eliaods.max-period-days").max(1)

   /** Number of days after today the web page can show (forecasts only, without production data) */
   private val forecastDays = config.get[Int]("eliaods.forecast-days").max(0)

   /** Merged PV, wind and optionally production data for one day.
     *
     * @param date
     *   the day, formatted as yyyy-MM-dd
     * @param production
     *   also retrieve the production per fuel type (12 extra requests to Elia)
     * @param refresh
     *   ignore cached data: retrieve the data from Elia again (and update the cache)
     */
   def day(date: String, production: Boolean, refresh: Boolean): Action[AnyContent] = Action.async {
      Try(LocalDate.parse(date)) match
         case Failure(_) =>
            Future.successful(BadRequest(Json.obj("error" -> s"Invalid date '$date', expected yyyy-MM-dd")))
         case Success(localDate) =>
            Future {
               // PV data is reported for the whole of Belgium so that it can be combined with the (national) wind data
               Try(EliaData.fetch(localDate.toDateTimeAtStartOfDay, "Belgium", production, refresh)).flatten match
                  case Success(data) if data.isEmpty =>
                     NotFound(Json.obj("error" -> s"No data available (yet) for $date"))
                  case Success(data) =>
                     Ok(DayJson(localDate, data, production))
                  case Failure(e: EliaData.InconsistentDataException) =>
                     NotFound(Json.obj("error" -> e.getMessage))
                  case Failure(e) =>
                     logger.error(s"Retrieving Elia data for $date failed", e)
                     BadGateway(Json.obj("error" -> s"Retrieving data from Elia failed: ${e.getMessage}"))
            }(using eliaEc)
   }

/** Column oriented JSON: one array of timestamps and one array of values per series, all of equal length. Values that
  * are not available (e.g. gaps in Elia's production data) are null.
  */
object DayJson:

   def apply(date: LocalDate, data: EliaAgregateData, withProduction: Boolean): JsValue =
      val timestamps = data.keySet.toVector.sorted
      val samples = timestamps.map(data)

      def column(value: EliaAgregateDataElements => Double): JsArray =
         JsArray(samples.map(sample => number(value(sample))))

      val pv = Json.obj(
        "measured" -> column(_.eliaPVDataElement.PVMeasured),
        "forecast" -> column(_.eliaPVDataElement.PVMostRecentForecast),
        "capacity" -> column(_.eliaPVDataElement.PVMonitoredCapacity),
        "loadFactor" -> column(_.eliaPVDataElement.PVLoadFactor))

      val wind = Json.obj(
        "measured" -> column(_.eliaWindDataElement.windMeasured),
        "forecast" -> column(_.eliaWindDataElement.windMostRecentForecast),
        "capacity" -> column(_.eliaWindDataElement.windMonitoredCapacity),
        "loadFactor" -> column(_.eliaWindDataElement.windLoadFactor))

      val production: JsValue =
         if withProduction then
            def prod(value: EliaProductionDataElements => Double): JsArray =
               JsArray(samples.map(_.eliaProductionElementsO.fold(JsNull)(p => number(value(p)))))
            Json.obj(
              "biomass" -> prod(_.eliaProductionBiomass),
              "energyStorage" -> prod(_.eliaProductionEnergyStorage),
              "nuclear" -> prod(_.eliaProductionNuclear),
              "windOffshore" -> prod(_.eliaProductionWindOffshore),
              "windOnshore" -> prod(_.eliaProductionWindOnshore),
              "fossilGas" -> prod(_.eliaProductionFossilGas),
              "fossilOil" -> prod(_.eliaProductionFossilOil),
              "hydroPumpedStorage" -> prod(_.eliaProductionHydroPumpedStorage),
              "hydroRunOfRiver" -> prod(_.eliaProductionHydroRunOfRiverAndPoundage),
              "other" -> prod(_.eliaProductionOther),
              "waste" -> prod(_.eliaProductionWaste),
              "solar" -> prod(_.eliaProductionSolar),
              "allRenewables" -> prod(_.eliaProductionAllRenewables),
              "allRenewablesAndNuclear" -> prod(_.eliaProductionAllRenewablesAndNuclear))
         else JsNull

      Json.obj(
        "date" -> date.toString,
        "timestamps" -> JsArray(timestamps.map(ts => JsString(IsoNoMillis.print(ts)))),
        "pv" -> pv,
        "wind" -> wind,
        "production" -> production)

   /** Load factors are NaN or infinite when the monitored capacity is 0: send those as null */
   private def number(value: Double): JsValue =
      if value.isNaN || value.isInfinite then JsNull
      else JsNumber(BigDecimal(value).setScale(4, BigDecimal.RoundingMode.HALF_UP))
