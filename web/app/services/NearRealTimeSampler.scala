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
import scala.util.{Failure, Success, Try}

import org.apache.pekko.actor.{ActorSystem, Cancellable}
import org.joda.time.{DateTime, LocalDate}
import play.api.inject.{ApplicationLifecycle, SimpleModule, bind}
import play.api.{Configuration, Logging}

import org.eloots.eliaods.{CrossBorder, PVWindSamples, Sampling}

/** Samples Elia's near-real-time data at an interval, so it can complement Elia's other datasets once the day has
  * ended, until those are complete: the cross-border flows (see `CrossBorder.sample`) and PV and wind (see
  * `PVWindSamples.sample`). Samples more often just after midnight, when the last quarter hours of the day arrive (see
  * `Sampling.nextSampleDelayMillis`). Runs on the Elia thread pool; the next run is scheduled when a run ends.
  */
@Singleton
class NearRealTimeSampler @Inject() (
    system: ActorSystem,
    lifecycle: ApplicationLifecycle,
    eliaEc: EliaExecutionContext,
    config: Configuration)
    extends Logging:

   /** A source to sample: its name in the log, and one run */
   private final case class Source(name: String, sample: () => Vector[(LocalDate, Try[Sampling])])

   private val sources = Vector(
     Option.when(config.get[Boolean]("eliaods.sampling.cross-border"))(
       Source("cross-border flows", () => CrossBorder.sample())),
     Option.when(config.get[Boolean]("eliaods.sampling.pv-wind"))(
       Source("PV and wind data", () => PVWindSamples.sample()))).flatten
   private val interval = config.get[FiniteDuration]("eliaods.sampling.interval")
   private val midnightInterval = config.get[FiniteDuration]("eliaods.sampling.midnight-interval")
   private val initialDelay = config.get[FiniteDuration]("eliaods.sampling.initial-delay")

   @volatile private var next: Option[Cancellable] = None
   @volatile private var stopped = false

   if sources.nonEmpty then
      logger.info(
        s"Sampling Elia's near-real-time ${sources.map(_.name).mkString(" and ")} every $interval, " +
           s"after midnight every $midnightInterval")
      schedule(initialDelay)

   lifecycle.addStopHook { () =>
      stopped = true
      next.foreach(_.cancel())
      Future.unit
   }

   private def schedule(delay: FiniteDuration): Unit =
      if !stopped then
         next = Some(system.scheduler.scheduleOnce(delay) {
            sources.foreach(run)
            val millis = Sampling.nextSampleDelayMillis(DateTime.now, interval.toMillis, midnightInterval.toMillis)
            schedule(millis.millis)
         }(using eliaEc))

   /** One run for one source. An exception would end the schedule: none escapes. */
   private def run(source: Source): Unit =
      try
         source.sample().foreach {
            case (date, Success(Sampling.Sampled(n))) =>
               logger.debug(s"${source.name.capitalize} of $date sampled: $n quarter hours")
            case (date, Success(Sampling.NothingNew)) =>
               logger.debug(s"Elia has no near-real-time ${source.name} for $date (now)")
            case (date, Success(Sampling.Discarded)) =>
               logger.info(s"Sampled ${source.name} of $date discarded: Elia's data is complete")
            case (date, Success(Sampling.Kept)) =>
               logger.debug(s"Sampled ${source.name} of $date kept: Elia's data is not complete yet")
            case (date, Failure(e)) =>
               logger.warn(s"Sampling the ${source.name} of $date failed: ${Sampling.describe(e)}")
         }
      catch case NonFatal(e) => logger.error(s"Sampling the ${source.name} failed", e)

/** Starts the background tasks with the application (enabled in application.conf) */
class TasksModule
    extends SimpleModule(
      bind[NearRealTimeSampler].toSelf.eagerly(),
      bind[LiveData].toSelf.eagerly(),
      bind[CacheFiller].toSelf.eagerly(),
      bind[LedIndicator].toSelf.eagerly(),
      bind[RequestMonitor].toSelf.eagerly(),
      bind[RequestLed].toSelf.eagerly())
