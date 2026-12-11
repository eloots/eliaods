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

package org.eloots.eliaods

import java.nio.file.{Files, Path, StandardCopyOption}

import scala.util.Try

import org.joda.time.{DateTime, DateTimeZone, LocalDate}

import DayAheadPrices.DayPrices

/** File cache with the day-ahead prices of complete days: one JSON file per day, at the resolution ENTSO-E published
  * them. Published prices do not change, so a complete day is cached as soon as it is retrieved, also tomorrow's.
  *
  * Stored next to the Elia data, in the platform's cache directory (see [[EliaCache.platformDirectory]]). The cache is
  * best effort: when it cannot be read or written, prices are retrieved from ENTSO-E as if there were no cache.
  *
  * @param directory
  *   the cache root directory, evaluated when the cache is first used
  */
final class PriceCache(directory: => Try[Path]):
   import PriceCache.*

   private lazy val root: Try[Path] = directory.map(_.resolve(FormatVersion).resolve("BE"))

   def file(date: LocalDate): Try[Path] = root.map(_.resolve(s"$date.json"))

   def read(date: LocalDate): Option[DayPrices] =
      for {
         path <- file(date).toOption
         if Files.isRegularFile(path)
         prices <- Try(decode(date, ujson.read(Files.readString(path)))).toOption
         if prices.isComplete
      } yield prices

   /** Stores the prices of a day. The file is replaced atomically, so concurrent readers never see a partial file. */
   def write(prices: DayPrices): Try[Unit] =
      for {
         path <- file(prices.date)
         _ <- Try {
            Files.createDirectories(path.getParent)
            val tmp = Files.createTempFile(path.getParent, s"${prices.date}-", ".tmp")
            try
               Files.writeString(tmp, ujson.write(encode(prices), indent = 1))
               Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            finally Files.deleteIfExists(tmp)
         }
      } yield ()

object PriceCache:

   /** Bumped when the file format changes, so that files in an older format are ignored */
   val FormatVersion = "prices-v1"

   /** The cache in the platform's canonical cache directory, next to the Elia data */
   lazy val default: PriceCache = PriceCache(EliaCache.platformDirectory)

   private[eliaods] def encode(prices: DayPrices): ujson.Value =
      ujson.Obj(
        "date" -> prices.date.toString,
        "resolutionMinutes" -> prices.resolutionMinutes,
        "currency" -> "EUR",
        "unit" -> "MWh",
        "prices" -> ujson.Arr.from(prices.prices.map { (ts, price) =>
           ujson.Obj("start" -> IsoNoMillis.print(ts), "price" -> price)
        }))

   private[eliaods] def decode(date: LocalDate, json: ujson.Value): DayPrices =
      require(json("date").str == date.toString, s"the file has the prices of ${json("date").str}")
      DayPrices(
        date,
        json("resolutionMinutes").num.toInt,
        json("prices").arr.toVector.map { p =>
           DateTime.parse(p("start").str).withZone(DateTimeZone.UTC) -> p("price").num
        })
