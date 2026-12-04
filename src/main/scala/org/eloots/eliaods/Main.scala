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

import caseapp.{Name, RemainingArgs, ValueDescription}

import org.joda.time.DateTime

val CsvOutputDateTimeFmt: DateTimeFormatter =
   DateTimeFormat.forPattern("yyyy-MM-dd HH:mm")

type EliaPVDataElement =
   (PVMeasured: Double, PVMostRecentForecast: Double, PVMonitoredCapacity: Double, PVLoadFactor: Double)
type EliaPVData = Map[DateTime, EliaPVDataElement]

type EliaWindDataElement =
   (windMeasured: Double, windMostRecentForecast: Double, windMonitoredCapacity: Double, windLoadFactor: Double)
type EliaWindData = Map[DateTime, EliaWindDataElement]

type EliaAgregateDataElement = (eliaPVDataElement: EliaPVDataElement, eliaWindDataElement: EliaWindDataElement)
type EliaAgregateData = Map[DateTime, EliaAgregateDataElement]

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

implicit lazy val ProductionTypeParser: ArgParser[ProductionType] =
   SimpleArgParser.from("my-string") { input =>
      input.toLowerCase() match {
         case "wind"         => Right(ProductionType.Wind)
         case "pv" | "solar" => Right(ProductionType.PV)
         case _ => Left(Error.Other(s"""unknown production type: $input. Choose one from ${ProductionTypeNames}"""))
      }
   }

enum ProductionType:
   case PV
   case Wind
   def name = this.toString.toLowerCase()
export ProductionType._
val ProductionTypeNames = ProductionType.values.toList.map(v => s""""$v"""").mkString(", ")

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
    noHeader: Boolean = false,
    @Name("-pt")
    @ValueDescription("Energy production type")
    productionType: ProductionType = ProductionType.PV)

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

      exitOnInconsistenciesInData(PVData, windData)

      val mergedData = mergeData(PVData, windData)

      mergedData match {
         case Success(value) =>
            println(s"""${QueriesAgregate.formatResultsAgregate(value, options.noHeader).mkString("\n")}""")
         case Failure(reason) =>
            println(reason.getMessage()); println(reason.getCause())
      }
   }

   def exitOnInconsistenciesInData(pvData: Try[EliaPVData], windData: Try[EliaWindData]): Unit =
      val PVKeySet = pvData.get.keySet
      val WindKeySet = windData.get.keySet
      if PVKeySet != WindKeySet then
         System.err.println(s"No PV and Wind energy data found for the specified date")
         System.exit(-1)

   def mergeData(pvDataT: Try[EliaPVData], windDataT: Try[EliaWindData]): Try[Map[DateTime, EliaAgregateDataElement]] =
      for {
         pvData <- pvDataT
         windData <- windDataT
         sampleDateTimes = pvData.keySet.toVector.sorted
         mergedData: Vector[(DateTime, EliaAgregateDataElement)] =
            for {
               sampleDateTime <- sampleDateTimes
               pvSample = pvData(sampleDateTime)
               windSample = windData(sampleDateTime)
            } yield sampleDateTime -> ((pvSample, windSample))
      } yield mergedData.toMap
