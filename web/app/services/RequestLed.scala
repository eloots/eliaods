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

import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import javax.inject.{Inject, Singleton}

import scala.concurrent.duration.*
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.util.control.NonFatal

import ledclient.{LedServer, LedState, Result}
import play.api.inject.ApplicationLifecycle
import play.api.{Configuration, Logging}
import ws2812.Color

/** Shows the requests to the JSON API on an LED of the LED strip (the LED server of [[LedIndicator]]). At a low rate,
  * each request flashes the LED green; at a higher rate, or when the requests keep the server busy, the LED shows a
  * steady colour by how busy the server is: green, orange or red (see [[RequestLed.next]]). The requests are measured
  * by the [[RequestMonitor]].
  *
  * The LED is updated from a virtual thread of its own: a request only puts a flash in a queue of one (flashes that
  * come while one is sent become one), and in steady mode the LED server gets a request only when the colour changes.
  * Off unless `eliaods.led-indicator.requests.enabled`; like the status LED, it never affects the web app.
  */
@Singleton
class RequestLed @Inject() (lifecycle: ApplicationLifecycle, config: Configuration, monitor: RequestMonitor)
    extends Logging:

   private val log = LedIndicator.Log(logger.info(_), logger.warn(_))

   private[services] val driver: Option[RequestLed.Driver] =
      try
         RequestLed.settings(config, monitor.capacity) match
            case None =>
               logger.info("Request LED off (eliaods.led-indicator.requests.enabled, ELIAODS_LED_REQUESTS_ENABLED)")
               None
            case Some(Left(reason)) =>
               logger.warn(s"Request LED not started: $reason")
               None
            case Some(Right(settings)) =>
               val client = LedServer.connect(settings.serverUrl, Some(settings.apiKey))
               val d = RequestLed.Driver(client, settings, () => monitor.load(), log, monitor.window)
               monitor.onRequest(() => d.requested())
               log.info(RequestLed.describe(settings, monitor.window))
               Some(d)
      catch
         case NonFatal(e) =>
            logger.warn(s"Request LED not started: ${LedIndicator.describe(e)}")
            None

   lifecycle.addStopHook { () =>
      driver.fold(Future.unit)(d => Future(blocking(d.stop()))(using ExecutionContext.global))
   }

object RequestLed:

   enum Level:
      case Green, Orange, Red

   /** What the LED shows: a flash per request, or a steady colour */
   enum Indication:
      case Flashing
      case Steady(level: Level)

   /** When the LED shows what: see [[next]] */
   final case class Thresholds(
       flashMaxRate: Double,
       capacity: Int,
       orangeFrom: Double,
       redFrom: Double,
       hysteresis: Double)

   /** The settings of `eliaods.led-indicator.requests`, with the LED server's of `eliaods.led-indicator` */
   final case class Settings(
       serverUrl: String,
       apiKey: String,
       led: String,
       flash: FiniteDuration,
       checkInterval: FiniteDuration,
       thresholds: Thresholds):
      def ledRef: Int | String = led.toIntOption.getOrElse(led)
      override def toString: String =
         s"Settings($serverUrl, <api key>, $led, $flash, $checkInterval, $thresholds)"

   /** None when the request LED is off; Left with the reason when it is on but cannot start */
   def settings(config: Configuration, capacity: Int): Option[Either[String, Settings]] =
      val led = config.get[Configuration]("eliaods.led-indicator")
      val c = led.get[Configuration]("requests")
      Option.when(c.get[Boolean]("enabled")) {
         val t = Thresholds(
           c.get[Double]("flash-max-rate"),
           capacity,
           c.get[Double]("orange-from"),
           c.get[Double]("red-from"),
           c.get[Double]("hysteresis"))
         val flash = c.get[FiniteDuration]("flash")
         led.getOptional[String]("api-key").filter(_.nonEmpty) match
            case None                           => Left("no API key: set ELIAODS_LED_API_KEY")
            case Some(_) if t.flashMaxRate <= 0 => Left("flash-max-rate must be more than 0")
            case Some(_) if !(0 < t.orangeFrom && t.orangeFrom < t.redFrom) =>
               Left("orange-from must be more than 0 and less than red-from")
            case Some(_) if !(0 <= t.hysteresis && t.hysteresis < 1) =>
               Left("hysteresis must be at least 0 and less than 1")
            case Some(_) if flash < 1.milli => Left("flash must be at least 1 ms")
            case Some(key)                  =>
               Right(
                 Settings(
                   led.get[String]("server-url"),
                   key,
                   c.get[String]("led"),
                   flash,
                   c.get[FiniteDuration]("check-interval"),
                   t))
      }

   /** The level of a busyness (requests in progress, on average) as a share of the capacity: orange from `orangeFrom`,
     * red from `redFrom`. A level shown already holds down to its threshold less `hysteresis` (0.2: 20% lower), so the
     * LED does not flicker around a threshold.
     */
   def level(busyness: Double, shown: Option[Level], t: Thresholds): Level =
      val share = busyness / t.capacity
      val down = 1 - t.hysteresis
      def holds(level: Level, from: Double) =
         share >= from || shown.exists(_.ordinal >= level.ordinal) && share >= from * down
      if holds(Level.Red, t.redFrom) then Level.Red
      else if holds(Level.Orange, t.orangeFrom) then Level.Orange
      else Level.Green

   /** What the LED shows next. It flashes per request while the rate stays below `flashMaxRate` and the server is not
     * busy (green); it shows the level steadily from that rate, or when the server is busy. Back to flashing below the
     * rate less `hysteresis`, once green.
     */
   def next(current: Indication, load: RequestStats.Load, t: Thresholds): Indication =
      current match
         case Indication.Flashing =>
            val l = level(load.busyness, None, t)
            if load.rate >= t.flashMaxRate || l != Level.Green then Indication.Steady(l) else Indication.Flashing
         case Indication.Steady(shown) =>
            val l = level(load.busyness, Some(shown), t)
            if load.rate < t.flashMaxRate * (1 - t.hysteresis) && l == Level.Green then Indication.Flashing
            else Indication.Steady(l)

   def color(level: Level): Color = level match
      case Level.Green  => Color.Green
      case Level.Orange => Color.Orange
      case Level.Red    => Color.Red

   /** The start's log line */
   def describe(settings: Settings, window: FiniteDuration): String =
      val t = settings.thresholds
      def pct(d: Double) = f"${d * 100}%.0f%%"
      s"Request LED: LED ${settings.led} of ${settings.serverUrl} flashes per request to the JSON API below " +
      f"${t.flashMaxRate}%.1f requests/s; above, or when the server is busy, it is steady green, orange from " +
      s"busyness ${pct(t.orangeFrom)} and red from ${pct(t.redFrom)} of ${t.capacity} requests at once " +
      s"(over $window)"

   /** Updates the LED from a virtual thread of its own, every `checkInterval` and on each request */
   final class Driver(
       client: LedServer,
       settings: Settings,
       load: () => RequestStats.Load,
       log: LedIndicator.Log,
       window: FiniteDuration = 2.seconds):
      private val led = settings.ledRef
      private val transitions = TransitionLog(settings.thresholds.capacity, window, log)
      private val pending = LinkedBlockingQueue[java.lang.Boolean](1)
      @volatile private var running = true
      // What the LED shows; None until the LED server confirmed it
      @volatile private var shown: Option[Indication] = None
      private val results = ResultLog(settings.led, settings.serverUrl, log)

      private val thread = Thread.ofVirtual().name("request-led").start(() => loop())

      /** A request started: flash, unless a flash is waiting already */
      def requested(): Unit = pending.offer(java.lang.Boolean.TRUE): Unit

      def showing: Option[Indication] = shown
      def isRunning: Boolean = thread.isAlive

      private def loop(): Unit =
         while running do
            try
               val flash = pending.poll(settings.checkInterval.toMillis, TimeUnit.MILLISECONDS) != null
               val now = load()
               val next = RequestLed.next(shown.getOrElse(Indication.Flashing), now, settings.thresholds)
               transitions.record(next, now)
               if !shown.contains(next) then show(next)
               if flash && shown.contains(Indication.Flashing) then
                  results.record(client.flash(led, Color.Green, settings.flash))
            catch
               case _: InterruptedException => running = false
               case NonFatal(e)             => log.warn(s"Request LED: ${LedIndicator.describe(e)}")

      private def show(indication: Indication): Unit =
         val result = indication match
            case Indication.Flashing      => client.off(led)
            case Indication.Steady(level) => client.set(led, color(level))
         results.record(result)
         // Not confirmed: tried again at the next check
         if result.isRight then shown = Some(indication)

      /** Stop updating the LED, turn it off and close the client */
      def stop(): Unit =
         running = false
         thread.interrupt()
         thread.join(2000)
         try client.off(led): Unit
         finally client.close()

   /** The level an indication shows: flashing counts as green */
   def levelOf(indication: Indication): Level = indication match
      case Indication.Flashing      => Level.Green
      case Indication.Steady(level) => level

   /** The log line of a change of level, when orange or red is involved: not between flashing and steady green */
   def transition(
       from: Level,
       to: Level,
       load: RequestStats.Load,
       capacity: Int,
       window: FiniteDuration): Option[String] =
      Option.when(from != to && (from != Level.Green || to != Level.Green)) {
         val name = to.toString.toLowerCase
         val again = if to.ordinal < from.ordinal then " again" else ""
         s"Request LED $name$again (was ${from.toString.toLowerCase}): busyness " +
         f"${load.busyness}%.2f (${100 * load.busyness / capacity}%.0f%% of eliaods.requests.capacity = $capacity), " +
         f"${load.rate}%.1f requests/s over $window, ${load.inProgress} in progress"
      }

   /** Logs the changes of level as the LED decides them (also when the LED server does not answer) */
   final class TransitionLog(capacity: Int, window: FiniteDuration, log: LedIndicator.Log):
      private var level = Level.Green

      def record(indication: Indication, load: RequestStats.Load): Unit =
         val next = levelOf(indication)
         transition(level, next, load, capacity, window).foreach(log.info)
         level = next

   /** Logs the LED server's answers when they change: a failure, and success again */
   final class ResultLog(led: String, serverUrl: String, log: LedIndicator.Log):
      private var failed = false

      def record(result: Result[LedState]): Unit = synchronized {
         result match
            case Left(e) if !failed =>
               log.warn(s"Request LED: updating LED $led of $serverUrl failed (${e.message}); trying again")
            case Right(_) if failed => log.info(s"Request LED: LED $led of $serverUrl is updated again")
            case _                  => ()
         failed = result.isLeft
      }
