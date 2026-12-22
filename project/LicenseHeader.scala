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

import sbtheader.{CommentCreator, CommentStyle, License}
import sbtheader.HeaderPlugin.autoImport.HeaderPattern

/** The license header of the source files (sbt-header): `headerCreate` adds it, `headerCheck` fails without it */
object LicenseHeader {

   val license: License = License.Custom("""Copyright 2026 - Eric Loots - eric.loots@gmail.com
      |
      |Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
      |the License. You may obtain a copy of the License at
      |
      |http://www.apache.org/licenses/LICENSE-2.0
      |
      |Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
      |an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
      |
      |See the License for the specific language governing permissions and limitations under the License.
      |""".stripMargin)

   /** The header's style, the one scalafmt gives a Scaladoc comment: the text starts on the opening line */
   val style: CommentStyle = CommentStyle(
     new CommentCreator {
        def apply(text: String, existingText: Option[String]): String = {
           val lines = text.linesIterator.toList
           val first = s"/** ${lines.head}"
           val rest = lines.tail.map(line => if (line.isEmpty) "  *" else s"  * $line")
           (first :: rest ::: List("  */")).mkString("\n")
        }
     },
     HeaderPattern.commentBetween("""/\*\*""", "*", """\*/"""))
}
