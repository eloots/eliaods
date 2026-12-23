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

import org.joda.time.DateTime

/** What sampling a near-real-time dataset did for a day (see [[CrossBorder.sample]] and [[PVWindSamples.sample]]) */
enum Sampling:
   /** The day's samples were updated: `quarterHours` in all */
   case Sampled(quarterHours: Int)

   /** The near-real-time dataset had nothing for the day: the samples are unchanged */
   case NothingNew

   /** The day's samples were discarded: Elia's other dataset is complete, or the day is too old to be complemented */
   case Discarded

   /** The day's samples are kept: Elia's other dataset is not complete yet */
   case Kept

object Sampling:

   /** For this many hours after midnight, a near-real-time dataset may still have yesterday's data (and the last
     * quarter hours arrive): then yesterday is sampled too
     */
   val YesterdayHours = 1

   /** Within [[YesterdayHours]] after midnight (Belgian time) */
   def isYesterdaySampled(now: DateTime): Boolean =
      now.withZone(EliaCache.BelgianTimeZone).getHourOfDay < YesterdayHours

   /** The time until the next sample: `interval`, but `midnightInterval` within [[YesterdayHours]] after midnight, and
     * at most until `midnightInterval` after the next midnight, so that the end of the day is sampled in time
     */
   def nextSampleDelayMillis(now: DateTime, intervalMillis: Long, midnightIntervalMillis: Long): Long =
      val belgian = now.withZone(EliaCache.BelgianTimeZone)
      if isYesterdaySampled(belgian) then midnightIntervalMillis
      else
         val nextMidnight = belgian.toLocalDate.plusDays(1).toDateTimeAtStartOfDay(EliaCache.BelgianTimeZone)
         math.min(intervalMillis, nextMidnight.getMillis - belgian.getMillis + midnightIntervalMillis)

   /** A failure's message followed by its causes, as `message (caused by Type: message; ...)`, so a warning shows why a
     * request failed (a timeout, an unknown host, ...) and not only which request failed
     */
   def describe(e: Throwable): String =
      val causes = Iterator
         .iterate(e.getCause)(_.getCause)
         .takeWhile(c => c != null && c != e)
         .take(10)
         .map(c => Option(c.getMessage).fold(c.getClass.getName)(m => s"${c.getClass.getName}: $m"))
         .toVector
         .distinct
      val message = Option(e.getMessage).getOrElse(e.getClass.getName)
      if causes.isEmpty then message else s"$message (caused by ${causes.mkString("; ")})"
