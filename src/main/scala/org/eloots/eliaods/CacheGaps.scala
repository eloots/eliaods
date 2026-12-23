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

import java.nio.file.{Files, Path, StandardCopyOption}

import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

import org.joda.time.format.DateTimeFormat
import org.joda.time.{DateTime, LocalDate}

/** Finds the gaps in the cache files and fills them in where the source has the data now.
  *
  * A gap is a quarter hour (or price period) of a cached day without a value that the source should have. A day with
  * gaps is retrieved again into a scratch cache; its file replaces the cached one only when it has fewer gaps, so data
  * is never lost. Elia's production data and its validated cross-border flows have permanent gaps in their history:
  * those days stay as they are.
  *
  * A PV measurement missing at night (forecast 0) is not a gap: Elia's history lacks the measurement of 23:45 on many
  * days, when PV produces nothing anyway.
  */
object CacheGaps:

   /** What is missing in a cache file: `what` in the period of `minutes` starting at `at`; without `at`, the whole file
     * (it cannot be read)
     */
   final case class Gap(what: String, at: Option[DateTime], minutes: Int = 15)

   /** The caches a file is in: the real ones, or the scratch ones days are retrieved into */
   final case class Caches(elia: EliaCache, prices: PriceCache)

   /** A kind of cache file, with one file per day */
   trait Kind:
      def name: String

      /** Where the data is retrieved from, for the messages */
      def origin: String

      def file(caches: Caches, day: LocalDate): Try[Path]

      /** The gaps in the file of the day, which exists */
      def gaps(caches: Caches, day: LocalDate): Vector[Gap]

      /** Retrieves the days again into `into`, where the complete ones are cached; `from` has the files with gaps */
      def fetch(from: Caches, into: Caches, days: Vector[LocalDate]): Vector[(LocalDate, Try[Unit])]

   /** What retrieving a day with gaps again did */
   enum Outcome:
      case Filled
      case PartlyFilled(left: Vector[Gap])

      /** The cached file stays as it was, for this reason */
      case NotFilled(reason: String)

      /** Retrieving the day failed */
      case Failed(reason: String)

   /** The result of a run, per kind: the days in the cache, and the outcome for each day with gaps */
   final case class Result(kind: String, days: Int, outcomes: Vector[(LocalDate, Vector[Gap], Outcome)])

   /** Scans the cache files of the kinds, in the period if given, and retrieves the days with gaps again.
     *
     * @param scratch
     *   an empty directory on the file system of the cache, so that a file can be moved into the cache atomically
     * @param report
     *   receives a line per kind, per gap found and per outcome
     */
   def run(
       kinds: Vector[Kind],
       caches: Caches,
       scratch: Path,
       startDate: Option[LocalDate],
       endDate: Option[LocalDate],
       report: String => Unit): Vector[Result] =
      val into = Caches(EliaCache(Success(scratch)), PriceCache(Success(scratch)))
      kinds.map { kind =>
         val days = cachedDays(kind, caches).filter(day =>
            startDate.forall(!day.isBefore(_)) && endDate.forall(!day.isAfter(_)))
         val withGaps = days.map(day => (day, kind.gaps(caches, day))).filter(_._2.nonEmpty)
         report(s"${kind.name}: ${days.size} days in the cache, ${withGaps.size} with gaps")
         withGaps.foreach((day, gaps) => report(s"  Gap detected on $day: ${describe(gaps)}"))
         val fetched = if withGaps.isEmpty then Map.empty else kind.fetch(caches, into, withGaps.map(_._1)).toMap
         val outcomes = withGaps.map { (day, before) =>
            val outcome = fetched.getOrElse(day, Failure(IllegalStateException("not retrieved"))) match
               case Failure(reason) => Outcome.Failed(s"retrieving it from ${kind.origin} failed: ${message(reason)}")
               case Success(_)      => replaceIfBetter(kind, caches, into, day, before)
            report(s"  $day: ${describe(outcome, kind.origin)}")
            (day, before, outcome)
         }
         Result(kind.name, days.size, outcomes)
      }

   /** Moves the file retrieved again into the cache if it has fewer gaps than the cached one */
   private def replaceIfBetter(kind: Kind, caches: Caches, into: Caches, day: LocalDate, before: Vector[Gap]): Outcome =
      kind.file(into, day).toOption.filter(Files.isRegularFile(_)) match
         case None =>
            Outcome.NotFilled(s"the data retrieved again from ${kind.origin} is not complete yet, so it is not cached")
         case Some(fresh) =>
            val after = kind.gaps(into, day)
            val unreadable = (gaps: Vector[Gap]) => gaps.exists(_.at.isEmpty)
            val better = after.size < before.size || (unreadable(before) && !unreadable(after))
            if !better then
               Files.deleteIfExists(fresh)
               Outcome.NotFilled(s"${kind.origin} has no more data for it")
            else
               kind
                  .file(caches, day)
                  .map(target =>
                     Files
                        .move(fresh, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)) match
                  case Failure(reason) => Outcome.Failed(s"replacing the cached file failed: ${message(reason)}")
                  case Success(_)      => if after.isEmpty then Outcome.Filled else Outcome.PartlyFilled(after)

   /** The days with a file of the kind in the cache, in order */
   def cachedDays(kind: Kind, caches: Caches): Vector[LocalDate] =
      kind
         .file(caches, LocalDate(2000, 1, 1))
         .toOption
         .map(_.getParent)
         .filter(Files.isDirectory(_))
         .flatMap { dir =>
            Try {
               val stream = Files.list(dir)
               try
                  stream.iterator.asScala.toVector
                     .map(_.getFileName.toString)
                     .filter(_.endsWith(".json"))
                     .flatMap(name => Try(LocalDate.parse(name.stripSuffix(".json"))).toOption)
               finally stream.close()
            }.toOption
         }
         .getOrElse(Vector.empty)
         .sortBy(_.toDate)

   private val TimeFmt = DateTimeFormat.forPattern("HH:mm").withZone(EliaCache.BelgianTimeZone)

   /** On the days daylight saving time starts or ends, a time is ambiguous without its offset */
   private val TimeWithOffsetFmt = DateTimeFormat.forPattern("HH:mmZZ").withZone(EliaCache.BelgianTimeZone)

   /** E.g. "production at 12:00–13:00 (4 quarter hours); PV at 23:45–24:00 (1 quarter hour)" */
   def describe(gaps: Vector[Gap]): String =
      if gaps.exists(_.at.isEmpty) then "the file cannot be read"
      else
         gaps
            .groupBy(_.what)
            .toVector
            .sortBy((_, gs) => gs.flatMap(_.at).map(_.getMillis).min)
            .map { (what, gs) =>
               val minutes = gs.head.minutes
               val starts = gs.flatMap(_.at).sortBy(_.getMillis)
               // Runs of consecutive periods, as (first start, last start)
               val runs = starts.tail.foldLeft(Vector((starts.head, starts.head))) { case (acc, at) =>
                  val (first, last) = acc.last
                  if at.getMillis == last.plusMinutes(minutes).getMillis then acc.init :+ (first, at)
                  else acc :+ (at, at)
               }
               val shown =
                  runs.take(6).map { (first, last) =>
                     val dst = EliaCache.expectedSamples(first.withZone(EliaCache.BelgianTimeZone).toLocalDate) != 96
                     val fmt = if dst then TimeWithOffsetFmt else TimeFmt
                     s"${fmt.print(first)}–${endTime(last.plusMinutes(minutes), fmt)}"
                  }
               val more = if runs.size > 6 then ", …" else ""
               val unit = if minutes == 15 then "quarter hour" else s"period of $minutes minutes"
               s"$what at ${shown.mkString(", ")}$more (${starts.size} $unit${if starts.size == 1 then "" else "s"})"
            }
            .mkString("; ")

   /** The end of a period: midnight at the end of the day is 24:00 */
   private def endTime(at: DateTime, fmt: org.joda.time.format.DateTimeFormatter): String =
      val time = fmt.print(at)
      if time.startsWith("00:00") then "24:00" + time.drop(5) else time

   def describe(outcome: Outcome, origin: String): String = outcome match
      case Outcome.Filled             => s"gap filled: retrieved again from $origin, no gaps left"
      case Outcome.PartlyFilled(left) =>
         s"gap partly filled: retrieved again from $origin, still missing ${describe(left)}"
      case Outcome.NotFilled(reason) => s"gap not filled: $reason"
      case Outcome.Failed(reason)    => s"gap not filled: $reason"

   private def message(reason: Throwable): String = reason match
      case EliaData.DayFetchException(_, cause) => message(cause)
      case _                                    => Option(reason.getMessage).getOrElse(reason.toString)

   /** The start of each quarter hour of the day */
   private def quarterHours(day: LocalDate): Vector[DateTime] =
      val start = day.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
      Vector.tabulate(EliaCache.expectedSamples(day))(i => start.plusMinutes(15 * i))

   private def readJson(file: Try[Path]): Try[ujson.Value] =
      file.flatMap(path => Try(ujson.read(Files.readString(path))))

   /** The gaps found by `find` in the file, or a gap for the whole file when it cannot be read */
   private def gapsIn(file: Try[Path])(find: ujson.Value => Vector[Gap]): Vector[Gap] =
      readJson(file).flatMap(json => Try(find(json))).getOrElse(Vector(Gap("file", None)))

   /** The fields of production data without a value, if any */
   private def productionGap(production: Option[EliaProductionDataElements]): Option[String] =
      production match
         case None    => Some("production")
         case Some(p) =>
            val missing = EliaCache.encodeProduction(p).obj.collect { case (field, value) if value.isNull => field }
            Option.when(missing.nonEmpty)(s"production (${missing.mkString(", ")})")

   /** Retrieves the days, up to `parallelism` at the same time, and gives the result of each */
   private def perDay[A](days: Vector[LocalDate], parallelism: Int)(fetch: LocalDate => Try[A]) =
      EliaData.fetchDays(days, parallelism)(day => Success(Try(fetch(day)).flatten.map(_ => ()))).get

   /** Elia's PV and wind data, with production data if the day was cached with it */
   final class PVWind(region: String, parallelism: Int, today: LocalDate) extends Kind:
      val name = "PV, wind and production"
      val origin = "Elia"

      def file(caches: Caches, day: LocalDate): Try[Path] = caches.elia.file(day, region)

      def gaps(caches: Caches, day: LocalDate): Vector[Gap] = gapsIn(file(caches, day)) { json =>
         val withProduction = json("withProduction").bool
         val data = EliaCache.decode(json).map((ts, sample) => ts.getMillis -> sample)
         quarterHours(day).flatMap { at =>
            data.get(at.getMillis) match
               case None         => Vector(Gap("quarter hour", Some(at)))
               case Some(sample) =>
                  val pv = sample.eliaPVDataElement
                  Vector(
                    Option.when(pv.PVMeasured.isNaN && pv.PVMostRecentForecast != 0.0)("PV"),
                    Option.when(sample.eliaWindDataElement.windMeasured.isNaN)("wind"),
                    if withProduction then productionGap(sample.eliaProductionElementsO) else None).flatten
                     .map(Gap(_, Some(at)))
         }
      }

      def fetch(from: Caches, into: Caches, days: Vector[LocalDate]): Vector[(LocalDate, Try[Unit])] =
         perDay(days, parallelism) { day =>
            val withProduction = readJson(file(from, day)).flatMap(json => Try(json("withProduction").bool))
            EliaData.fetch(
              day.toDateTimeAtStartOfDay,
              region,
              addProductionData = withProduction.getOrElse(true),
              cache = into.elia,
              today = today)
         }

   /** Elia's production data of the days cached on their own (before its PV and wind data start) */
   final class Production(region: String, parallelism: Int) extends Kind:
      val name = "production"
      val origin = "Elia"

      def file(caches: Caches, day: LocalDate): Try[Path] = caches.elia.productionFile(day, region)

      def gaps(caches: Caches, day: LocalDate): Vector[Gap] = gapsIn(file(caches, day)) { json =>
         val data = EliaCache.decodeProductionData(json).map((ts, p) => ts.getMillis -> p)
         quarterHours(day).flatMap(at => productionGap(data.get(at.getMillis)).map(Gap(_, Some(at))))
      }

      def fetch(from: Caches, into: Caches, days: Vector[LocalDate]): Vector[(LocalDate, Try[Unit])] =
         perDay(days, parallelism)(day => EliaData.fetchProduction(day, region, cache = into.elia))

   /** Elia's cross-border flows: a value for every border that existed on the day */
   final class CrossBorderFlows(parallelism: Int, today: LocalDate) extends Kind:
      val name = "cross-border flows"
      val origin = "Elia"

      def file(caches: Caches, day: LocalDate): Try[Path] = caches.elia.crossBorderFile(day)

      def gaps(caches: Caches, day: LocalDate): Vector[Gap] = gapsIn(file(caches, day)) { json =>
         val data = EliaCache.decodeCrossBorder(json).map((ts, flows) => ts.getMillis -> flows)
         val borders = CrossBorder.Border.values.toVector.filter(_.existsOn(day))
         quarterHours(day).flatMap { at =>
            data.get(at.getMillis) match
               case None        => Vector(Gap("quarter hour", Some(at)))
               case Some(flows) =>
                  borders.filter(b => flows.get(b).forall(_.isNaN)).map(b => Gap(s"flow with ${b.label}", Some(at)))
         }
      }

      def fetch(from: Caches, into: Caches, days: Vector[LocalDate]): Vector[(LocalDate, Try[Unit])] =
         perDay(days, parallelism)(day => CrossBorder.fetch(day, cache = into.elia, today = today))

   /** ENTSO-E's day-ahead prices: a price for every period of the day. Without an API key, gaps are only reported. */
   final class Prices(apiKey: Option[String]) extends Kind:
      val name = "prices"
      val origin = "ENTSO-E"

      def file(caches: Caches, day: LocalDate): Try[Path] = caches.prices.file(day)

      def gaps(caches: Caches, day: LocalDate): Vector[Gap] = gapsIn(file(caches, day)) { json =>
         val prices = PriceCache.decode(day, json)
         val minutes = prices.resolutionMinutes
         val present = prices.prices.map(_._1.getMillis).toSet
         Vector
            .tabulate(DayAheadPrices.expectedPrices(day, minutes))(i =>
               DayAheadPrices.dayStart(day).plusMinutes(i * minutes).withZone(EliaCache.BelgianTimeZone))
            .filterNot(at => present(at.getMillis))
            .map(at => Gap("price", Some(at), minutes))
      }

      def fetch(from: Caches, into: Caches, days: Vector[LocalDate]): Vector[(LocalDate, Try[Unit])] =
         apiKey match
            case None =>
               days.map(_ -> Failure(IllegalStateException(s"no ENTSO-E API key (${DayAheadPrices.ApiKeyVariable})")))
            case Some(key) =>
               // One request per run of days of at most a month
               val groups = days.foldLeft(Vector.empty[Vector[LocalDate]]) { (acc, day) =>
                  acc.lastOption match
                     case Some(group) if day.isBefore(group.head.plusDays(EliaData.MaxPeriodDays)) =>
                        acc.init :+ (group :+ day)
                     case _ => acc :+ Vector(day)
               }
               groups.flatMap { group =>
                  DayAheadPrices.fetchPeriodPerDay(group.head, group.last, key, cache = into.prices) match
                     case Success(results) =>
                        results.filter((day, _) => group.contains(day)).map((day, r) => day -> r.map(_ => ()))
                     case Failure(reason) => group.map(_ -> Failure(reason))
               }
