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

import scala.util.{Failure, Success, Try}

import org.joda.time.{DateTime, LocalDate}

/** Near-real-time PV and wind data sampled during the day, to bridge the hours in which Elia moves a day that has ended
  * from its near-real-time datasets (PV ods210, wind ods086) to its historical ones (ods209, ods031).
  *
  * Wind disappears from ods086 at midnight and reaches ods031 some hours later (about 06:00); PV stays in ods210 until
  * about 05:15, and gets its values in ods209 some hours later. In between, Elia has no measurements for the day. The
  * samples fill in the measurements Elia does not have ([[complement]]), and are discarded once its historical datasets
  * have every measurement of the day ([[discardSamples]]). Data complemented with samples is never cached: the cache
  * only holds Elia's historical data.
  *
  * Samples are taken for the whole of Belgium, the region the web application reports.
  */
object PVWindSamples:

   /** The region the samples are for */
   val Region = "Belgium"

   /** Samples the PV and wind data of today, and in the first [[Sampling.YesterdayHours]] of the day of yesterday too
     * (its last quarter hours arrive then), adding their measurements to those sampled before; discards the samples of
     * earlier days that are no longer needed. Meant to run periodically, see [[Sampling.nextSampleDelayMillis]].
     */
   def sample(
       now: DateTime = DateTime.now(EliaCache.BelgianTimeZone),
       cache: EliaCache = EliaCache.default): Vector[(LocalDate, Try[Sampling])] =
      val today = now.withZone(EliaCache.BelgianTimeZone).toLocalDate
      val yesterday = Option.when(Sampling.isYesterdaySampled(now))(today.minusDays(1))
      val sampled = (yesterday.toVector :+ today).map(day => day -> sampleDay(day, cache))
      val earlier = cache.sampledPVWindDays.filter(day => day.isBefore(today) && !yesterday.contains(day))
      sampled ++ earlier.map(day => day -> discardSamples(day, today, cache))

   /** Adds the measurements Elia has now for the day to those sampled before: a measurement Elia has now replaces the
     * sampled one
     */
   def sampleDay(date: LocalDate, cache: EliaCache): Try[Sampling] =
      EliaData.fetchFromElia(date.toDateTimeAtStartOfDay, Region, addProductionData = false) match
         case Failure(_: EliaData.InconsistentDataException)   => Success(Sampling.NothingNew)
         case Failure(e)                                       => Failure(e)
         case Success(data) if measuredQuarterHours(data) == 0 => Success(Sampling.NothingNew)
         case Success(data)                                    =>
            val sampled = complement(data, cache.readSampledPVWind(date).getOrElse(Map.empty))
            cache.writeSampledPVWind(date, sampled).map(_ => Sampling.Sampled(measuredQuarterHours(sampled)))

   /** Discards the samples of a day before today once Elia's historical datasets have every measurement of it (the day
     * is cached, or Elia has them now), or when it is older than [[EliaCache.MeasurementSettleDays]]
     */
   def discardSamples(date: LocalDate, today: LocalDate, cache: EliaCache): Try[Sampling] =
      val complete =
         if !usesSamples(date, today) || cache.read(date, Region, withProduction = false).isDefined then Success(true)
         else
            EliaData.fetchFromElia(date.toDateTimeAtStartOfDay, Region, addProductionData = false) match
               case Success(data)                                  => Success(hasAllMeasurements(date, data))
               case Failure(_: EliaData.InconsistentDataException) => Success(false)
               case Failure(e)                                     => Failure(e)
      complete.flatMap { done =>
         if done then cache.deleteSampledPVWind(date).map(_ => Sampling.Discarded) else Success(Sampling.Kept)
      }

   /** Samples complement Elia's data of a day before today until the day is cached for good */
   def usesSamples(date: LocalDate, today: LocalDate): Boolean =
      date.isBefore(today) && !date.isBefore(today.minusDays(EliaCache.MeasurementSettleDays))

   /** Every quarter hour of the day has a PV and a wind measurement */
   def hasAllMeasurements(date: LocalDate, data: EliaAgregateData): Boolean =
      data.size == EliaCache.expectedSamples(date) &&
         data.values.forall(s => hasPV(s.eliaPVDataElement) && hasWind(s.eliaWindDataElement))

   /** The quarter hours with a PV or a wind measurement */
   def measuredQuarterHours(data: EliaAgregateData): Int =
      data.values.count(s => hasPV(s.eliaPVDataElement) || hasWind(s.eliaWindDataElement))

   /** The quarter hours of both, with for PV and for wind the values of `data` where it has a measurement, else those
     * of `samples` where they have one. Production data comes from `data`.
     */
   def complement(data: EliaAgregateData, samples: EliaAgregateData): EliaAgregateData =
      (data.keySet ++ samples.keySet).map { ts =>
         val sampled = samples.get(ts)
         ts -> (data.get(ts) match
            case None                         => sampled.get
            case Some((pv, wind, production)) =>
               val sampledPV = sampled.map(_.eliaPVDataElement).filter(hasPV)
               val sampledWind = sampled.map(_.eliaWindDataElement).filter(hasWind)
               (
                 if hasPV(pv) then pv else sampledPV.getOrElse(pv),
                 if hasWind(wind) then wind else sampledWind.getOrElse(wind),
                 production))
      }.toMap

   private def hasPV(pv: EliaPVDataElements): Boolean = !pv.PVMeasured.isNaN
   private def hasWind(wind: EliaWindDataElements): Boolean = !wind.windMeasured.isNaN
