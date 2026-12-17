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
import org.eloots.eliaods.QueryParametersPV.EliaPVPDatasetCodes
import org.eloots.eliaods.QueryParametersWind.EliaWindDatasetCodes
import org.joda.time.DateTime

class DatasetFallbackSuite extends munit.FunSuite:

   private val ts = DateTime.parse("2026-12-14T12:00:00+01:00")

   private def pv(capacity: Double): EliaPVData =
      Map(
        ts -> (PVMeasured = Double.NaN, PVMostRecentForecast = 1.0, PVMonitoredCapacity = capacity, PVLoadFactor = 0.0))

   private def wind(capacity: Double): EliaWindData =
      Map(
        ts -> (
          windMeasured = Double.NaN,
          windMeasuredOffshore = Double.NaN,
          windMeasuredOnshore = Double.NaN,
          windMostRecentForecast = 1.0,
          windMonitoredCapacity = capacity,
          windLoadFactor = 0.0))

   test("the historical and near-real-time PV datasets fall back on each other; ods032 has no fallback") {
      assertEquals(QueriesPV.fallbackDataset(EliaPVPDatasetCodes.ODS209), Some(EliaPVPDatasetCodes.ODS210))
      assertEquals(QueriesPV.fallbackDataset(EliaPVPDatasetCodes.ODS210), Some(EliaPVPDatasetCodes.ODS209))
      assertEquals(QueriesPV.fallbackDataset(EliaPVPDatasetCodes.ODS032), None)
   }

   test("the historical and near-real-time wind datasets fall back on each other") {
      assertEquals(QueriesWind.fallbackDataset(EliaWindDatasetCodes.ODS031), EliaWindDatasetCodes.ODS086)
      assertEquals(QueriesWind.fallbackDataset(EliaWindDatasetCodes.ODS086), EliaWindDatasetCodes.ODS031)
   }

   test("a dataset has a day when a sample has a monitored capacity") {
      assert(QueriesPV.hasData(pv(1000.0)))
      assert(!QueriesPV.hasData(pv(Double.NaN)), "samples without values, as in ods209 before the day is moved there")
      assert(!QueriesPV.hasData(Map.empty))
      assert(QueriesWind.hasData(wind(6000.0)))
      assert(!QueriesWind.hasData(Map.empty), "no samples, as in ods031 before the day is moved there")
   }
