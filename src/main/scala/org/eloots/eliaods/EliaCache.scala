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

import scala.jdk.CollectionConverters.*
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
      file(date, region).flatMap(writeAtomically(_, date, encode(data, withProduction)))

   /** The file with the production data of a day on its own, retrieved without PV and wind data */
   def productionFile(date: LocalDate, region: String): Try[Path] =
      root.map(_.resolve(region.filter(_.isLetterOrDigit)).resolve("production").resolve(s"$date.json"))

   /** The cached production data of the given day: from its own file, or else from a day cached with production data
     * (samples without production data are gaps in Elia's production data, and left out)
     */
   def readProduction(date: LocalDate, region: String): Option[EliaProductionData] =
      val own = for {
         path <- productionFile(date, region).toOption
         if Files.isRegularFile(path)
         json <- Try(ujson.read(Files.readString(path))).toOption
         data <- Try(decodeProductionData(json)).toOption
         if data.nonEmpty
      } yield data
      own.orElse(
        read(date, region, withProduction = true)
           .map(_.flatMap((ts, sample) => sample.eliaProductionElementsO.map(ts -> _)))
           .filter(_.nonEmpty))

   /** Stores the production data of a complete day (see [[EliaCache.isProductionComplete]]) */
   def writeProduction(date: LocalDate, region: String, data: EliaProductionData): Try[Unit] =
      productionFile(date, region).flatMap(writeAtomically(_, date, encodeProductionData(data)))

   /** The file with the cross-border flows of a day (they are not per region) */
   def crossBorderFile(date: LocalDate): Try[Path] =
      root.map(_.resolve("cross-border").resolve(s"$date.json"))

   def readCrossBorder(date: LocalDate): Option[CrossBorder.Data] = crossBorderFile(date).toOption.flatMap(readFlows)

   /** Stores the cross-border flows of a complete day (see [[EliaCache.isCrossBorderComplete]]) */
   def writeCrossBorder(date: LocalDate, data: CrossBorder.Data): Try[Unit] =
      crossBorderFile(date).flatMap(writeAtomically(_, date, encodeCrossBorder(data)))

   /** The file with the near-real-time cross-border flows sampled during a day (see [[CrossBorder.sample]]), kept until
     * Elia's validated flows of the day are complete
     */
   def sampledCrossBorderFile(date: LocalDate): Try[Path] =
      root.map(_.resolve(SampledCrossBorderDirectory).resolve(s"$date.json"))

   def readSampledCrossBorder(date: LocalDate): Option[CrossBorder.Data] =
      sampledCrossBorderFile(date).toOption.flatMap(readFlows)

   def writeSampledCrossBorder(date: LocalDate, data: CrossBorder.Data): Try[Unit] =
      sampledCrossBorderFile(date).flatMap(writeAtomically(_, date, encodeCrossBorder(data)))

   def deleteSampledCrossBorder(date: LocalDate): Try[Unit] =
      sampledCrossBorderFile(date).flatMap(path => Try(Files.deleteIfExists(path): Unit))

   /** The days with sampled near-real-time cross-border flows, in order */
   def sampledCrossBorderDays: Vector[LocalDate] = daysIn(SampledCrossBorderDirectory)

   /** The file with the near-real-time PV and wind data (for the whole of Belgium) sampled during a day (see
     * [[PVWindSamples.sample]]), kept until Elia's historical datasets have every measurement of the day
     */
   def sampledPVWindFile(date: LocalDate): Try[Path] =
      root.map(_.resolve(SampledPVWindDirectory).resolve(s"$date.json"))

   def readSampledPVWind(date: LocalDate): Option[EliaAgregateData] =
      for {
         path <- sampledPVWindFile(date).toOption
         if Files.isRegularFile(path)
         json <- Try(ujson.read(Files.readString(path))).toOption
         data <- Try(decode(json)).toOption
         if data.nonEmpty
      } yield data

   def writeSampledPVWind(date: LocalDate, data: EliaAgregateData): Try[Unit] =
      sampledPVWindFile(date).flatMap(writeAtomically(_, date, encode(data, withProduction = false)))

   def deleteSampledPVWind(date: LocalDate): Try[Unit] =
      sampledPVWindFile(date).flatMap(path => Try(Files.deleteIfExists(path): Unit))

   /** The days with sampled near-real-time PV and wind data, in order */
   def sampledPVWindDays: Vector[LocalDate] = daysIn(SampledPVWindDirectory)

   /** The days of the files in a directory of the cache, in order */
   private def daysIn(directory: String): Vector[LocalDate] =
      root.toOption
         .map(_.resolve(directory))
         .filter(Files.isDirectory(_))
         .flatMap { dir =>
            Try {
               val stream = Files.list(dir)
               try
                  stream.iterator.asScala.toVector.flatMap(p =>
                     Try(LocalDate.parse(p.getFileName.toString.stripSuffix(".json"))).toOption)
               finally stream.close()
            }.toOption
         }
         .getOrElse(Vector.empty)
         .sortBy(_.toDate)

   private def readFlows(path: Path): Option[CrossBorder.Data] =
      for {
         _ <- Option.when(Files.isRegularFile(path))(())
         json <- Try(ujson.read(Files.readString(path))).toOption
         data <- Try(decodeCrossBorder(json)).toOption
         if data.nonEmpty
      } yield data

   /** The file is replaced atomically, so concurrent readers never see a partial file */
   private def writeAtomically(path: Path, date: LocalDate, json: ujson.Value): Try[Unit] =
      Try {
         Files.createDirectories(path.getParent)
         val tmp = Files.createTempFile(path.getParent, s"$date-", ".tmp")
         try
            Files.writeString(tmp, ujson.write(json, indent = 1))
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
         finally Files.deleteIfExists(tmp)
      }

object EliaCache:

   /** Bumped when the file format changes, so that files in an older format are ignored */
   val FormatVersion = "v2"

   private val SampledCrossBorderDirectory = "cross-border-sampled"
   private val SampledPVWindDirectory = "pv-wind-sampled"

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
     * the day is older than [[MeasurementSettleDays]], so its data will not change anymore. With production data, its
     * production data must be complete too (see [[isProductionComplete]]): Elia publishes it later than PV and wind.
     */
   def isComplete(
       date: LocalDate,
       data: EliaAgregateData,
       today: LocalDate = LocalDate.now(BelgianTimeZone),
       withProduction: Boolean = false): Boolean =
      date.isBefore(today.minusDays(1)) && data.size == expectedSamples(date) &&
         (date.isBefore(today.minusDays(MeasurementSettleDays)) ||
            data.values.forall(s =>
               !s.eliaPVDataElement.PVMeasured.isNaN && !s.eliaWindDataElement.windMeasured.isNaN)) &&
         (!withProduction ||
            isProductionComplete(date, data.flatMap((ts, s) => s.eliaProductionElementsO.map(ts -> _)), today))

   /** The day ended at least a day ago and has production data for every quarter hour, or, when the day is older than
     * [[MeasurementSettleDays]], for at least one: Elia's production data has permanent gaps
     */
   def isProductionComplete(
       date: LocalDate,
       data: EliaProductionData,
       today: LocalDate = LocalDate.now(BelgianTimeZone)): Boolean =
      date.isBefore(today.minusDays(1)) && data.nonEmpty &&
         (data.size == expectedSamples(date) || date.isBefore(today.minusDays(MeasurementSettleDays)))

   /** The day is older than [[MeasurementSettleDays]], so Elia has replaced its near-real-time flows by validated ones,
     * and it has flows
     */
   def isCrossBorderComplete(
       date: LocalDate,
       data: CrossBorder.Data,
       today: LocalDate = LocalDate.now(BelgianTimeZone)): Boolean =
      date.isBefore(today.minusDays(MeasurementSettleDays)) && data.nonEmpty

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
               "measuredOffshore" -> num(wind.windMeasuredOffshore),
               "measuredOnshore" -> num(wind.windMeasuredOnshore),
               "mostRecentForecast" -> num(wind.windMostRecentForecast),
               "monitoredCapacity" -> num(wind.windMonitoredCapacity)))
           sample.eliaProductionElementsO.foreach(p => obj("production") = encodeProduction(p))
           obj
        }))

   private[eliaods] def encodeProduction(p: EliaProductionDataElements): ujson.Value =
      ujson.Obj(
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

   private def decodeProduction(p: ujson.Value): EliaProductionDataElements =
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

   private[eliaods] def encodeProductionData(data: EliaProductionData): ujson.Value =
      ujson.Obj("samples" -> ujson.Arr.from(data.keySet.toVector.sorted.map { ts =>
         ujson.Obj("datetime" -> IsoNoMillis.print(ts), "production" -> encodeProduction(data(ts)))
      }))

   private[eliaods] def decodeProductionData(json: ujson.Value): EliaProductionData =
      json("samples").arr
         .map(sample => DateTime.parse(sample("datetime").str) -> decodeProduction(sample("production")))
         .toMap

   private[eliaods] def decode(json: ujson.Value): EliaAgregateData =
      json("samples").arr.map { sample =>
         val pv = sample("pv")
         val wind = sample("wind")
         val pvMeasured = optNum(pv("measured"))
         val pvCapacity = optNum(pv("monitoredCapacity"))
         val windMeasured = optNum(wind("measured"))
         val windCapacity = optNum(wind("monitoredCapacity"))
         val production: Option[EliaProductionDataElements] = sample.obj.get("production").map(decodeProduction)
         val pvElements: EliaPVDataElements = (
           PVMeasured = pvMeasured,
           PVMostRecentForecast = optNum(pv("mostRecentForecast")),
           PVMonitoredCapacity = pvCapacity,
           PVLoadFactor = pvMeasured / pvCapacity)
         val windElements: EliaWindDataElements = (
           windMeasured = windMeasured,
           // Not in the files written before offshore and onshore wind were told apart
           windMeasuredOffshore = wind.obj.get("measuredOffshore").fold(Double.NaN)(optNum),
           windMeasuredOnshore = wind.obj.get("measuredOnshore").fold(Double.NaN)(optNum),
           windMostRecentForecast = optNum(wind("mostRecentForecast")),
           windMonitoredCapacity = windCapacity,
           windLoadFactor = windMeasured / windCapacity)
         DateTime.parse(sample("datetime").str) -> ((pvElements, windElements, production))
      }.toMap

   /** A border that had no interconnection yet on the day has no key; a missing value is null */
   private[eliaods] def encodeCrossBorder(data: CrossBorder.Data): ujson.Value =
      ujson.Obj("samples" -> ujson.Arr.from(data.keySet.toVector.sorted.map { ts =>
         val flows = data(ts)
         ujson.Obj(
           "datetime" -> IsoNoMillis.print(ts),
           "flows" -> ujson.Obj.from(CrossBorder.Border.values.toSeq.flatMap(b => flows.get(b).map(b.key -> num(_)))))
      }))

   private[eliaods] def decodeCrossBorder(json: ujson.Value): CrossBorder.Data =
      json("samples").arr.map { sample =>
         DateTime.parse(sample("datetime").str) -> sample("flows").obj.toMap.flatMap((key, value) =>
            CrossBorder.Border.fromKey(key).map(_ -> optNum(value)))
      }.toMap
