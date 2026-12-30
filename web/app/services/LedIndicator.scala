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

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration as JDuration
import javax.inject.{Inject, Singleton}

import scala.concurrent.duration.*
import scala.concurrent.{ExecutionContext, Future, blocking}
import scala.util.control.NonFatal

import ledclient.{LedHeartbeat, LedServer, LedState, Result}
import play.api.inject.ApplicationLifecycle
import play.api.{Configuration, Logging}

/** Shows on an LED of an LED strip (the LED server of the rpi5LedStrip project) that the web application runs: the LED
  * blinks while heartbeats arrive, and turns red when they stop. Heartbeats are sent from the ledclient's own virtual
  * thread. Before each heartbeat, the application's own `GET /health` is asked (health-check), so a server that no
  * longer answers turns the LED red too, not only a stopped JVM. On a normal stop, the LED turns red at once.
  *
  * Off unless `eliaods.led-indicator.enabled`. Nothing here affects the web application: when the LED server cannot be
  * reached, a warning is logged and the application runs on.
  */
@Singleton
class LedIndicator @Inject() (lifecycle: ApplicationLifecycle, config: Configuration) extends Logging:

   private val log = LedIndicator.Log(logger.info(_), logger.warn(_))

   private[services] val running: Option[LedIndicator.Running] =
      try
         LedIndicator.settings(config, LedIndicator.httpPort(config)) match
            case None =>
               logger.info("LED indicator off: no heartbeats (eliaods.led-indicator.enabled, ELIAODS_LED_ENABLED)")
               None
            case Some(Left(reason)) =>
               logger.warn(s"LED indicator not started: $reason")
               None
            case Some(Right(settings)) =>
               Some(LedIndicator.start(settings, (url, key) => LedServer.connect(url, Some(key)), log))
      catch
         case NonFatal(e) =>
            logger.warn(s"LED indicator not started: ${LedIndicator.describe(e)}")
            None

   lifecycle.addStopHook { () =>
      running.fold(Future.unit)(r => Future(blocking(r.stop()))(using ExecutionContext.global))
   }

object LedIndicator:

   /** Where the log messages go (Play's logger; a list in the tests) */
   final case class Log(info: String => Unit, warn: String => Unit)

   /** The settings of `eliaods.led-indicator`, the API key included */
   final case class Settings(
       serverUrl: String,
       apiKey: String,
       led: String,
       heartbeat: FiniteDuration,
       health: Option[HealthSettings]):
      /** The LED as the client takes it: an index or a name */
      def ledRef: Int | String = led.toIntOption.getOrElse(led)
      override def toString: String =
         s"Settings($serverUrl, <api key>, $led, $heartbeat, $health)"

   /** The application's own health check: `url`, and how long to wait for the answer */
   final case class HealthSettings(url: String, timeout: FiniteDuration)

   /** None when the indicator is off; Left with the reason when it is on but cannot start */
   def settings(config: Configuration, port: Int): Option[Either[String, Settings]] =
      val c = config.get[Configuration]("eliaods.led-indicator")
      Option.when(c.get[Boolean]("enabled")) {
         val heartbeat = c.get[FiniteDuration]("heartbeat")
         val health = Option.when(c.get[Boolean]("health-check.enabled"))(
           HealthSettings(
             c.getOptional[String]("health-check.url").getOrElse(s"http://localhost:$port/health"),
             c.get[FiniteDuration]("health-check.timeout")))
         c.getOptional[String]("api-key").filter(_.nonEmpty) match
            case None =>
               Left("no API key: set ELIAODS_LED_API_KEY")
            case Some(_) if heartbeat <= Duration.Zero =>
               Left(s"heartbeat must be longer than 0, not $heartbeat")
            case Some(_) if health.exists(_.timeout >= heartbeat) =>
               Left(s"health-check.timeout must be shorter than the heartbeat interval ($heartbeat)")
            case Some(key) =>
               Right(Settings(c.get[String]("server-url"), key, c.get[String]("led"), heartbeat, health))
      }

   /** The HTTP port of the application: `http.port` (a system property, or Play's setting), else Play's default */
   def httpPort(config: Configuration): Int =
      sys.props
         .get("http.port")
         .orElse(config.getOptional[String]("play.server.http.port"))
         .flatMap(_.toIntOption)
         .getOrElse(9000)

   /** The heartbeats being sent: `stop` turns the LED red at once and closes the client */
   final class Running(client: LedServer, beat: LedHeartbeat, health: Option[HealthCheck]):
      def isRunning: Boolean = beat.isRunning
      def stop(): Unit =
         try
            beat.stop(): Unit
            client.close()
         finally health.foreach(_.close())

   /** Connects to the LED server (`connect(url, apiKey)`) and starts the heartbeats */
   def start(
       settings: Settings,
       connect: (String, String) => LedServer,
       log: Log,
       probe: Option[HealthSettings => HealthProbe] = None): Running =
      val client = connect(settings.serverUrl, settings.apiKey)
      val health = settings.health.map { h =>
         HealthCheck(h.url, probe.fold(HttpProbe(h))(_(h)), log, quietFailures(settings.heartbeat))
      }
      val changes = HeartbeatLog(settings.led, settings.serverUrl, log)
      val beat =
         LedHeartbeat.start(
           settings.ledRef,
           every = settings.heartbeat,
           healthy = () => health.forall(_.healthy()),
           onResult = changes.record)(using client)
      log.info(
        s"LED indicator: heartbeats for LED ${settings.led} of ${settings.serverUrl} every ${settings.heartbeat}" +
           settings.health.fold("")(h => s", while ${h.url} answers"))
      Running(client, beat, health)

   /** Logs the heartbeats' results when they change: the first success, a failure, success again */
   final class HeartbeatLog(led: String, serverUrl: String, log: Log):
      private var last: Option[Boolean] = None

      def record(result: Result[LedState]): Unit = synchronized {
         (result, last) match
            case (Right(_), Some(true)) => ()
            case (Right(_), None)       => log.info(s"LED indicator: LED $led of $serverUrl shows that the server runs")
            case (Right(_), Some(false)) => log.info(s"LED indicator: heartbeats to $serverUrl arrive again")
            case (Left(_), Some(false))  => ()
            case (Left(e), _)            =>
               log.warn(s"LED indicator: heartbeat to $serverUrl failed (${e.message}); retrying every heartbeat")
         last = Some(result.isRight)
      }

   /** One health check: Right when the application answered, Left with the reason */
   type HealthProbe = () => Either[String, Unit]

   /** Asks the application's `GET /health` (Play's own HTTP server), waiting at most the timeout */
   final class HttpProbe(settings: HealthSettings) extends HealthProbe with AutoCloseable:
      private val client = HttpClient.newBuilder().connectTimeout(JDuration.ofMillis(settings.timeout.toMillis)).build()
      private val request = HttpRequest
         .newBuilder(URI.create(settings.url))
         .timeout(JDuration.ofMillis(settings.timeout.toMillis))
         .GET()
         .build()

      def apply(): Either[String, Unit] =
         try
            val status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode
            Either.cond(status == 200, (), s"status $status")
         catch
            case e: InterruptedException =>
               Thread.currentThread.interrupt()
               Left(describe(e))
            case NonFatal(e) => Left(describe(e))

      def close(): Unit = client.close()

   /** The failed health checks at the start that are not logged: those of the first minute */
   def quietFailures(heartbeat: FiniteDuration): Int = math.max(1, math.ceil(1.minute / heartbeat).toInt)

   /** The health check, logged when it changes. At the start, the check runs before the HTTP server listens (there is
     * no heartbeat then, so the LED waits for the first one): the first `quietFailures` failures before the first
     * success are not logged, the next one is (e.g. a wrong health-check.url).
     */
   final class HealthCheck(url: String, probe: HealthProbe, log: Log, quietFailures: Int) extends AutoCloseable:
      private var last: Option[Boolean] = None
      private var failuresAtStart = 0

      def healthy(): Boolean = synchronized {
         val result = probe()
         (result, last) match
            case (Left(reason), Some(true)) =>
               log.warn(s"LED indicator: $url does not answer ($reason): no heartbeats, so the LED turns red")
            case (Left(reason), None) =>
               failuresAtStart += 1
               if failuresAtStart > quietFailures then
                  log.warn(
                    s"LED indicator: $url has not answered since the start ($reason): no heartbeats, so the LED " +
                       "stays red; check health-check.url")
                  last = Some(false)
            case (Right(_), Some(false)) => log.info(s"LED indicator: $url answers again")
            case _                       => ()
         if result.isRight || last.isDefined then last = Some(result.isRight)
         result.isRight
      }

      def close(): Unit = probe match
         case c: AutoCloseable => c.close()
         case _                => ()

   /** An exception's message, or its class when it has none */
   def describe(e: Throwable): String = Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getSimpleName)
