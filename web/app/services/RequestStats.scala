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

import scala.collection.mutable
import scala.concurrent.duration.*

/** The requests to the server, as they start and finish: their rate and how busy they keep the server, over the last
  * `window`, and statistics per period (see [[RequestStats.Period]]).
  *
  * Busyness is the average number of requests in progress over the window: by Little's law, the rate times the average
  * response time. It is computed from the time integral of the number of requests in progress, which only changes when
  * a request starts or finishes, so each call takes constant (amortized) time.
  *
  * `now` gives the time in nanoseconds (`System.nanoTime`; a fake clock in the tests). Thread-safe.
  */
final class RequestStats(window: FiniteDuration, now: () => Long = () => System.nanoTime):
   import RequestStats.*

   private val windowNanos = window.toNanos

   /** After an event at `at`: the integral of the requests in progress since the start (request-nanoseconds), the
     * requests in progress, and the requests started since the start
     */
   private final case class Sample(at: Long, busy: Double, inProgress: Int, started: Long)

   private var last = Sample(now(), 0, 0, 0)
   // The samples of the window, and the last one before it
   private val samples = mutable.ArrayDeque(last)

   private var period = PeriodAccumulator(last.at, 0)

   /** A request starts: returns the token to pass to [[finished]] */
   def started(): Long = synchronized {
      val t = now()
      record(t, +1, 1)
      period.started(last.inProgress)
      update(t)
      t
   }

   /** The request started at `token` finished */
   def finished(token: Long): Unit = synchronized {
      val t = now()
      record(t, -1, 0)
      period.finished(t - token)
      update(t)
   }

   /** The rate and busyness over the window, now (also counted for the peaks of the period: call it at an interval to
     * catch the peaks between requests)
     */
   def load(): Load = synchronized {
      val l = loadAt(now())
      period.peak(l)
      l
   }

   /** The statistics since the last call (or the start), and start a new period */
   def takePeriod(): Period = synchronized {
      val t = now()
      update(t)
      val p = period.result(t)
      // The requests still in progress count for the next period too
      period = PeriodAccumulator(t, last.inProgress)
      p
   }

   private def record(t: Long, delta: Int, starts: Int): Unit =
      val busy = last.busy + last.inProgress.toDouble * (t - last.at)
      last = Sample(t, busy, math.max(0, last.inProgress + delta), last.started + starts)
      samples.append(last)

   /** The peaks of the period, after an event */
   private def update(t: Long): Unit =
      period.peak(loadAt(t))

   private def loadAt(t: Long): Load =
      val boundary = t - windowNanos
      while samples.size >= 2 && samples(1).at <= boundary do samples.removeHead(): Unit
      val first = samples.head
      // The number in progress is constant between samples: the integral at the boundary follows from the sample
      // before it
      val (busyBefore, startedBefore) =
         if first.at <= boundary then (first.busy + first.inProgress.toDouble * (boundary - first.at), first.started)
         else (0.0, 0L)
      val busyNow = last.busy + last.inProgress.toDouble * (t - last.at)
      val seconds = windowNanos / 1e9
      Load((last.started - startedBefore) / seconds, (busyNow - busyBefore) / windowNanos, last.inProgress)

object RequestStats:

   /** Over the window: requests started per second, the average number in progress, and the number in progress now */
   final case class Load(rate: Double, busyness: Double, inProgress: Int)

   /** The requests of a period: started and finished, the response times of those that finished (average and longest),
     * the most in progress at once, and the highest rate and busyness over the window
     */
   final case class Period(
       length: FiniteDuration,
       started: Long,
       finished: Long,
       averageResponse: Option[FiniteDuration],
       longestResponse: Option[FiniteDuration],
       mostInProgress: Int,
       peakRate: Double,
       peakBusyness: Double):
      /** The average number in progress over the period: the time spent in the requests that finished in it */
      def averageBusyness: Double =
         averageResponse.fold(0.0)(a => finished * a.toNanos.toDouble / math.max(1L, length.toNanos))

   private final class PeriodAccumulator(start: Long, inProgressAtStart: Int):
      private var startedCount = 0L
      private var finishedCount = 0L
      private var totalNanos = 0L
      private var longestNanos = 0L
      private var mostInProgress = inProgressAtStart
      private var peakRate = 0.0
      private var peakBusyness = 0.0

      def started(inProgress: Int): Unit =
         startedCount += 1
         mostInProgress = math.max(mostInProgress, inProgress)

      def finished(nanos: Long): Unit =
         finishedCount += 1
         totalNanos += nanos
         longestNanos = math.max(longestNanos, nanos)

      def peak(load: Load): Unit =
         peakRate = math.max(peakRate, load.rate)
         peakBusyness = math.max(peakBusyness, load.busyness)

      def result(t: Long): Period =
         Period(
           (t - start).nanos,
           startedCount,
           finishedCount,
           Option.when(finishedCount > 0)((totalNanos / finishedCount).nanos),
           Option.when(finishedCount > 0)(longestNanos.nanos),
           mostInProgress,
           peakRate,
           peakBusyness)
