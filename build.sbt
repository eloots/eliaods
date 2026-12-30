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

val scala3Version = "3.8.4"

// The version comes from the git tag (sbt-dynver, part of sbt-ci-release): v0.3.0 gives 0.3.0; commits after a tag, or
// uncommitted changes, give a snapshot such as 0.3.0-2-5923f05c-SNAPSHOT. "-" instead of dynver's default "+" keeps
// the version usable in file names (the web application's zip).
ThisBuild / dynverSeparator := "-"

// Format the Scala sources on every compile (sbt-scalafmt), for root and web, but not on CI: there the "Check code
// formatting" step must catch unformatted code.
ThisBuild / scalafmtOnCompile := !insideCI.value

// The license header of the source files (sbt-header, see project/LicenseHeader.scala), for root and web: in the Scala
// sources, and in the web application's JavaScript and CSS. `headerCreateAll` adds it where it is missing, and CI's
// `headerCheckAll` fails without it.
ThisBuild / headerLicense := Some(LicenseHeader.license)
ThisBuild / headerMappings := Map(
  HeaderFileType.scala -> LicenseHeader.style,
  HeaderFileType("js") -> LicenseHeader.style,
  HeaderFileType("css") -> LicenseHeader.style)

import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageJvm
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageOptions
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageVersion
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageAgentMerge
import sbt.KeyRanks

lazy val root = project
   .in(file("."))
   .enablePlugins(NativeImagePlugin, BuildInfoPlugin)
   .settings(
     name := "eliaods",
     // org.eloots.eliaods.BuildInfo, with the version for --version
     buildInfoKeys := Seq[BuildInfoKey](name, version),
     buildInfoPackage := "org.eloots.eliaods",

     Global / onChangedBuildSource := ReloadOnSourceChanges,

     scalaVersion := scala3Version,
     Compile / mainClass := Some("org.eloots.eliaods.Main"),
     Compile / scalacOptions ++= Seq("-Wunused:all"),

     nativeImageAgentMerge := true,
     // GraalVM is downloaded (nativeImageJvm, nativeImageVersion) unless the environment variable
     // NATIVE_IMAGE_INSTALLED=true says it is installed, at GRAALVM_HOME (the release workflow does that)
     nativeImageJvm := "graalvm-java25",
     nativeImageVersion := "25.0.2",
     nativeImageOptions :=
        Seq(
          "--no-fallback",
          "--enable-url-protocols=https",
          "--enable-https",
          "-H:+ReportExceptionStackTraces",
          // The defaults of the command line tool (Prepopulate)
          "-H:IncludeResources=reference\\.conf",
          "-J--sun-misc-unsafe-memory-access=allow",
          s"-H:ConfigurationFileDirectories=${(Compile / resourceDirectory).value}"),

     libraryDependencies ++= Seq(
       "org.scala-lang" %% "toolkit" % "0.7.0",
       "com.github.alexarchambault" %% "case-app" % "2.2.0",
       "org.scala-lang" %% "toolkit" % "0.7.0",
       "com.github.nscala-time" %% "nscala-time" % "3.0.0",
       "org.scala-lang.modules" %% "scala-xml" % "2.4.0",
       "dev.dirs" % "directories" % "26",
       // The defaults in reference.conf; the version Play uses in the web application
       "com.typesafe" % "config" % "1.4.9",
       "org.scalameta" %% "munit" % "1.3.4" % Test))

// Web application: renders the Elia data as interactive Apache ECharts charts.
// Run with `sbt web/run` and browse to http://localhost:9000
lazy val web = project
   .in(file("web"))
   .enablePlugins(PlayScala)
   .dependsOn(root)
   .settings(
     name := "eliaods-web",
     scalaVersion := scala3Version,
     libraryDependencies ++= Seq(
       guice,
       // Served from /assets/lib/echarts/... (same origin, so Play's default Content-Security-Policy allows it)
       "org.webjars.npm" % "echarts" % "6.1.0",
       "org.scalameta" %% "munit" % "1.3.4" % Test),
     // The ledclient jars in web/lib (the LED strip indicator, services.LedIndicator) and the libraries they need
     libraryDependencies ++= LedClient.dependencies,
     // The license header in the JavaScript and CSS too
     Compile / headerSources ++= ((baseDirectory.value / "public") ** ("*.js" || "*.css")).get)
