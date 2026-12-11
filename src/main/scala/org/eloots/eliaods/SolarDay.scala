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

import org.joda.time.{DateTime, DateTimeZone, LocalDate}

/** Sunrise and sunset in Belgium, to tell whether PV panels can produce anything in a quarter hour.
  *
  * Uses the sunrise equation (accurate to about a minute) for the centre of Belgium. Belgium spans about 1.6° of
  * longitude and 2° of latitude, which shifts sunrise and sunset by up to about 15 minutes; [[NightMarginMinutes]]
  * covers that with ample room to spare.
  */
object SolarDay:

   val Latitude = 50.64
   val Longitude = 4.67

   /** A quarter hour is night when it ends at least this long before sunrise or starts this long after sunset */
   val NightMarginMinutes = 60

   private val J2000 = 2451545.0
   private val UnixEpochJulianDay = 2440587.5
   private val MillisPerDay = 86400000.0

   /** Sunrise and sunset (UTC) on the given day */
   def sunriseSunset(date: LocalDate): (DateTime, DateTime) =
      val noonUtc = date.toDateTimeAtStartOfDay(DateTimeZone.UTC).plusHours(12)
      val julianDay = noonUtc.getMillis / MillisPerDay + UnixEpochJulianDay
      val meanSolarTime = math.ceil(julianDay - J2000 - 0.0009) - Longitude / 360
      val meanAnomaly = (357.5291 + 0.98560028 * meanSolarTime) % 360
      val m = meanAnomaly.toRadians
      val center = 1.9148 * math.sin(m) + 0.02 * math.sin(2 * m) + 0.0003 * math.sin(3 * m)
      val eclipticLongitude = ((meanAnomaly + center + 180 + 102.9372) % 360).toRadians
      val transit = J2000 + meanSolarTime + 0.0053 * math.sin(m) - 0.0069 * math.sin(2 * eclipticLongitude)
      val sinDeclination = math.sin(eclipticLongitude) * math.sin(23.4397.toRadians)
      val cosDeclination = math.cos(math.asin(sinDeclination))
      val latitude = Latitude.toRadians
      val cosHourAngle = (math.sin(-0.833.toRadians) - math.sin(latitude) * sinDeclination) /
         (math.cos(latitude) * cosDeclination)
      val hourAngle = math.acos(cosHourAngle).toDegrees
      def toDateTime(julian: Double) =
         DateTime(((julian - UnixEpochJulianDay) * MillisPerDay).toLong, DateTimeZone.UTC)
      (toDateTime(transit - hourAngle / 360), toDateTime(transit + hourAngle / 360))

   /** The quarter hour starting at `start` lies entirely in the night, with a margin of [[NightMarginMinutes]] */
   def isNight(start: DateTime): Boolean =
      val end = start.plusMinutes(15)
      val (sunrise, sunset) = sunriseSunset(start.withZone(EliaCache.BelgianTimeZone).toLocalDate)
      !end.isAfter(sunrise.minusMinutes(NightMarginMinutes)) || !start.isBefore(sunset.plusMinutes(NightMarginMinutes))
