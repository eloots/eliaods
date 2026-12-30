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

package services

import java.nio.file.Files
import javax.inject.{Inject, Singleton}

import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration.*
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}

import org.apache.pekko.actor.{ActorSystem, Cancellable}
import org.apache.pekko.pattern.retry
import org.joda.time.{DateTime, LocalDate, LocalTime}
import play.api.inject.ApplicationLifecycle
import play.api.{Configuration, Logging}

import org.eloots.eliaods.*
import org.eloots.eliaods.Snapshot.Retrieved

/** The data of the days that are still changing, retrieved at an interval and kept in memory: the web page is answered
  * from it, so the number of requests to Elia and ENTSO-E does not depend on the number of visitors. The trade-off is
  * that the page may not show the most recent data Elia has.
  *
  *   - PV and wind of today: the samples of the near-real-time data ([[NearRealTimeSampler]], every 15 minutes), if
  *     there are any; of yesterday (until it has every measurement): every `recent-interval`; forecasts (the days after
  *     today): every `forecast-interval`
  *   - production of yesterday (until it has every quarter hour) and today: every `production-interval`
  *   - cross-border flows of today: the samples of the near-real-time flows, if there are any; of the last days, until
  *     they are cached: every `cross-border-interval`
  *   - day-ahead prices of tomorrow: once a day from `prices.time-of-day`, retried with exponential backoff until they
  *     are published (and cached)
  *
  * A day that is not in memory yet (after the start of the server, or a new forecast day after midnight) is retrieved
  * when it is first asked for. Runs on the Elia and ENTSO-E thread pools.
  */
@Singleton
class LiveData @Inject() (
    system: ActorSystem,
    lifecycle: ApplicationLifecycle,
    eliaEc: EliaExecutionContext,
    entsoeEc: EntsoeExecutionContext,
    config: Configuration)
    extends Logging:

   private def duration(key: String): FiniteDuration = config.get[FiniteDuration](s"eliaods.live-data.$key")

   private val forecastDays = config.get[Int]("eliaods.forecast-days").max(0)
   private val offset = duration("offset")
   private val initialDelay = duration("initial-delay")
   private val retryFailureAfter = duration("retry-failure-after")
   private val pricesTime = LocalTime.parse(config.get[String]("eliaods.live-data.prices.time-of-day"))
   private val minBackoff = duration("prices.min-backoff")
   private val maxBackoff = duration("prices.max-backoff")
   private val randomFactor = config.get[Double]("eliaods.live-data.prices.random-factor")
   private val apiKey = config.getOptional[String]("eliaods.entsoe-api-key").map(_.trim).filter(_.nonEmpty)

   /** The region the web application reports */
   private val Region = "Belgium"
   private val cache = EliaCache.default

   private def today: LocalDate = LocalDate.now(EliaCache.BelgianTimeZone)

   private given ExecutionContext = eliaEc

   /** Logs a day retrieved because it was asked for, not by a run: it was not in memory yet */
   private def onRequest[A](name: String)(date: LocalDate, r: Retrieved[A]): Unit = r.data match
      case Success(_) => logger.info(s"Retrieved the $name of $date on request: it was not in memory yet")
      case Failure(e) => logger.warn(s"Retrieving the $name of $date on request failed: ${Sampling.describe(e)}")

   private val pvWind = Snapshot[EliaAgregateData](
     date => EliaData.fetch(date.toDateTimeAtStartOfDay, Region, addProductionData = false, cache = cache),
     retryFailureAfter.toMillis,
     onRequest = onRequest("PV and wind data"))
   private val production = Snapshot[EliaProductionData](
     date => EliaData.fetchProduction(date, Region, cache = cache),
     retryFailureAfter.toMillis,
     onRequest = onRequest("production data"))
   private val crossBorder = Snapshot[CrossBorder.Data](
     date => CrossBorder.fetch(date, cache = cache),
     retryFailureAfter.toMillis,
     onRequest = onRequest("cross-border flows"))

   /** Whether the day's PV and wind data come from memory */
   def coversPVWind(date: LocalDate): Boolean = Prefetch.pvWindDays(today, forecastDays).contains(date)
   def coversProduction(date: LocalDate): Boolean = Prefetch.productionDays(today).contains(date)
   def coversCrossBorder(date: LocalDate): Boolean = Prefetch.crossBorderDays(today).contains(date)

   /** The day's PV and wind data: today's from the samples, if any, other days as last retrieved */
   def pvWindDay(date: LocalDate): Future[Retrieved[EliaAgregateData]] =
      sampledToday(date, cache.sampledPVWindFile, cache.readSampledPVWind).fold(pvWind.get(date))(Future.successful)

   def productionDay(date: LocalDate): Future[Retrieved[EliaProductionData]] = production.get(date)

   /** The day's cross-border flows: today's from the samples, if any, other days as last retrieved */
   def crossBorderDay(date: LocalDate): Future[Retrieved[CrossBorder.Data]] =
      sampledToday(
        date,
        cache.sampledCrossBorderFile,
        day => cache.readSampledCrossBorder(day).map(CrossBorder.combine(day, _)).filter(_.nonEmpty))
         .fold(crossBorder.get(date))(Future.successful)

   /** Today's samples, if there are any, as retrieved when the file was last written */
   private def sampledToday[A](
       date: LocalDate,
       file: LocalDate => Try[java.nio.file.Path],
       read: LocalDate => Option[A]): Option[Retrieved[A]] =
      if date != today then None
      else
         for {
            path <- file(date).toOption
            modified <- Try(Files.getLastModifiedTime(path).toMillis).toOption
            data <- read(date)
         } yield Retrieved(Success(data), DateTime(modified))

   private def hasTodaySamples(file: LocalDate => Try[java.nio.file.Path]): Boolean =
      file(today).toOption.exists(Files.isRegularFile(_))

   /** A group of days retrieved at the same interval */
   private final case class Group[A](
       name: String,
       interval: FiniteDuration,
       snapshot: Snapshot[A],
       days: LocalDate => Vector[LocalDate],
       window: LocalDate => Vector[LocalDate])

   private val groups: Vector[Group[?]] = Vector(
     Group(
       "recent PV and wind data",
       duration("recent-interval"),
       pvWind,
       today =>
          Vector(today.minusDays(1)).filterNot(day =>
             pvWind.peek(day).exists(_.data.toOption.exists(PVWindSamples.hasAllMeasurements(day, _)))) ++
             Option.unless(hasTodaySamples(cache.sampledPVWindFile))(today),
       Prefetch.pvWindDays(_, forecastDays)),
     Group(
       "PV and wind forecasts",
       duration("forecast-interval"),
       pvWind,
       today => EliaData.days(today.plusDays(1), today.plusDays(forecastDays)).filter(_ => forecastDays > 0),
       Prefetch.pvWindDays(_, forecastDays)),
     Group(
       "production data",
       duration("production-interval"),
       production,
       today =>
          Vector(today.minusDays(1)).filterNot(day =>
             production.peek(day).exists(_.data.toOption.exists(_.size == EliaCache.expectedSamples(day)))) :+ today,
       Prefetch.productionDays),
     Group(
       "cross-border flows",
       duration("cross-border-interval"),
       crossBorder,
       today =>
          Prefetch.crossBorderDays(today).filter(_.isBefore(today)) ++
             Option.unless(hasTodaySamples(cache.sampledCrossBorderFile))(today),
       Prefetch.crossBorderDays))

   @volatile private var scheduled = Map.empty[String, Cancellable]
   @volatile private var stopped = false

   /** The groups that have not completed their first run since the start, and when the server started */
   private var firstRunPending = groups.map(_.name).toSet
   private val started = System.nanoTime()
   private def since(start: Long): String = f"${(System.nanoTime() - start) / 1e9}%.1f s"

   logger.info(
     "Prefetching started: the days that are still changing are retrieved at an interval: " +
        groups.map(g => s"${g.name} every ${g.interval}").mkString(", ") +
        apiKey.fold(" (no ENTSO-E API key: without prices)")(_ =>
           s", tomorrow's day-ahead prices from ${pricesTime.toString("HH:mm")}"))
   groups.foreach(group => schedule(group.name, initialDelay)(run(group)))
   if apiKey.isDefined then schedule("prices", initialDelay)(runPrices(atStart = true))

   lifecycle.addStopHook { () =>
      stopped = true
      scheduled.values.foreach(_.cancel())
      Future.unit
   }

   /** Runs `task` after `delay`; the task schedules its next run itself when it ends */
   private def schedule(name: String, delay: FiniteDuration)(task: => Future[Unit]): Unit =
      if !stopped then
         scheduled = scheduled.updated(
           name,
           system.scheduler.scheduleOnce(delay) {
              try task
              catch case NonFatal(e) => logger.error(s"Retrieving the $name failed", e)
           }(using eliaEc))

   /** One run of a group: its days one after another; then the next run, at the next multiple of the interval */
   private def run[A](group: Group[A]): Future[Unit] =
      val start = System.nanoTime()
      val day = today
      group.snapshot.retain(group.window(day).toSet)
      // A day retrieved shortly before, on request (e.g. just after the start), is not retrieved again. Checked when
      // the day's turn comes: the request may end while the run retrieves the days before it.
      def justRetrieved(date: LocalDate): Boolean =
         val recent = DateTime.now.minus(group.interval.toMillis / 2)
         group.snapshot.peek(date).exists(r => r.data.isSuccess && r.at.isAfter(recent))

      /** The days retrieved, and those of them that failed */
      final case class Outcome(retrieved: Vector[LocalDate], failed: Vector[LocalDate])
      val days = group.days(day)
      days
         .foldLeft(Future.successful(Outcome(Vector.empty, Vector.empty))) { (previous, date) =>
            previous.flatMap { outcome =>
               if justRetrieved(date) then Future.successful(outcome)
               else
                  group.snapshot.refresh(date).map {
                     case Success(_) => outcome.copy(retrieved = outcome.retrieved :+ date)
                     case Failure(e) =>
                        logger.warn(s"Retrieving the ${group.name} of $date failed: ${Sampling.describe(e)}")
                        Outcome(outcome.retrieved :+ date, outcome.failed :+ date)
                  }
            }
         }
         .recover { case NonFatal(e) =>
            logger.error(s"Retrieving the ${group.name} failed", e)
            Outcome(days, days)
         }
         .map { case Outcome(retrieved, failed) =>
            if retrieved.isEmpty then
               logger.info(
                 s"Prefetched the ${group.name}: nothing to retrieve (from the samples, complete, or just retrieved)")
            else
               logger.info(
                 s"Prefetched the ${group.name} of ${retrieved.mkString(", ")} in ${since(start)}" +
                    (if failed.isEmpty then "" else s"; failed: ${failed.mkString(", ")}"))
            firstRunDone(group.name)
            val delay =
               Prefetch.nextAlignedDelayMillis(DateTime.now, group.interval.toMillis, offset.toMillis).millis
            schedule(group.name, delay)(run(group))
         }

   /** Logs when every group has completed its first run since the start of the server */
   private def firstRunDone(name: String): Unit =
      val allDone = synchronized {
         val wasPending = firstRunPending.nonEmpty
         firstRunPending -= name
         wasPending && firstRunPending.isEmpty
      }
      if allDone then
         logger.info(
           s"First prefetch since the start completed in ${since(started)}: " +
              Vector("PV and wind data" -> pvWind, "production data" -> production, "cross-border flows" -> crossBorder)
                 .map((name, snapshot) => s"$name of ${snapshot.days.size} days in memory")
                 .mkString(", ") +
              apiKey.fold("")(_ => " (tomorrow's day-ahead prices follow their own schedule)"))

   /** Tomorrow's day-ahead prices (and today's, if they are not cached): tried again with Pekko's exponential backoff
     * until they are published, or the day ends. The pauses are 2, 4, 8, ... times `minBackoff`, up to `maxBackoff`,
     * each made longer by up to `randomFactor`. At the start of the server, only after `prices.time-of-day`.
     */
   private def runPrices(atStart: Boolean): Future[Unit] =
      val day = today
      val tomorrow = day.plusDays(1)
      val due = !atStart || Prepopulate.nextRunDelayMillis(DateTime.now, pricesTime) > millisUntilEndOf(day)
      val done =
         if !due then
            logger.info(s"Day-ahead prices of $tomorrow: will be retrieved from ${pricesTime.toString("HH:mm")}")
            Future.unit
         else if PriceCache.default.read(tomorrow).isDefined then
            logger.info(s"Day-ahead prices of $tomorrow: cached already")
            Future.unit
         else
            val endOfDay = tomorrow.toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
            val attempts = Prefetch.attemptsUntil(DateTime.now, endOfDay, minBackoff.toMillis)
            logger.info(s"Prefetching the day-ahead prices of $tomorrow")
            retry(() => attemptPrices(day, tomorrow), attempts, minBackoff, maxBackoff, randomFactor)(using
              entsoeEc,
              system.scheduler)
               .map(published =>
                  if published then logger.info(s"Day-ahead prices of $tomorrow retrieved")
                  else logger.warn(s"Day-ahead prices of $tomorrow not published by the end of $day"))(using entsoeEc)
               .recover { case NonFatal(e) =>
                  logger.warn(s"Retrieving the day-ahead prices of $tomorrow failed: ${Sampling.describe(e)}")
               }(using entsoeEc)
      done.map(_ =>
         schedule("prices", Prepopulate.nextRunDelayMillis(DateTime.now, pricesTime).millis)(
           runPrices(atStart = false)))

   private def millisUntilEndOf(day: LocalDate): Long =
      day.plusDays(1).toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone).getMillis - DateTime.now.getMillis

   /** One attempt: true once tomorrow's prices are cached, false when the day has ended (no more attempts); fails, to
     * be tried again, while they are not published
     */
   private def attemptPrices(day: LocalDate, tomorrow: LocalDate): Future[Boolean] =
      Future {
         if today != day then false
         else
            DayAheadPrices.fetchPeriodPerDay(day, tomorrow, apiKey.get).get.toMap.get(tomorrow) match
               case Some(Success(prices)) if prices.isComplete => true
               case Some(Success(_)) => throw DayAheadPrices.PricesNotPublishedException(tomorrow)
               case Some(Failure(e)) => throw e
               case None             => throw DayAheadPrices.PricesNotPublishedException(tomorrow)
      }(using entsoeEc).andThen { case Failure(e) =>
         logger.info(s"Day-ahead prices of $tomorrow not retrieved yet: ${Sampling.describe(e)}")
      }(using entsoeEc)
