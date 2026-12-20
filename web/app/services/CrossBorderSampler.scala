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
import scala.util.{Failure, Success}

import org.apache.pekko.actor.{ActorSystem, Cancellable}
import org.joda.time.DateTime
import play.api.inject.{ApplicationLifecycle, SimpleModule, bind}
import play.api.{Configuration, Logging}

import org.eloots.eliaods.CrossBorder

/** Samples Elia's near-real-time cross-border flows at an interval, so they can complement the validated flows once the
  * day has ended, until those are complete (see [[CrossBorder.sample]]). Samples more often just after midnight, when
  * the last quarter hours of the day arrive (see [[CrossBorder.nextSampleDelayMillis]]). Runs on the Elia thread pool;
  * the next run is scheduled when a run ends.
  */
@Singleton
class CrossBorderSampler @Inject() (
    system: ActorSystem,
    lifecycle: ApplicationLifecycle,
    eliaEc: EliaExecutionContext,
    config: Configuration)
    extends Logging:

   private val enabled = config.get[Boolean]("eliaods.cross-border-sampling.enabled")
   private val interval = config.get[FiniteDuration]("eliaods.cross-border-sampling.interval")
   private val midnightInterval = config.get[FiniteDuration]("eliaods.cross-border-sampling.midnight-interval")
   private val initialDelay = config.get[FiniteDuration]("eliaods.cross-border-sampling.initial-delay")

   @volatile private var next: Option[Cancellable] = None
   @volatile private var stopped = false

   if enabled then
      logger.info(
        s"Sampling Elia's near-real-time cross-border flows every $interval, after midnight every $midnightInterval")
      schedule(initialDelay)

   lifecycle.addStopHook { () =>
      stopped = true
      next.foreach(_.cancel())
      Future.unit
   }

   private def schedule(delay: FiniteDuration): Unit =
      if !stopped then
         next = Some(system.scheduler.scheduleOnce(delay) {
            run()
            val millis = CrossBorder.nextSampleDelayMillis(DateTime.now, interval.toMillis, midnightInterval.toMillis)
            schedule(millis.millis)
         }(using eliaEc))

   /** One run. An exception would end the schedule: none escapes. */
   private def run(): Unit =
      try
         CrossBorder.sample().foreach {
            case (date, Success(CrossBorder.Sampling.Sampled(n))) =>
               logger.debug(s"Cross-border flows of $date sampled: $n quarter hours")
            case (date, Success(CrossBorder.Sampling.NothingNew)) =>
               logger.debug(s"Elia has no near-real-time cross-border flows for $date (now)")
            case (date, Success(CrossBorder.Sampling.Discarded)) =>
               logger.info(s"Sampled cross-border flows of $date discarded: the validated flows are complete")
            case (date, Success(CrossBorder.Sampling.Kept)) =>
               logger.debug(s"Sampled cross-border flows of $date kept: the validated flows are not complete yet")
            case (date, Failure(e)) =>
               logger.warn(s"Sampling the cross-border flows of $date failed: ${e.getMessage}")
         }
      catch case NonFatal(e) => logger.error("Sampling the cross-border flows failed", e)

/** Starts the background tasks with the application (enabled in application.conf) */
class TasksModule extends SimpleModule(bind[CrossBorderSampler].toSelf.eagerly())
