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
import scala.concurrent.duration.*

import ledclient.*
import ws2812.Color

/** A fake LED server: counts heartbeats, and records the calls of the request LED (flash, set, off) */
final class FakeLedServer(heartbeatResult: () => Result[LedState] = () => Right(FakeLedServer.state)) extends LedServer:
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
   def close(): Unit =
      calls.add("close"): Unit
      closed.set(true)
   def state: Result[LedState] = Right(FakeLedServer.state)

   /** The request LED's calls: "flash", "set #FF8000", "off", "close" */
   val calls = java.util.concurrent.ConcurrentLinkedQueue[String]()
   @volatile var failing = false
   private def answer(call: String): Result[LedState] =
      calls.add(call)
      if failing then Left(LedError.Unreachable(java.net.ConnectException("Connection refused")))
      else Right(FakeLedServer.state)
   def callList: List[String] = calls.toArray.toList.map(_.toString)

   private def unused = Left(LedError.InvalidRequest("not in the fake"))
   def set(led: LedRef, color: Color | Null): Result[LedState] = answer(s"set $color")
   def setAll(colors: Color*): Result[LedState] = unused
   def fill(color: Color): Result[LedState] = unused
   def off(led: LedRef): Result[LedState] = answer("off")
   def clear(): Result[LedState] = unused
   def blink(
       led: LedRef,
       color: Color | Null,
       interval: FiniteDuration | Null,
       duration: FiniteDuration | Null): Result[LedState] = unused
   def flash(led: LedRef, color: Color | Null, duration: FiniteDuration | Null): Result[LedState] =
      answer(s"flash $color $duration")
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
