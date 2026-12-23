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

import java.io.IOException
import java.net.UnknownHostException

import org.eloots.eliaods.Sampling

class SamplingSuite extends munit.FunSuite:

   test("describe: a failure without a cause gives its message") {
      assertEquals(Sampling.describe(IOException("Connection reset")), "Connection reset")
   }

   test("describe: the causes follow the message, with their type") {
      val e = RuntimeException("Exception when sending request: GET x", UnknownHostException("opendata.elia.be"))
      assertEquals(
        Sampling.describe(e),
        "Exception when sending request: GET x (caused by java.net.UnknownHostException: opendata.elia.be)")
   }

   test("describe: a cause without a message gives its type") {
      val e = RuntimeException("Request failed", java.util.concurrent.TimeoutException())
      assertEquals(Sampling.describe(e), "Request failed (caused by java.util.concurrent.TimeoutException)")
   }
