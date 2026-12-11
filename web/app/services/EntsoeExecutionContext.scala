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

import javax.inject.{Inject, Singleton}

import org.apache.pekko.actor.ActorSystem
import play.api.libs.concurrent.CustomExecutionContext

/** Thread pool for the blocking calls to the ENTSO-E API (configured as `entsoe-dispatcher`). Separate from the Elia
  * pool: ENTSO-E requests take 10 to 20 seconds and must not hold up the retrieval of Elia data.
  */
@Singleton
class EntsoeExecutionContext @Inject() (system: ActorSystem) extends CustomExecutionContext(system, "entsoe-dispatcher")
