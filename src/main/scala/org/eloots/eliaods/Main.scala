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
import org.joda.time.DateTime
import ujson.Value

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
    // @Name("-bz")
    // @ValueDescription("Bidding Zone")
    // biddingZone: String = "BE",
    @Name("-sd")
    @ValueDescription("Start date for pricing")
    startDate: DateTime = DateTime.now(),
    @Name("-ed")
    @ValueDescription("End date for pricing")
    endDate: DateTime = epochDT,
    @Name("-region")
    @ValueDescription("Region")
    region: String = "Belgium")

object Main extends Command[Options]:

   def realtimeValue(in: Value): Double =
      if in.isNull then 0 else in.num
   def run(options: Options, args: RemainingArgs): Unit = {

      // def setPeriodEnd(endDate: DateTime): String =
      //    if endDate == epochDT then formattedPeriodDate(options.startDate)
      //    else formattedPeriodDate(endDate)

      val nSamples = 96
      val region = options.region
      println(s"Start date = ${options.startDate}")
      val migrationDate = DateTime.parse("20261026", inputDateFmt)
      println(s"Migration date: $migrationDate")
      if options.startDate < DateTime.parse("20261026", inputDateFmt) then println("Using ods032")
      else println("Using ods209 or ods210")
      val startDate = formattedPeriodDate(options.startDate)
      println(s"Start date & time: $startDate")
      val dataset = Queries.selectDataset(options.startDate)
      println(s"Data set: $dataset")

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

      // val l = List(1, null, 3, null, null, 5, -1)

      // val lout = l.foldLeft(0) { (acc, x) =>
      //    x match {
      //       case null  => acc
      //       case value => acc + value.nn
      //    }
      // }
      // println(lout)

      tryResponse match {
         case Success(response) =>
            println(s"$response\n\n\n")
            val responseJson = ujson.read(response)
            val measuredField = dataset match {
               case "ods032" | "ods210" => "measured"
               case "ods209"            => "measured_upscaled"
            }
            val data = responseJson("results").arr.map(row => {
               (
                 row("datetime").str,
                 realtimeValue(row(measuredField)) /
                    row("monitoredcapacity").num,
                 row("mostrecentforecast").num / row("monitoredcapacity").num)
            })
            val normalisedSolar: (r: Double, e: Double) = data.foldLeft((0.0d, 0.0d)) {
               case ((realtime, estimate), (_, r, e)) => (realtime + r, estimate + e)
            }
            println(s"Start date;Region;Realtime;Estimate")
            println(
              f"${startDate};${region};${normalisedSolar.r / nSamples * 100.0}%3.3f;${normalisedSolar.e / nSamples * 100.0}%3.3f")
            println()
            println(data.mkString("\n"))
         // println()
         // println(response)
         case Failure(reason) =>
            println(reason.getMessage()); println(reason.getCause())
      }
   }
