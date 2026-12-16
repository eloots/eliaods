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

import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}
import scala.xml.{Elem, Node}

import org.joda.time.format.{DateTimeFormat, DateTimeFormatter}
import org.joda.time.{DateTime, DateTimeZone, LocalDate, Minutes}
import sttp.client4.quick.*

/** Day-ahead (EPEX SPOT) prices for the Belgian bidding zone, from the ENTSO-E Transparency Platform.
  *
  * Prices are kept per Belgian day, at the resolution ENTSO-E publishes them: hourly up to 29 September 2025, per
  * quarter hour from 30 September 2025. Times are instants: they are kept in UTC and only converted to Belgian time for
  * output and to determine the boundaries of a day.
  *
  * Shared by the command line tool and the web application: it never exits the JVM, failures are reported as a
  * `Failure`. Error messages never contain the API key.
  */
object DayAheadPrices:

   /** The Belgian bidding zone */
   val BiddingZone = "10YBE----------2"

   /** The first day ENTSO-E has prices for the Belgian bidding zone for */
   val FirstDay: LocalDate = LocalDate(2015, 1, 5)

   /** Environment variable with the ENTSO-E API key (security token) */
   val ApiKeyVariable = "ENTSOE_API_KEY"

   /** The prices of one Belgian day
     *
     * @param resolutionMinutes
     *   15 or 60: the duration of the period each price applies to
     * @param prices
     *   the start (UTC) of each period with its price in EUR/MWh, in chronological order
     */
   final case class DayPrices(date: LocalDate, resolutionMinutes: Int, prices: Vector[(DateTime, Double)]):
      /** A price for every period of the day */
      def isComplete: Boolean =
         prices.size == expectedPrices(date, resolutionMinutes) &&
            prices.map(_._1) == Vector.tabulate(prices.size)(i => dayStart(date).plusMinutes(i * resolutionMinutes))

   /** ENTSO-E has no prices for the day (yet): prices for the next day are published around 14:00 */
   final class PricesNotPublishedException(date: LocalDate)
       extends RuntimeException(s"Day-ahead prices for $date have not been published (yet)")

   /** ENTSO-E refused the request or returned something that cannot be interpreted */
   final class EntsoeException(message: String) extends RuntimeException(message)

   /** Start of the Belgian day, in UTC */
   def dayStart(date: LocalDate): DateTime =
      date.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone).withZone(DateTimeZone.UTC)

   /** End of the Belgian day (start of the next one), in UTC */
   def dayEnd(date: LocalDate): DateTime = dayStart(date.plusDays(1))

   /** Number of prices in a complete day: 24 or 96, fewer or more on the days daylight saving time starts or ends */
   def expectedPrices(date: LocalDate, resolutionMinutes: Int): Int =
      Minutes.minutesBetween(dayStart(date), dayEnd(date)).getMinutes / resolutionMinutes

   /** The last day prices can be published for: tomorrow (Belgian time) */
   def lastPublishedDay(today: LocalDate = LocalDate.now(EliaCache.BelgianTimeZone)): LocalDate = today.plusDays(1)

   /** Why there cannot be prices for the whole period, if so: it starts too early or ends too late */
   def outOfRange(startDate: LocalDate, endDate: LocalDate, today: LocalDate): Option[String] =
      val lastDay = lastPublishedDay(today)
      if startDate.isBefore(FirstDay) then
         Some(s"Day-ahead prices start on $FirstDay, the period starts on $startDate.")
      else if endDate.isAfter(lastDay) then
         Some(
           s"Day-ahead prices are published up to tomorrow ($lastDay) at most, the period ends on $endDate. " +
              "Prices for tomorrow are published around 14:00.")
      else None

   /** The API key from the environment, if set */
   def apiKeyFromEnvironment: Option[String] = sys.env.get(ApiKeyVariable).map(_.trim).filter(_.nonEmpty)

   /** The prices for the days from `startDate` up to and including `endDate`. Fails if the prices of any day are not
     * available: the failure is a [[EliaData.DayFetchException]] naming the first such day.
     */
   def fetchPeriod(
       startDate: LocalDate,
       endDate: LocalDate,
       apiKey: String,
       refreshCache: Boolean = false,
       cache: PriceCache = PriceCache.default): Try[Vector[DayPrices]] =
      fetchPeriodPerDay(startDate, endDate, apiKey, refreshCache, cache).flatMap { days =>
         days
            .collectFirst { case (day, Failure(reason)) => Failure(EliaData.DayFetchException(day, reason)) }
            .getOrElse(Success(days.map(_._2.get)))
      }

   /** The prices for each day from `startDate` up to and including `endDate`, or why they are not available (a
     * [[PricesNotPublishedException]]).
     *
     * Days that were retrieved before come from the cache. All other days are retrieved in a single request: an ENTSO-E
     * request takes about as long for a month as for a day. Complete days are cached, as published prices do not
     * change. Fails as a whole when the period is invalid or ENTSO-E cannot be reached or refuses the request.
     */
   def fetchPeriodPerDay(
       startDate: LocalDate,
       endDate: LocalDate,
       apiKey: String,
       refreshCache: Boolean = false,
       cache: PriceCache = PriceCache.default): Try[Vector[(LocalDate, Try[DayPrices])]] =
      for {
         period <- EliaData.validatePeriod(startDate, endDate)
         cached = if refreshCache then Map.empty else period.flatMap(day => cache.read(day).map(day -> _)).toMap
         missing = period.filterNot(cached.contains)
         fetched <-
            if missing.isEmpty then Success(Map.empty[LocalDate, DayPrices])
            else fetchFromEntsoe(missing.head, missing.last, apiKey)
      } yield
         // Best effort: a failure to write the cache must not fail the request
         missing.flatMap(fetched.get).filter(_.isComplete).foreach(cache.write(_): Unit)
         period.map { day =>
            day -> cached.get(day).orElse(fetched.get(day)).fold(Failure(PricesNotPublishedException(day)))(Success(_))
         }

   /** ENTSO-E expects the period in UTC */
   private val PeriodFmt: DateTimeFormatter = DateTimeFormat.forPattern("yyyyMMddHHmm").withZoneUTC()

   /** The prices of the days from `startDate` up to and including `endDate` that ENTSO-E has published, in one request
     */
   def fetchFromEntsoe(startDate: LocalDate, endDate: LocalDate, apiKey: String): Try[Map[LocalDate, DayPrices]] =
      val params = Map(
        "documentType" -> "A44",
        // A01: every period is listed, also when its price equals the previous one (A03 omits those)
        "curveType" -> "A01",
        "in_Domain" -> BiddingZone,
        "out_Domain" -> BiddingZone,
        "periodStart" -> PeriodFmt.print(dayStart(startDate)),
        "periodEnd" -> PeriodFmt.print(dayEnd(endDate)),
        "securityToken" -> apiKey)
      val response =
         try Success(quickRequest.get(uri"https://web-api.tp.entsoe.eu/api?$params").response(asStringAlways).send())
         catch
            // HTTP errors are handled below; this is a connection failure. The exception describes the request,
            // including the URL with the key: report the cause only
            case NonFatal(e) =>
               val cause = Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).toSeq.last
               Failure(EntsoeException(redact(s"Connecting to ENTSO-E failed: $cause", apiKey)))
      response.flatMap { r =>
         if r.code.code == 401 then Failure(EntsoeException(s"ENTSO-E refused the API key (HTTP 401)"))
         else
            parse(startDate, endDate, r.body).recoverWith {
               case e: EntsoeException if !r.code.isSuccess =>
                  Failure(EntsoeException(redact(s"HTTP ${r.code.code}: ${e.getMessage}", apiKey)))
            }
      }

   private def redact(message: String, apiKey: String): String =
      if apiKey.isEmpty then message else message.replace(apiKey, "<api key>")

   /** The prices of the given day in an ENTSO-E response */
   def parse(date: LocalDate, response: String): Try[DayPrices] =
      parse(date, date, response).flatMap(_.get(date).fold(Failure(PricesNotPublishedException(date)))(Success(_)))

   /** The prices per Belgian day from `startDate` up to and including `endDate` in an ENTSO-E response: a
     * Publication_MarketDocument, or an Acknowledgement_MarketDocument when there is no data (no days) or the request
     * was refused (a failure)
     */
   def parse(startDate: LocalDate, endDate: LocalDate, response: String): Try[Map[LocalDate, DayPrices]] =
      Try(scala.xml.XML.loadString(response))
         .orElse(Failure(EntsoeException(s"ENTSO-E returned an unexpected response: ${response.take(200)}")))
         .flatMap(parseDocument(startDate, endDate, _))

   private def parseDocument(startDate: LocalDate, endDate: LocalDate, doc: Elem): Try[Map[LocalDate, DayPrices]] =
      if doc.label == "Acknowledgement_MarketDocument" then
         val reason = (doc \\ "Reason" \ "text").map(_.text.trim).mkString("; ")
         if reason.contains("No matching data found") then Success(Map.empty)
         else Failure(EntsoeException(s"ENTSO-E refused the request: $reason"))
      else
         Try((doc \\ "TimeSeries" \ "Period").map(parsePeriod)).flatMap { periods =>
            // Each price with the resolution of its period, per Belgian day; a response may also cover the edges of
            // adjacent days
            val byDay = periods
               .flatMap((resolution, points) => points.map((ts, price) => (ts, price, resolution)))
               .distinctBy(_._1)
               .groupBy(_._1.withZone(EliaCache.BelgianTimeZone).toLocalDate)
               .filter((day, _) => !day.isBefore(startDate) && !day.isAfter(endDate))
            val days = byDay.map { (day, prices) =>
               prices.map(_._3).distinct match
                  case Seq(resolution) =>
                     Success(
                       day -> DayPrices(day, resolution, prices.sortBy(_._1.getMillis).map(p => p._1 -> p._2).toVector))
                  case several =>
                     Failure(
                       EntsoeException(
                         s"ENTSO-E returned prices at different resolutions for $day: ${several.mkString(", ")}"))
            }
            days.collectFirst { case Failure(e) => Failure(e) }.getOrElse(Success(days.map(_.get).toMap))
         }

   /** The resolution (minutes) of a period, with the start time and price of each of its points */
   private def parsePeriod(period: Node): (Int, Seq[(DateTime, Double)]) =
      val start = DateTime.parse((period \ "timeInterval" \ "start").text.trim).withZone(DateTimeZone.UTC)
      val resolution = (period \ "resolution").text.trim match
         case "PT15M" => 15
         case "PT30M" => 30
         case "PT60M" => 60
         case other   => throw EntsoeException(s"Unknown resolution: $other")
      val points = (period \ "Point").map { point =>
         val position = (point \ "position").text.trim.toInt
         start.plusMinutes((position - 1) * resolution) -> (point \ "price.amount").text.trim.toDouble
      }
      resolution -> points

   val CsvHeader = "DateTime;DateTime UTC;Day-ahead price (EUR/MWh)"

   private val UtcFmt: DateTimeFormatter = DateTimeFormat.forPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZoneUTC()

   /** One line per price: the start of its period in Belgian time and in UTC, and the price with a decimal point */
   def formatCsv(days: Vector[DayPrices], noHeader: Boolean): Vector[String] =
      val lines = for {
         day <- days
         (ts, price) <- day.prices
      } yield s"${ts.withZone(EliaCache.BelgianTimeZone).toString(CsvOutputDateTimeFmt)};${UtcFmt.print(ts)};" +
         String.format(java.util.Locale.ROOT, "%.2f", price)
      if noHeader then lines else CsvHeader +: lines
