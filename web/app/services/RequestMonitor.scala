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

import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.{Inject, Singleton}

import scala.concurrent.Future
import scala.concurrent.duration.*
import scala.util.control.NonFatal

import org.apache.pekko.actor.{ActorSystem, Cancellable}
import play.api.inject.ApplicationLifecycle
import play.api.{Configuration, Logging}

/** Measures the requests to the JSON API (`filters.RequestFilter` reports them): their rate and how busy they keep the
  * server ([[RequestStats]]), for the request LED ([[RequestLed]]) and for the statistics it logs per interval, to
  * choose the request LED's thresholds.
  */
@Singleton
class RequestMonitor @Inject() (system: ActorSystem, lifecycle: ApplicationLifecycle, config: Configuration)
    extends Logging:

   private val c = config.get[Configuration]("eliaods.requests")

   /** The number of requests the server handles at once: busyness 1.0 is the server fully busy */
   val capacity: Int = math.max(1, c.get[Int]("capacity"))
   val window: FiniteDuration = c.get[FiniteDuration]("window")

   private val stats = RequestStats(window)
   private val listeners = CopyOnWriteArrayList[() => Unit]()

   /** `f` is called when a request starts, on the request's thread: it must return at once */
   def onRequest(f: () => Unit): Unit = listeners.add(f): Unit

   /** A request starts: returns the token to pass to [[finished]] */
   def started(): Long =
      val token = stats.started()
      listeners.forEach { f =>
         try f()
         catch case NonFatal(_) => ()
      }
      token

   def finished(token: Long): Unit = stats.finished(token)

   /** The rate and busyness over the window */
   def load(): RequestStats.Load = stats.load()

   private val tasks: Seq[Cancellable] =
      if !c.get[Boolean]("statistics.enabled") then Seq.empty
      else
         val interval = c.get[FiniteDuration]("statistics.interval")
         given scala.concurrent.ExecutionContext = system.dispatcher
         logger.info(
           s"Request statistics: the requests to the JSON API are logged every $interval when there are any, " +
              s"with their busyness as a share of a capacity of $capacity requests at once")
         Seq(
           // The peaks between requests, e.g. while a few long requests run
           system.scheduler.scheduleAtFixedRate(1.second, 1.second)(() => stats.load(): Unit),
           system.scheduler.scheduleAtFixedRate(interval, interval) { () =>
              try
                 val p = stats.takePeriod()
                 if p.started > 0 || p.finished > 0 then logger.info(RequestMonitor.describe(p, capacity, window))
              catch case NonFatal(e) => logger.warn(s"Request statistics failed: ${LedIndicator.describe(e)}")
           })

   lifecycle.addStopHook { () =>
      tasks.foreach(_.cancel())
      Future.unit
   }

object RequestMonitor:

   /** The log line of a period */
   def describe(p: RequestStats.Period, capacity: Int, window: FiniteDuration): String =
      def share(busyness: Double) = f"$busyness%.2f (${100 * busyness / capacity}%.0f%%)"
      val responses = p.averageResponse.zip(p.longestResponse).fold("") { (average, longest) =>
         s"; response time average ${duration(average)}, longest ${duration(longest)}"
      }
      s"Requests to the JSON API in the last ${duration(p.length)}: ${p.started} started, ${p.finished} finished" +
      responses +
      s"; at most ${p.mostInProgress} in progress; over $window at most " +
      f"${p.peakRate}%.1f requests/s and busyness ${share(p.peakBusyness)}; " +
      s"average busyness ${share(p.averageBusyness)} of capacity $capacity"

   /** 14 ms, 1.9 s or 1.0 min */
   def duration(d: FiniteDuration): String =
      val ms = d.toNanos / 1e6
      if ms < 1000 then f"$ms%.0f ms"
      else if ms < 60000 then f"${ms / 1000}%.1f s"
      else f"${ms / 60000}%.1f min"
