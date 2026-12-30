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

import sbt.*

/** The libraries the ledclient 0.1.0 jars in lib/ need (from rpi5LedStrip: sbt client/ledclientDist). */
object LedClient {
   val version = "0.1.0"
   val dependencies = Seq(
     "com.softwaremill.sttp.tapir" %% "tapir-core" % "1.13.33",
     "com.softwaremill.sttp.tapir" %% "tapir-json-upickle" % "1.13.33",
     "com.softwaremill.sttp.tapir" %% "tapir-sttp-client4" % "1.13.33")
}
