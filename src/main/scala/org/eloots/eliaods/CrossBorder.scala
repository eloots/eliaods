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

import scala.util.{Failure, Success, Try}

import org.joda.time.{DateTime, LocalDate}
import sttp.client4.quick.*

/** The physical flows on the interconnections between the Belgian bidding zone and its neighbours, per quarter hour, in
  * MW: positive is export from Belgium, negative is import into Belgium.
  *
  * Elia publishes them in two datasets: ods026 has the validated flows up to yesterday, ods160 the near-real-time flows
  * of today, which Elia replaces by validated metering data after a few days.
  */
object CrossBorder:

   /** A border with a neighbouring bidding zone. Before its interconnection went into service, there was no flow across
     * it: the border has no values for those days, and counts as 0 in the net flow.
     *
     * @param label
     *   the name of the neighbour, as reported
     * @param firstDay
     *   the first day Elia has flows across the border for (Belgian time)
     */
   enum Border(val label: String, val firstDay: LocalDate):
      case Netherlands extends Border("Netherlands", LocalDate(2015, 1, 1))
      case Germany extends Border("Germany", LocalDate(2020, 9, 21)) // ALEGrO
      case Luxembourg extends Border("Luxembourg", LocalDate(2017, 10, 1))
      case France extends Border("France", LocalDate(2015, 1, 1))
      case UnitedKingdom extends Border("United Kingdom", LocalDate(2018, 12, 1)) // Nemo Link

      /** The key in the cache files and the web application's JSON, e.g. "unitedKingdom" */
      def key: String = toString.head.toLower +: toString.tail

      def existsOn(date: LocalDate): Boolean = !date.isBefore(firstDay)

   object Border:
      /** The border of an Elia control area name: "UnitedKingdom" in ods026, "United Kingdom" in ods160 */
      def fromControlArea(name: String): Option[Border] =
         values.find(_.toString.equalsIgnoreCase(name.filter(_.isLetter)))

      def fromKey(key: String): Option[Border] = values.find(_.key == key)

   /** The flows of one quarter hour: a value for each border that existed on that day, NaN where Elia has none */
   type Flows = Map[Border, Double]

   /** The flows of a day, per quarter hour */
   type Data = Map[DateTime, Flows]

   /** The first day Elia has cross-border flows for */
   val FirstDay: LocalDate = Border.values.map(_.firstDay).minBy(_.toDate)

   /** Elia has no cross-border flows for the day (yet) */
   final case class NoFlowsException(date: LocalDate)
       extends RuntimeException(s"Elia has no cross-border flows for $date (yet)")

   /** The net flow: export (positive) or import (negative); NaN when a border has no value */
   def net(flows: Flows): Double = flows.values.sum

   enum Dataset:
      case ODS026 // validated flows, up to yesterday
      case ODS160 // near-real-time flows, today
      def name: String = toString.toLowerCase

   /** Why the period cannot be reported, if so: it starts before the first flows or ends after today */
   def outOfRange(startDate: LocalDate, endDate: LocalDate, today: LocalDate): Option[String] =
      if startDate.isBefore(FirstDay) then
         Some(s"Cross-border flows start on $FirstDay, the period starts on $startDate.")
      else if endDate.isAfter(today) then
         Some(s"Cross-border flows are published up to today ($today), the period ends on $endDate.")
      else None

   /** The flows of the given day: from the cache if available, otherwise from Elia */
   def fetch(
       date: LocalDate,
       refreshCache: Boolean = false,
       cache: EliaCache = EliaCache.default,
       today: => LocalDate = LocalDate.now(EliaCache.BelgianTimeZone)): Try[Data] =
      val cached = if refreshCache then None else cache.readCrossBorder(date)
      cached match
         case Some(data) => Success(data)
         case None       =>
            val now = today
            val fetched = fromElia(date, now)
            fetched.foreach { data =>
               // Best effort: a failure to write the cache must not fail the request
               if EliaCache.isCrossBorderComplete(date, data, now) then cache.writeCrossBorder(date, data): Unit
            }
            fetched

   /** The flows of the days from `startDate` up to and including `endDate`, up to `parallelism` days at the same time.
     * Fails if any day fails: the failure is a [[EliaData.DayFetchException]] naming the first such day.
     */
   def fetchPeriod(
       startDate: LocalDate,
       endDate: LocalDate,
       refreshCache: Boolean = false,
       parallelism: Int = EliaData.DefaultParallelism,
       cache: EliaCache = EliaCache.default): Try[Data] =
      for {
         period <- EliaData.validatePeriod(startDate, endDate)
         results <- EliaData.fetchDays(period, parallelism)(day => fetch(day, refreshCache, cache))
      } yield results.flatMap((_, data) => data).toMap

   /** The flows of the day from Elia. Days before today come from ods026; today and yesterday also from ods160, which
     * fills in what ods026 does not have yet (e.g. just after midnight). Fails when Elia has no flows for the day.
     */
   def fromElia(date: LocalDate, today: LocalDate): Try[Data] =
      if date.isAfter(today) then
         Failure(IllegalArgumentException(s"No cross-border flows for $date: it is after today"))
      else
         val validated = if date.isBefore(today) then Some(query(Dataset.ODS026, date)) else None
         // Elia refreshes its near-real-time dataset by emptying and refilling it: an empty day is most likely refilled
         val nearRealTime =
            if date.isBefore(today.minusDays(1)) then None
            else
               Some(
                 EliaData.retryUntil[Try[Map[DateTime, Map[Border, Double]]]](
                   r => r.fold(_ => true, _.nonEmpty) || date.isBefore(today),
                   EliaData.RefreshRetries,
                   EliaData.RefreshPauseMillis)(query(Dataset.ODS160, date)))
         for {
            primary <- validated.getOrElse(Success(Map.empty))
            // The near-real-time flows only complement the validated ones: a failure to retrieve them only matters today
            secondary <- nearRealTime match
               case Some(Failure(e)) if validated.isEmpty => Failure(e)
               case Some(Success(rows))                   => Success(rows)
               case _                                     => Success(Map.empty)
            data = combine(date, primary, secondary)
            _ <-
               if data.isEmpty then Failure(NoFlowsException(date))
               else Success(())
         } yield data

   /** The quarter hours of both, each with a value for every border that existed on the day: the primary one's, else
     * the secondary one's, else NaN
     */
   def combine(
       date: LocalDate,
       primary: Map[DateTime, Map[Border, Double]],
       secondary: Map[DateTime, Map[Border, Double]]): Data =
      val borders = Border.values.toVector.filter(_.existsOn(date))
      (primary.keySet ++ secondary.keySet).map { ts =>
         val p = primary.getOrElse(ts, Map.empty)
         val s = secondary.getOrElse(ts, Map.empty)
         ts -> borders.map { b =>
            val value = p.get(b).filterNot(_.isNaN).orElse(s.get(b).filterNot(_.isNaN)).getOrElse(Double.NaN)
            b -> value
         }.toMap
      }.toMap

   /** The flows of one day in one dataset: one request, grouped per quarter hour and border (which allows more than the
     * 100 records a plain request returns)
     */
   private def query(dataset: Dataset, date: LocalDate): Try[Map[DateTime, Map[Border, Double]]] =
      val start = formattedPeriodDate(date.toDateTimeAtStartOfDay)
      val end = formattedPeriodDate(date.plusDays(1).toDateTimeAtStartOfDay)
      val params: Map[String, String | Int] = Map(
        "select" -> "datetime, controlarea, sum(physicalflowatborder) as flow",
        "where" -> s"""datetime>="$start" AND datetime<"$end"""",
        "group_by" -> "datetime, controlarea",
        "order_by" -> "datetime",
        "timezone" -> "Europe/Berlin",
        "limit" -> Border.values.length * EliaData.SamplesPerDay)
      val request = quickRequest
         .get(uri"https://opendata.elia.be/api/explore/v2.1/catalog/datasets/${dataset.name}/records?$params")
         .contentType("application/json")
      for {
         body <- Try(request.send().body)
         rows <- Try(parse(ujson.read(body)))
      } yield rows

   def parse(json: ujson.Value): Map[DateTime, Map[Border, Double]] =
      json("results").arr.toVector
         .flatMap { row =>
            Border.fromControlArea(row("controlarea").str).map { border =>
               val flow = row("flow")
               (DateTime.parse(row("datetime").str), border, if flow.isNull then Double.NaN else flow.num)
            }
         }
         .groupBy(_._1)
         .map((ts, rows) => ts -> rows.map((_, b, v) => b -> v).toMap)

   val CsvHeader: String =
      "DateTime;DateTime UTC;" + Border.values.map(b => s"${b.label} (MW)").mkString(";") + ";Net (MW)"

   /** One line per quarter hour; a border without interconnection yet is 0, a value Elia has not published "nan" */
   def formatCsv(data: Data, noHeader: Boolean): Vector[String] =
      def fmt(value: Double) = if value.isNaN then "nan" else String.format(java.util.Locale.ROOT, "%.3f", value)
      val lines = data.keySet.toVector.sorted.map { ts =>
         val flows = data(ts)
         s"${ts.toString(CsvOutputDateTimeFmt)};${IsoNoMillis.print(ts)};" +
         Border.values.map(b => fmt(flows.getOrElse(b, 0.0))).mkString(";") + ";" + fmt(net(flows))
      }
      if noHeader then lines else CsvHeader +: lines
