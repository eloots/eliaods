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

import scala.concurrent.duration.*

import play.api.Configuration

import services.RequestLed.{Indication, Level}
import services.RequestStats.Load

class RequestLedSuite extends munit.FunSuite:

   private val t =
      RequestLed.Thresholds(flashMaxRate = 2, capacity = 8, orangeFrom = 0.5, redFrom = 0.8, hysteresis = 0.2)

   /** A load with busyness as a share of the capacity */
   private def load(rate: Double, share: Double) = Load(rate, share * t.capacity, 0)

   test("level: green, orange from orange-from, red from red-from"):
      assertEquals(RequestLed.level(0.49 * 8, None, t), Level.Green)
      assertEquals(RequestLed.level(0.5 * 8, None, t), Level.Orange)
      assertEquals(RequestLed.level(0.8 * 8, None, t), Level.Red)

   test("level: a level shown holds down to its threshold less the hysteresis"):
      // Orange holds down to 0.4, red down to 0.64
      assertEquals(RequestLed.level(0.45 * 8, Some(Level.Orange), t), Level.Orange)
      assertEquals(RequestLed.level(0.39 * 8, Some(Level.Orange), t), Level.Green)
      assertEquals(RequestLed.level(0.7 * 8, Some(Level.Red), t), Level.Red)
      assertEquals(RequestLed.level(0.6 * 8, Some(Level.Red), t), Level.Orange)
      assertEquals(RequestLed.level(0.39 * 8, Some(Level.Red), t), Level.Green)
      assertEquals(RequestLed.level(0.45 * 8, Some(Level.Green), t), Level.Green)

   test("next: flashing at a low rate; steady green from flash-max-rate"):
      assertEquals(RequestLed.next(Indication.Flashing, load(1.9, 0.1), t), Indication.Flashing)
      assertEquals(RequestLed.next(Indication.Flashing, load(2, 0.1), t), Indication.Steady(Level.Green))

   test("next: steady when the server is busy, also at a low rate"):
      assertEquals(RequestLed.next(Indication.Flashing, load(0.5, 0.6), t), Indication.Steady(Level.Orange))
      assertEquals(RequestLed.next(Indication.Flashing, load(0.5, 0.9), t), Indication.Steady(Level.Red))

   test("next: back to flashing below flash-max-rate less the hysteresis, once green"):
      val green = Indication.Steady(Level.Green)
      assertEquals(RequestLed.next(green, load(1.7, 0.1), t), green)
      assertEquals(RequestLed.next(green, load(1.5, 0.1), t), Indication.Flashing)
      val orange = Indication.Steady(Level.Orange)
      assertEquals(RequestLed.next(orange, load(0.1, 0.45), t), orange)
      assertEquals(RequestLed.next(orange, load(0.1, 0.3), t), Indication.Flashing)

   test("transitions: from -> to, with the busyness and the capacity"):
      val l = Load(25.5, 2.4, 3)
      val green = Indication.Steady(Level.Green)
      val orange = Indication.Steady(Level.Orange)
      assertEquals(RequestLed.transition(green, green, l, 4, 2.seconds), None)
      assertEquals(
        RequestLed.transition(green, orange, l, 4, 2.seconds),
        Some(
          "Request LED Green -> Orange: busyness 2.40 (60% of eliaods.requests.capacity = 4), " +
             "25.5 requests/s over 2 seconds, 3 in progress"))
      assert(
        RequestLed
           .transition(Indication.Flashing, green, l, 4, 2.seconds)
           .exists(_.startsWith("Request LED Low load -> Green: ")))

   test("transitions: each change is logged once, also between low load and green"):
      val messages = Messages()
      val log = RequestLed.TransitionLog(4, 2.seconds, messages.log)
      val l = Load(10, 1, 1)
      List(
        Indication.Flashing,
        Indication.Steady(Level.Green),
        Indication.Steady(Level.Orange),
        Indication.Steady(Level.Orange),
        Indication.Steady(Level.Red),
        Indication.Steady(Level.Orange),
        Indication.Steady(Level.Green),
        Indication.Flashing).foreach(log.record(_, l))
      assertEquals(
        messages.all.toList.map(_.takeWhile(_ != ':')),
        List(
          "INFO Request LED Low load -> Green",
          "INFO Request LED Green -> Orange",
          "INFO Request LED Orange -> Red",
          "INFO Request LED Red -> Orange",
          "INFO Request LED Orange -> Green",
          "INFO Request LED Green -> Low load"))

   private def config(settings: String) =
      Configuration(com.typesafe.config.ConfigFactory.parseString(s"""
        eliaods.led-indicator {
          server-url = "http://led"
          requests {
            enabled = false
            led = "eliaodsRequests"
            flash = 20 milliseconds
            flash-max-rate = 2
            orange-from = 0.5
            red-from = 0.8
            hysteresis = 0.2
            check-interval = 100 milliseconds
          }
          $settings
        }"""))

   test("settings: off by default, no API key, wrong thresholds"):
      assertEquals(RequestLed.settings(config(""), 8), None)
      assertEquals(
        RequestLed.settings(config("requests.enabled = true"), 8),
        Some(Left("no API key: set ELIAODS_LED_API_KEY")))
      val wrong = RequestLed.settings(config("requests.enabled = true, api-key = k, requests.red-from = 0.4"), 8)
      assert(wrong.exists(_.isLeft), wrong.toString)
      val hysteresis = RequestLed.settings(config("requests.enabled = true, api-key = k, requests.hysteresis = 1"), 8)
      assert(hysteresis.exists(_.isLeft), hysteresis.toString)

   test("settings: on with the LED server's URL and key"):
      val settings = RequestLed.settings(config("requests.enabled = true, api-key = secret"), 6)
      assertEquals(
        settings,
        Some(
          Right(
            RequestLed.Settings(
              "http://led",
              "secret",
              "eliaodsRequests",
              20.millis,
              100.millis,
              RequestLed.Thresholds(2, 6, 0.5, 0.8, 0.2)))))
      assert(!settings.toString.contains("secret"), "the key is never shown")

   /** Waits until `condition` holds, for at most 2 seconds */
   private def eventually(condition: => Boolean): Boolean =
      val until = System.nanoTime + 2.seconds.toNanos
      while !condition && System.nanoTime < until do Thread.sleep(5)
      condition

   private val settings = RequestLed.Settings("http://led", "k", "1", 20.millis, 10.millis, t)

   test("the driver: off at the start, a flash per request, steady colours under load, off at the stop"):
      val leds = FakeLedServer()
      @volatile var current = load(0, 0)
      val driver = RequestLed.Driver(leds, settings, () => current, Messages().log)
      assert(eventually(driver.showing.contains(Indication.Flashing)))
      assertEquals(leds.callList, List("off"))

      driver.requested()
      assert(eventually(leds.callList.contains("flash #00FF00 20 milliseconds")), leds.callList.toString)

      current = load(5, 0.1)
      assert(eventually(driver.showing.contains(Indication.Steady(Level.Green))))
      current = load(5, 0.6)
      assert(eventually(driver.showing.contains(Indication.Steady(Level.Orange))))
      current = load(5, 0.9)
      assert(eventually(driver.showing.contains(Indication.Steady(Level.Red))))
      // No flashes in steady mode, and the colour is set only when it changes
      val before = leds.callList.count(_.startsWith("flash"))
      (1 to 20).foreach(_ => driver.requested())
      Thread.sleep(100)
      assertEquals(leds.callList.count(_.startsWith("flash")), before)
      assertEquals(leds.callList.filter(_.startsWith("set")), List("set #00FF00", "set #FF8000", "set #FF0000"))

      current = load(0, 0)
      assert(eventually(driver.showing.contains(Indication.Flashing)))
      driver.stop()
      assert(!driver.isRunning)
      assertEquals(leds.callList.takeRight(3), List("off", "off", "close"))

   test("the driver: flashes that come while one is sent become one"):
      val leds = FakeLedServer()
      val driver = RequestLed.Driver(leds, settings.copy(checkInterval = 1.second), () => load(0, 0), Messages().log)
      assert(eventually(driver.showing.isDefined))
      (1 to 50).foreach(_ => driver.requested())
      Thread.sleep(100)
      val flashes = leds.callList.count(_.startsWith("flash"))
      assert(flashes >= 1 && flashes < 50, s"$flashes flashes")
      driver.stop()

   test("the driver: a failing LED server is logged once, and the colour is set again when it answers"):
      val leds = FakeLedServer()
      leds.failing = true
      val messages = Messages()
      val current = load(5, 0.1)
      val driver = RequestLed.Driver(leds, settings, () => current, messages.log)
      assert(eventually(leds.callList.count(_ == "set #00FF00") >= 3), "tried again")
      assertEquals(driver.showing, None)
      leds.failing = false
      assert(eventually(driver.showing.contains(Indication.Steady(Level.Green))))
      driver.stop()
      // The LED server's failure and recovery, besides the transition "Low load -> Green"
      val server = messages.all.toList.filterNot(_.contains(" -> "))
      assertEquals(server.map(_.takeWhile(_ != ' ')), List("WARN", "INFO"))
