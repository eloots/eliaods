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

import java.nio.file.{Files, Path, Paths, StandardCopyOption}

import scala.util.Try

import dev.dirs.ProjectDirectories
import org.joda.time.{DateTime, DateTimeZone, Duration, LocalDate}

/** File cache with the merged Elia data of complete days: one JSON file per region and day.
  *
  * Only days that ended at least a day ago (in Belgian time) and for which PV and wind samples are available for every
  * quarter of an hour are cached. Elia publishes data with a delay of up to several hours (and lists today's samples
  * without measurements), so today's and yesterday's data and days with missing samples are always retrieved from Elia.
  * The cache is best effort: when it cannot be read or written, data is retrieved from Elia as if there were no cache.
  *
  * @param directory
  *   the cache root directory, evaluated when the cache is first used
  */
final class EliaCache(directory: => Try[Path]):
   import EliaCache.*

   private lazy val root: Try[Path] = directory.map(_.resolve(FormatVersion))

   def file(date: LocalDate, region: String): Try[Path] =
      root.map(_.resolve(region.filter(_.isLetterOrDigit)).resolve(s"$date.json"))

   /** The cached data for the given day. Data cached with production data also serves requests without it. */
   def read(date: LocalDate, region: String, withProduction: Boolean): Option[EliaAgregateData] =
      for {
         path <- file(date, region).toOption
         if Files.isRegularFile(path)
         json <- Try(ujson.read(Files.readString(path))).toOption
         data <- Try(decode(json)).toOption
         if data.nonEmpty
         cachedWithProduction <- Try(json("withProduction").bool).toOption
         if !withProduction || cachedWithProduction
      } yield
         if withProduction then data
         else data.map((ts, sample) => ts -> ((sample.eliaPVDataElement, sample.eliaWindDataElement, None)))

   /** Stores the data of a complete day. The file is replaced atomically, so concurrent readers never see a partial
     * file.
     *
     * @param withProduction
     *   production data was retrieved; samples without production data are gaps in Elia's production data
     */
   def write(date: LocalDate, region: String, data: EliaAgregateData, withProduction: Boolean): Try[Unit] =
      for {
         path <- file(date, region)
         _ <- Try {
            Files.createDirectories(path.getParent)
            val tmp = Files.createTempFile(path.getParent, s"$date-", ".tmp")
            try
               Files.writeString(tmp, ujson.write(encode(data, withProduction), indent = 1))
               Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            finally Files.deleteIfExists(tmp)
         }
      } yield ()

object EliaCache:

   /** Bumped when the file format changes, so that files in an older format are ignored */
   val FormatVersion = "v2"

   val BelgianTimeZone: DateTimeZone = DateTimeZone.forID("Europe/Brussels")

   /** The platform's canonical cache directory:
     *   - Linux: `$XDG_CACHE_HOME/eliaods` or `~/.cache/eliaods`
     *   - macOS: `~/Library/Caches/org.eloots.eliaods`
     *   - Windows: `%LOCALAPPDATA%\eloots\eliaods\cache`
     */
   def platformDirectory: Try[Path] =
      Try(ProjectDirectories.from("org", "eloots", "eliaods").cacheDir)
         .filter(dir => dir != null && dir.nonEmpty)
         .map(dir => Paths.get(dir))

   /** The cache in the platform's canonical cache directory */
   lazy val default: EliaCache = EliaCache(platformDirectory)

   /** Number of quarter hours in the given day: 96, or 92/100 when daylight saving time starts/ends */
   def expectedSamples(date: LocalDate): Int =
      val start = date.toDateTimeAtStartOfDay(BelgianTimeZone)
      val end = date.plusDays(1).toDateTimeAtStartOfDay(BelgianTimeZone)
      (Duration(start, end).getStandardMinutes / 15).toInt

   /** The day ended at least a day ago and has a sample for every quarter hour, with PV and wind measurements unless
     * the day is older than [[MeasurementSettleDays]], so its data will not change anymore
     */
   def isComplete(date: LocalDate, data: EliaAgregateData, today: LocalDate = LocalDate.now(BelgianTimeZone)): Boolean =
      date.isBefore(today.minusDays(1)) && data.size == expectedSamples(date) &&
         (date.isBefore(today.minusDays(MeasurementSettleDays)) ||
            data.values.forall(s => !s.eliaPVDataElement.PVMeasured.isNaN && !s.eliaWindDataElement.windMeasured.isNaN))

   /** After this many days, a measurement that Elia has not published is considered a permanent gap (Elia's history has
     * them, e.g. PV at 23:45 on 2024-10-15), so the day is cached with the gap. Before that, it may still be published.
     */
   val MeasurementSettleDays = 7

   // Only measured values are stored; load factors are derived from them when reading. A value that is not available
   // (NaN, e.g. a measurement that was not published) is stored as null.
   private def num(value: Double): ujson.Value =
      if value.isNaN || value.isInfinite then ujson.Null else ujson.Num(value)
   private def optNum(value: ujson.Value): Double = if value.isNull then Double.NaN else value.num

   private[eliaods] def encode(data: EliaAgregateData, withProduction: Boolean): ujson.Value =
      ujson.Obj(
        "withProduction" -> withProduction,
        "samples" -> ujson.Arr.from(data.keySet.toVector.sorted.map { ts =>
           val sample = data(ts)
           val pv = sample.eliaPVDataElement
           val wind = sample.eliaWindDataElement
           val obj = ujson.Obj(
             "datetime" -> IsoNoMillis.print(ts),
             "pv" -> ujson.Obj(
               "measured" -> num(pv.PVMeasured),
               "mostRecentForecast" -> num(pv.PVMostRecentForecast),
               "monitoredCapacity" -> num(pv.PVMonitoredCapacity)),
             "wind" -> ujson.Obj(
               "measured" -> num(wind.windMeasured),
               "mostRecentForecast" -> num(wind.windMostRecentForecast),
               "monitoredCapacity" -> num(wind.windMonitoredCapacity)))
           sample.eliaProductionElementsO.foreach { p =>
              obj("production") = ujson.Obj(
                "biomass" -> num(p.eliaProductionBiomass),
                "energyStorage" -> num(p.eliaProductionEnergyStorage),
                "nuclear" -> num(p.eliaProductionNuclear),
                "windOffshore" -> num(p.eliaProductionWindOffshore),
                "windOnshore" -> num(p.eliaProductionWindOnshore),
                "fossilGas" -> num(p.eliaProductionFossilGas),
                "fossilOil" -> num(p.eliaProductionFossilOil),
                "hydroPumpedStorage" -> num(p.eliaProductionHydroPumpedStorage),
                "hydroRunOfRiverAndPoundage" -> num(p.eliaProductionHydroRunOfRiverAndPoundage),
                "other" -> num(p.eliaProductionOther),
                "waste" -> num(p.eliaProductionWaste),
                "solar" -> num(p.eliaProductionSolar),
                "allRenewables" -> num(p.eliaProductionAllRenewables),
                "allRenewablesAndNuclear" -> num(p.eliaProductionAllRenewablesAndNuclear))
           }
           obj
        }))

   private[eliaods] def decode(json: ujson.Value): EliaAgregateData =
      json("samples").arr.map { sample =>
         val pv = sample("pv")
         val wind = sample("wind")
         val pvMeasured = optNum(pv("measured"))
         val pvCapacity = optNum(pv("monitoredCapacity"))
         val windMeasured = optNum(wind("measured"))
         val windCapacity = optNum(wind("monitoredCapacity"))
         val production: Option[EliaProductionDataElements] = sample.obj.get("production").map { p =>
            (
              eliaProductionBiomass = optNum(p("biomass")),
              eliaProductionEnergyStorage = optNum(p("energyStorage")),
              eliaProductionNuclear = optNum(p("nuclear")),
              eliaProductionWindOffshore = optNum(p("windOffshore")),
              eliaProductionWindOnshore = optNum(p("windOnshore")),
              eliaProductionFossilGas = optNum(p("fossilGas")),
              eliaProductionFossilOil = optNum(p("fossilOil")),
              eliaProductionHydroPumpedStorage = optNum(p("hydroPumpedStorage")),
              eliaProductionHydroRunOfRiverAndPoundage = optNum(p("hydroRunOfRiverAndPoundage")),
              eliaProductionOther = optNum(p("other")),
              eliaProductionWaste = optNum(p("waste")),
              eliaProductionSolar = optNum(p("solar")),
              eliaProductionAllRenewables = optNum(p("allRenewables")),
              eliaProductionAllRenewablesAndNuclear = optNum(p("allRenewablesAndNuclear")))
         }
         val pvElements: EliaPVDataElements = (
           PVMeasured = pvMeasured,
           PVMostRecentForecast = optNum(pv("mostRecentForecast")),
           PVMonitoredCapacity = pvCapacity,
           PVLoadFactor = pvMeasured / pvCapacity)
         val windElements: EliaWindDataElements = (
           windMeasured = windMeasured,
           windMostRecentForecast = optNum(wind("mostRecentForecast")),
           windMonitoredCapacity = windCapacity,
           windLoadFactor = windMeasured / windCapacity)
         DateTime.parse(sample("datetime").str) -> ((pvElements, windElements, production))
      }.toMap
