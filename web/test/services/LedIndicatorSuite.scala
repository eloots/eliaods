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

import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

import scala.collection.mutable.ListBuffer
import scala.concurrent.Await
import scala.concurrent.duration.*

import ledclient.*
import play.api.Configuration
import play.api.inject.DefaultApplicationLifecycle
import ws2812.Color

class LedIndicatorSuite extends munit.FunSuite:

   /** A fake LED server: counts heartbeats; everything else is not needed */
   final class FakeLedServer(heartbeatResult: () => Result[LedState] = () => Right(FakeLedServer.state))
       extends LedServer:
      val heartbeats = AtomicInteger(0)
      val stopped = AtomicBoolean(false)
      val closed = AtomicBoolean(false)
      @volatile var heartbeatsAfterStop = 0

      def heartbeat(
          led: LedRef,
          color: Color | Null,
          interval: FiniteDuration | Null,
          timeout: FiniteDuration | Null,
          failColor: Color | Null): Result[LedState] =
         if stopped.get then heartbeatsAfterStop += 1
         heartbeats.incrementAndGet()
         heartbeatResult()
      def heartbeatStopped(led: LedRef): Result[LedState] =
         stopped.set(true)
         Right(FakeLedServer.state)
      def close(): Unit = closed.set(true)
      def state: Result[LedState] = Right(FakeLedServer.state)

      private def unused = Left(LedError.InvalidRequest("not in the fake"))
      def set(led: LedRef, color: Color | Null): Result[LedState] = unused
      def setAll(colors: Color*): Result[LedState] = unused
      def fill(color: Color): Result[LedState] = unused
      def off(led: LedRef): Result[LedState] = unused
      def clear(): Result[LedState] = unused
      def blink(
          led: LedRef,
          color: Color | Null,
          interval: FiniteDuration | Null,
          duration: FiniteDuration | Null): Result[LedState] = unused
      def flash(led: LedRef, color: Color | Null, duration: FiniteDuration | Null): Result[LedState] = unused
      def fade(
          led: LedRef,
          color: Color | Null,
          fadeTime: FiniteDuration | Null,
          repeat: Int | Repeat,
          restore: Boolean): Result[LedState] = unused
      def stopEffect(led: LedRef): Result[LedState] = unused
      def setBrightness(brightness: Int): Result[LedState] = unused
      def startAnimation(animation: Animation): Result[LedState] = unused
      def stopAnimation(): Result[LedState] = unused
      def names: Result[Vector[NamedLed]] = Left(LedError.InvalidRequest("not in the fake"))
      def setNames(leds: NamedLed*): Result[Vector[NamedLed]] = names
      def updateName(
          name: String,
          flashDuration: FiniteDuration | Null,
          blinkInterval: FiniteDuration | Null,
          color: Color | Null): Result[Vector[NamedLed]] = names
      def clearNames(): Result[Vector[NamedLed]] = names

   object FakeLedServer:
      val state: LedState = LedState(Vector.empty, Vector.empty, 0, None, Vector.empty, None)

   /** The messages logged, as "INFO ..." and "WARN ..." */
   final class Messages:
      val all = ListBuffer.empty[String]
      val log = LedIndicator.Log(m => all.synchronized(all += s"INFO $m"), m => all.synchronized(all += s"WARN $m"))
      def levels: List[String] = all.synchronized(all.toList.map(_.takeWhile(_ != ' ')))

   private def config(settings: String) =
      Configuration(com.typesafe.config.ConfigFactory.parseString(s"""
        eliaods.led-indicator {
          enabled = false
          server-url = "http://localhost:1"
          led = "eliaodsStatus"
          heartbeat = 5 seconds
          health-check { enabled = true, timeout = 2 seconds }
          $settings
        }"""))

   /** Waits until `condition` holds, for at most 2 seconds */
   private def eventually(condition: => Boolean): Boolean =
      val until = System.nanoTime + 2.seconds.toNanos
      while !condition && System.nanoTime < until do Thread.sleep(10)
      condition

   test("settings: off by default, so nothing starts"):
      assertEquals(LedIndicator.settings(config(""), 9000), None)

   test("settings: on without an API key, not started with the reason"):
      assertEquals(
        LedIndicator.settings(config("enabled = true"), 9000),
        Some(Left("no API key: set ELIAODS_LED_API_KEY")))
      assertEquals(LedIndicator.settings(config("enabled = true, api-key = \"\""), 9000).map(_.isLeft), Some(true))

   test("settings: on with an API key; the health check on the HTTP port by default"):
      val settings = LedIndicator.settings(config("enabled = true, api-key = secret"), 9100)
      assertEquals(
        settings,
        Some(
          Right(
            LedIndicator.Settings(
              "http://localhost:1",
              "secret",
              "eliaodsStatus",
              5.seconds,
              Some(LedIndicator.HealthSettings("http://localhost:9100/health", 2.seconds))))))
      assert(!settings.toString.contains("secret"), "the key is never shown")

   test("settings: a health check URL of its own, or none"):
      val url = LedIndicator.settings(
        config("enabled = true, api-key = k, health-check.url = \"http://127.0.0.1:9/health\""),
        9000)
      assertEquals(url.flatMap(_.toOption).flatMap(_.health).map(_.url), Some("http://127.0.0.1:9/health"))
      val none = LedIndicator.settings(config("enabled = true, api-key = k, health-check.enabled = false"), 9000)
      assertEquals(none.flatMap(_.toOption).map(_.health), Some(None))

   test("settings: a health check timeout not under the heartbeat interval is refused"):
      val settings =
         LedIndicator.settings(config("enabled = true, api-key = k, health-check.timeout = 5 seconds"), 9000)
      assert(settings.exists(_.isLeft), settings.toString)

   test("settings: the LED by index or by name"):
      val s = LedIndicator.Settings("u", "k", "0", 1.second, None)
      assertEquals(s.ledRef, 0)
      assertEquals(s.copy(led = "eliaodsStatus").ledRef, "eliaodsStatus")

   test("start sends heartbeats until stopped; stop tells the LED server and closes the client"):
      val leds = FakeLedServer()
      val messages = Messages()
      val running = LedIndicator.start(
        LedIndicator.Settings("http://led", "k", "eliaodsStatus", 20.millis, None),
        (url, key) =>
           assertEquals((url, key), ("http://led", "k"))
           leds
        ,
        messages.log)
      assert(eventually(leds.heartbeats.get >= 3), "heartbeats are sent")
      running.stop()
      assert(leds.stopped.get, "the LED server is told at once")
      assert(leds.closed.get, "the client is closed")
      assert(!running.isRunning)
      Thread.sleep(100)
      assertEquals(leds.heartbeatsAfterStop, 0)
      assertEquals(messages.levels, List("INFO", "INFO"))

   test("no heartbeats while the health check fails"):
      val leds = FakeLedServer()
      val healthy = AtomicBoolean(false)
      val probed = AtomicInteger(0)
      val running = LedIndicator.start(
        LedIndicator.Settings("http://led", "k", "0", 20.millis, Some(LedIndicator.HealthSettings("h", 10.millis))),
        (_, _) => leds,
        Messages().log,
        Some(_ =>
           () =>
              probed.incrementAndGet()
              Either.cond(healthy.get, (), "down")))
      assert(eventually(probed.get >= 3))
      assertEquals(leds.heartbeats.get, 0)
      healthy.set(true)
      assert(eventually(leds.heartbeats.get >= 1), "heartbeats once healthy")
      running.stop()

   test("heartbeat results are logged on change only"):
      val messages = Messages()
      val log = LedIndicator.HeartbeatLog("eliaodsStatus", "http://led", messages.log)
      val ok = Right(FakeLedServer.state)
      val failed = Left(LedError.Unreachable(java.net.ConnectException("Connection refused")))
      List(ok, ok, failed, failed, failed, ok, ok, failed).foreach(log.record)
      assertEquals(messages.levels, List("INFO", "WARN", "INFO", "WARN"))
      assert(messages.all(1).contains("Connection refused"), messages.all(1))

   test("a failed first heartbeat is logged"):
      val messages = Messages()
      val log = LedIndicator.HeartbeatLog("0", "http://led", messages.log)
      log.record(Left(LedError.Unauthorized("invalid API key")))
      assertEquals(messages.levels, List("WARN"))

   test("the health check is logged on change, not before its first success"):
      val messages = Messages()
      val answers = Iterator(false, false, true, true, false, false, true)
      val check = LedIndicator.HealthCheck("h", () => Either.cond(answers.next(), (), "refused"), messages.log, 2)
      val results = List.fill(7)(check.healthy())
      assertEquals(results, List(false, false, true, true, false, false, true))
      assertEquals(messages.levels, List("WARN", "INFO"))

   test("a health check that never answers is logged after the quiet failures of the start"):
      val messages = Messages()
      val answers = Iterator(false, false, false, false, true)
      val check = LedIndicator.HealthCheck("h", () => Either.cond(answers.next(), (), "refused"), messages.log, 2)
      List.fill(5)(check.healthy())
      assertEquals(messages.levels, List("WARN", "INFO"))
      assert(messages.all.head.contains("since the start"), messages.all.head)
      assertEquals(LedIndicator.quietFailures(5.seconds), 12)
      assertEquals(LedIndicator.quietFailures(2.minutes), 1)

   test("the health probe asks a URL and fails without an answer"):
      val probe = LedIndicator.HttpProbe(LedIndicator.HealthSettings("http://localhost:1/health", 1.second))
      try assert(probe().isLeft)
      finally probe.close()

   test("the Play singleton: nothing when off; heartbeats when on, until the stop hook"):
      val off = LedIndicator(DefaultApplicationLifecycle(), config(""))
      assertEquals(off.running, None)
      val noKey = LedIndicator(DefaultApplicationLifecycle(), config("enabled = true"))
      assertEquals(noKey.running, None)

      // LED server unreachable: the heartbeats fail, the indicator runs on
      val lifecycle = DefaultApplicationLifecycle()
      val on = LedIndicator(lifecycle, config("enabled = true, api-key = k, health-check.enabled = false"))
      assert(on.running.exists(_.isRunning))
      Await.result(lifecycle.stop(), 10.seconds)
      assert(on.running.exists(!_.isRunning), "stopped by the stop hook")
