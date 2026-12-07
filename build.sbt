val scala3Version = "3.8.4"

import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageJvm
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageOptions
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageVersion
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageAgentMerge
import sbtnativeimage.NativeImagePlugin.autoImport.nativeImageInstalled
import sbt.KeyRanks

lazy val root = project
   .in(file("."))
   .enablePlugins(NativeImagePlugin)
   .settings(
     name := "eliaods",
     version := "0.1.0-SNAPSHOT",

     Global / onChangedBuildSource := ReloadOnSourceChanges,

     scalaVersion := scala3Version,
     Compile / mainClass := Some("org.eloots.eliaods.Main"),
     Compile / scalacOptions ++= Seq("-Wunused:all"),

     nativeImageAgentMerge := true,
     nativeImageInstalled := false,
     nativeImageJvm := "graalvm-java25",
     nativeImageVersion := "25.0.2",
     nativeImageOptions :=
        Seq(
          "--no-fallback",
          "--enable-url-protocols=https",
          "--enable-https",
          "-H:+ReportExceptionStackTraces",
          "-J--sun-misc-unsafe-memory-access=allow",
          s"-H:ConfigurationFileDirectories=${(Compile / resourceDirectory).value}"),

     libraryDependencies ++= Seq(
       "org.scala-lang" %% "toolkit" % "0.7.0",
       "com.github.alexarchambault" %% "case-app" % "2.2.0",
       "org.scala-lang" %% "toolkit" % "0.7.0",
       "com.github.nscala-time" %% "nscala-time" % "3.0.0",
       "org.scala-lang.modules" %% "scala-xml" % "2.4.0",
       "org.scalameta" %% "munit" % "1.3.4" % Test))
