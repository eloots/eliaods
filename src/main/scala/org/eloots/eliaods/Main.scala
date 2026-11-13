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
import Queries.getPrices
import org.joda.time.Instant

import caseapp.core.app.Command
import caseapp.core.argparser.{ArgParser, SimpleArgParser}
import caseapp.core.Error

import caseapp.{Name, RemainingArgs, ValueDescription}
import ujson.Value

import QueryParameters.EliaPVPDatasetCodes._
import org.joda.time.DateTime

val CsvOutputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd HH:mm")

type EliaPVOutputFormat =
   Map[DateTime, (measured: Double, mostRecentForecast: Double, monitoredCapacity: Double, loadFactor: Double)]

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
    @Name("-sd")
    @ValueDescription("Start date for pricing")
    startDate: DateTime = DateTime.now(),
    @Name("-ed")
    @ValueDescription("End date for pricing")
    endDate: DateTime = epochDT,
    @Name("-region")
    @ValueDescription("Region")
    region: String = "Belgium",
    @Name("-nh")
    @ValueDescription("No header")
    noHeader: Boolean = false)

object Main extends Command[Options]:

   def realtimeValue(in: Value): Double =
      if in.isNull then 0 else in.num

   def formatPVresults(data: EliaPVOutputFormat, noHeader: Boolean): Vector[String] =
      val results = for {
         dates = data.keySet.toVector.sorted
         date <- dates
         measured = data(date).measured
         monitoredCapacity = data(date).monitoredCapacity
         mostRecentForecast = data(date).mostRecentForecast
         loadFactor = data(date).loadFactor

      } yield f"""${date.toString(
           CsvOutputDateTimeFmt)};$measured;$mostRecentForecast;$monitoredCapacity;$loadFactor%.3f"""
      if noHeader then results
      else "DateTime;Measured;Most recent forecast;Monitored capacity;Loadfactor" +: results

   def run(options: Options, args: RemainingArgs): Unit = {
      val nSamples = 96
      val region = options.region
      val startDate = formattedPeriodDate(options.startDate)
      val dataset = Queries.selectDataset(options.startDate)

      val tryResponse =
         Try(
           getPrices(
             dataset = dataset,
             startDateTime = startDate,
             region = region,
             // gridconnectiontype = "Total",
             orderBy = "datetime",
             timezone = "Europe/Berlin",
             offset = 0,
             limit = nSamples,
             includeLinks = "false",
             include_app_metas = "false"))

      tryResponse match {
         case Success(response) =>
            val responseJson = ujson.read(response)
            val measuredField = dataset match {
               case ODS032 | ODS210 => "measured"
               case ODS209          => "measured_upscaled"
            }
            val data: EliaPVOutputFormat = (for {
               row <- responseJson("results").arr
               sampleDateTime = DateTime.parse(row("datetime").str)
               measured = realtimeValue(row(measuredField))
               monitoredCapacity = row("monitoredcapacity").num
               mostRecentForecast = row("mostrecentforecast").num
            } yield sampleDateTime -> (
              measured = measured,
              mostRecentForecast = mostRecentForecast,
              monitoredCapacity = monitoredCapacity,
              loadFactor = measured / monitoredCapacity)).toMap

            println(s"""${formatPVresults(data, options.noHeader).mkString("\n")}""")
         // val normalisedSolar: (r: Double, e: Double) = data.foldLeft((0.0d, 0.0d)) {
         //    case ((realtime, estimate), (_, (r, e, _, _))) => (realtime + r, estimate + e)
         // }
         // println(s"Start date;Region;Realtime;Estimate")
         // println(
         //   f"${startDate};${region};${normalisedSolar.r / nSamples * 100.0}%3.3f;${normalisedSolar.e / nSamples * 100.0}%3.3f")
         case Failure(reason) =>
            println(reason.getMessage()); println(reason.getCause())
      }
   }
