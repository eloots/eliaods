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

import org.eloots.eliaods.*
import org.joda.time.{DateTime, LocalDate}

class SolarDaySuite extends munit.FunSuite:

   private def belgian(s: String) = DateTime.parse(s).withZone(EliaCache.BelgianTimeZone)
   private def assertNear(actual: DateTime, expected: String, clue: String) =
      val minutes = math.abs(actual.getMillis - belgian(expected).getMillis) / 60000.0
      assert(minutes <= 3, s"$clue: $actual differs $minutes minutes from $expected")

   // Reference times from the NOAA solar position equations for the same location
   test("sunrise and sunset match the NOAA solar calculator") {
      val (rise1, set1) = SolarDay.sunriseSunset(LocalDate(2024, 10, 15))
      assertNear(rise1, "2024-10-15T08:05:00+02:00", "sunrise 15 Oct")
      assertNear(set1, "2024-10-15T18:49:00+02:00", "sunset 15 Oct")
      val (rise2, set2) = SolarDay.sunriseSunset(LocalDate(2024, 6, 21))
      assertNear(rise2, "2024-06-21T05:29:00+02:00", "sunrise 21 Jun")
      assertNear(set2, "2024-06-21T21:58:00+02:00", "sunset 21 Jun")
      val (rise3, set3) = SolarDay.sunriseSunset(LocalDate(2024, 12, 21))
      assertNear(rise3, "2024-12-21T08:41:00+01:00", "sunrise 21 Dec")
      assertNear(set3, "2024-12-21T16:39:00+01:00", "sunset 21 Dec")
   }

   test("night is the period between sunset and sunrise, shortened by the margin on both sides") {
      assert(SolarDay.isNight(belgian("2024-10-15T23:45:00+02:00")))
      assert(SolarDay.isNight(belgian("2024-10-15T00:00:00+02:00")))
      assert(SolarDay.isNight(belgian("2024-10-15T06:45:00+02:00")), "ends more than an hour before sunrise")
      assert(!SolarDay.isNight(belgian("2024-10-15T07:00:00+02:00")), "ends within an hour before sunrise")
      assert(!SolarDay.isNight(belgian("2024-10-15T13:00:00+02:00")))
      assert(!SolarDay.isNight(belgian("2024-10-15T19:45:00+02:00")), "starts within an hour after sunset")
      assert(SolarDay.isNight(belgian("2024-10-15T20:00:00+02:00")), "starts more than an hour after sunset")
   }

   test("a PV measurement that was not published is 0 at night once the quarter hour has ended") {
      val night = belgian("2024-10-15T23:45:00+02:00")
      val day = belgian("2024-10-15T13:00:00+02:00")
      val later = belgian("2024-10-20T12:00:00+02:00")
      assertEquals(measuredPVValue(ujson.Null, night, now = later), 0.0)
      assert(measuredPVValue(ujson.Null, day, now = later).isNaN, "daylight: really missing")
      assert(measuredPVValue(ujson.Null, night, now = night.plusMinutes(10)).isNaN, "not ended yet: not published yet")
      assertEquals(measuredPVValue(ujson.Num(12.5), day, now = later), 12.5)
   }
