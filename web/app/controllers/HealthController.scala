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

package controllers

import javax.inject.{Inject, Singleton}

import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

/** `GET /health`: answers while the server handles requests. Does no work and contacts nobody, so it answers quickly;
  * the LED indicator (`services.LedIndicator`) asks it before each heartbeat.
  */
@Singleton
class HealthController @Inject() (cc: ControllerComponents) extends AbstractController(cc):

   def health: Action[AnyContent] = Action(Ok("OK"))
