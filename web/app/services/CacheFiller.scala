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

import javax.inject.{Inject, Singleton}

import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.control.NonFatal

import org.apache.pekko.actor.{ActorSystem, Cancellable}
import org.joda.time.{DateTime, LocalDate, LocalTime}
import play.api.{Configuration, Logging}
import play.api.inject.ApplicationLifecycle

import org.eloots.eliaods.{EliaCache, Prepopulate}

/** Fills the cache once a day with the data of the recent days, so that it is there before anyone asks for it: Elia's
  * PV, wind and production data, the cross-border flows, and the day-ahead prices when there is an API key. Does what
  * the command line tool's `-pp` does, for the last days only (see `Prepopulate.recentPeriod`); days that are cached
  * already are skipped. Runs on the Elia thread pool, at a time of day, and once shortly after the application starts.
  */
@Singleton
class CacheFiller @Inject() (
    system: ActorSystem,
    lifecycle: ApplicationLifecycle,
    eliaEc: EliaExecutionContext,
    config: Configuration)
    extends Logging:

   private val enabled = config.get[Boolean]("eliaods.cache-filling.enabled")
   private val days = config.get[Int]("eliaods.cache-filling.days").max(1)
   private val timeOfDay = LocalTime.parse(config.get[String]("eliaods.cache-filling.time-of-day"))
   private val initialDelay = Option.when(config.get[Boolean]("eliaods.cache-filling.run-at-start"))(
     config.get[FiniteDuration]("eliaods.cache-filling.initial-delay"))
   private val parallelism = config.get[Int]("eliaods.cache-filling.parallelism").max(1)
   private val pacing = config.get[FiniteDuration]("eliaods.cache-filling.pacing-interval")
   private val apiKey = config.getOptional[String]("eliaods.entsoe-api-key").map(_.trim).filter(_.nonEmpty)

   /** The region the web application reports */
   private val Region = "Belgium"

   @volatile private var next: Option[Cancellable] = None
   @volatile private var stopped = false

   if enabled then
      logger.info(
        s"Filling the cache with the data of $days days, up to 2 days ago, every day at ${timeOfDay.toString("HH:mm")}" +
           initialDelay.fold("")(delay => s", and $delay after the start") +
           (if apiKey.isEmpty then " (no ENTSO-E API key: without prices)" else ""))
      schedule(initialDelay.getOrElse(nextRunDelay))

   lifecycle.addStopHook { () =>
      stopped = true
      next.foreach(_.cancel())
      Future.unit
   }

   private def nextRunDelay: FiniteDuration = Prepopulate.nextRunDelayMillis(DateTime.now, timeOfDay).millis

   private def schedule(delay: FiniteDuration): Unit =
      if !stopped then
         next = Some(system.scheduler.scheduleOnce(delay) {
            run()
            schedule(nextRunDelay)
         }(using eliaEc))

   /** One run. An exception would end the schedule: none escapes. */
   private def run(): Unit =
      val started = System.nanoTime()
      def took = f"${(System.nanoTime() - started) / 1e9}%.1f s"
      try
         val today = LocalDate.now(EliaCache.BelgianTimeZone)
         val (startDate, endDate) = Prepopulate.recentPeriod(today, days)
         val sources = Prepopulate.recentSources(Region, parallelism, today, apiKey)
         logger.info(s"Cache filling started: $startDate – $endDate")
         val problems = Prepopulate.run(
           startDate,
           endDate,
           sources,
           pause = () => if !stopped then Thread.sleep(pacing.toMillis),
           report = line => logger.info(s"Cache filling $line"))
         if problems.isEmpty then logger.info(s"Cache filled in $took: every day from $startDate to $endDate is cached")
         else
            // Usually days whose data Elia has not completed yet: the next run retries them
            logger.info(
              s"Cache filled in $took, but ${problems.size} day(s) are not cached yet; the next run retries them")
            problems.foreach(p => logger.debug(s"Not cached: ${p.day} ${p.source}: ${p.reason}"))
      catch case NonFatal(e) => logger.error(s"Filling the cache failed after $took", e)
