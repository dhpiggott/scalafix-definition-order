inThisBuild(
  List(
    organization := "io.github.dhpiggott",
    homepage := Some(
      uri("https://github.com/dhpiggott/scalafix-definition-order")
    ),
    licenses := List(License.Apache2),
    developers := List(
      Developer(
        "dhpiggott",
        "David Piggott",
        "david@piggott.me.uk",
        uri("https://github.com/dhpiggott")
      )
    ),
    scalaVersion := scala213,
    // 0.x releases may break their API in any minor version, and from 1.0
    // only in a major one, which is what lets sbt tell a consumer whether two
    // versions it is asked to evict between are compatible.
    versionScheme := Some("early-semver"),
    // Compile against declared dependencies only (and the Scala library), so
    // code that uses a library only reachable through another one fails to
    // compile until it is declared. Runtime classpaths are unaffected.
    dependencyMode := DependencyMode.Direct
  )
)

lazy val scala212 = _root_.scalafix.sbt.BuildInfo.scala212

lazy val scala213 = _root_.scalafix.sbt.BuildInfo.scala213

lazy val scala3 = "3.10.0"

// Lets the Scala 2.13 sources use what Scala 3 syntax 2.13 accepts, such as
// `import a.*` and `import a.{b as c}`. Scala 3 itself rejects the flag, so
// it goes on the 2.13 projects only. It also turns Scala 3 migration
// warnings into errors, and one of them fires on ordinary scalameta code:
// scalameta's extension methods (`tree.collect`, `input.syntax`) are found
// through a package prefix, which Scala 3 no longer searches. That only
// matters if the rule is ever compiled with Scala 3, and the fix would be
// importing scalameta internals by name, so that one warning is silenced.
lazy val scala3Syntax =
  Seq("-Xsource:3", "-Wconf:msg=found in a package prefix:s")

lazy val scalafixVersion = _root_.scalafix.sbt.BuildInfo.scalafixVersion

lazy val scalametaVersion = _root_.scalafix.sbt.BuildInfo.scalametaVersion

// The versions scalafix-core depends on.
lazy val metaconfigVersion = "0.18.7"

lazy val scalatestVersion = "3.2.20"

// The build compiles each project against its declared dependencies only
// (see `dependencyMode`), so the rule declares what scalac needs to compile
// it, not just scalafix-core. scalac needs every library that defines a type
// the rule's code reaches, which for scalameta is each module that its
// `scala.meta` package object draws types from, and on 2.12 metaconfig's
// `deriveSurface` macro also needs the libraries it runs with. scalafix-core
// already depends on all of them, so they are Provided: on the compile
// classpath, but not in the published POM, which still names scalafix-core
// alone and so can't pin a version that a newer scalafix moves past.
lazy val ruleDependencies =
  ("ch.epfl.scala" %% "scalafix-core" % scalafixVersion) +:
    ruleCompileDependencies.map(_ % Provided)

lazy val ruleCompileDependencies = Seq(
  "org.scalameta" %% "scalameta" % scalametaVersion,
  "org.scalameta" %% "common" % scalametaVersion,
  "org.scalameta" %% "common2" % scalametaVersion,
  "org.scalameta" %% "trees" % scalametaVersion,
  "org.scalameta" %% "trees2" % scalametaVersion,
  "org.scalameta" %% "parsers" % scalametaVersion,
  "org.scalameta" %% "io" % scalametaVersion,
  "org.scalameta" %% "metaconfig-core" % metaconfigVersion,
  "org.scalameta" %% "metaconfig-typesafe-config" % metaconfigVersion,
  "org.scalameta" %% "metaconfig-pprint" % metaconfigVersion,
  "com.lihaoyi" %% "fansi" % "0.5.1",
  "com.lihaoyi" %% "sourcecode" % "0.4.6",
  "org.scala-lang.modules" %% "scala-collection-compat" % "2.14.0"
)

// Nothing to publish or check at the root, which only aggregates.
lazy val root = project
  .in(file("."))
  .aggregate(rules, input, output, tests)
  .settings(publish / skip := true)

// The rule. Scalafix loads a rule built for the Scala 2 version of the project
// it runs on (a Scala 3 project gets the 2.13 build), so it is published for
// 2.12 as well, for builds such as sbt 1 plugins.
lazy val rules = project
  .settings(
    moduleName := "scalafix-definition-order",
    crossScalaVersions := List(scala213, scala212),
    libraryDependencies ++= ruleDependencies,
    scalacOptions ++= scala3Syntax
  )

// The test fixtures: each file under input is compiled with SemanticDB, run
// through the rule, and compared with the file of the same name under output,
// or, where there is none, expected to come out unchanged with exactly the
// diagnostics its `// assert:` comments name. They are written out of order
// and to trip warnings, so scalafmt (see .scalafmt.conf) and sbt-tpolecat's
// fatal warnings stay off them.
lazy val input = project
  .settings(
    scalaVersion := scala3,
    semanticdbEnabled := true,
    // From sbt 2.1 a project's classpath holds its jar rather than its classes
    // directory, so the SemanticDB the testkit reads has to be in the jar.
    semanticdbIncludeInJar := true,
    scalacOptions ~= (_.filterNot(Set("-Werror", "-Xfatal-warnings"))),
    publish / skip := true
  )

lazy val output = project
  .settings(
    scalaVersion := scala3,
    scalacOptions ~= (_.filterNot(Set("-Werror", "-Xfatal-warnings"))),
    publish / skip := true
  )

lazy val tests = project
  .enablePlugins(ScalafixTestkitPlugin)
  .dependsOn(rules)
  .settings(
    publish / skip := true,
    // The testkit is built against the compiler itself, so it's published once
    // per full Scala version (scalafix-testkit_2.13.18) rather than per binary
    // version (_2.13), and has to be asked for that way. The suites also use
    // metaconfig, and scalatest through the testkit, so those are declared too.
    libraryDependencies ++= (ruleCompileDependencies ++ Seq(
      ("ch.epfl.scala" % "scalafix-testkit" % scalafixVersion)
        .cross(CrossVersion.full),
      "ch.epfl.scala" %% "scalafix-core" % scalafixVersion,
      "org.scalatest" %% "scalatest-funsuite" % scalatestVersion,
      "org.scalatest" %% "scalatest-core" % scalatestVersion,
      "org.scalatest" % "scalatest-compatible" % scalatestVersion,
      "org.scalactic" %% "scalactic" % scalatestVersion
    )).map(_ % Test),
    scalafixTestkitOutputSourceDirectories :=
      (output / Compile / unmanagedSourceDirectories).value,
    scalafixTestkitInputSourceDirectories :=
      (input / Compile / unmanagedSourceDirectories).value,
    scalafixTestkitInputClasspath :=
      (input / Compile / fullClasspath).value,
    scalafixTestkitInputScalacOptions :=
      (input / Compile / scalacOptions).value,
    scalafixTestkitInputScalaVersion :=
      (input / Compile / scalaVersion).value
  )

// The rule's own sources, compiled a second time with SemanticDB so the rule
// can be run over them. Scalafix can't load a rule into the project that
// compiles it, but it can load one from another project in the build. That's
// what `rules % ScalafixConfig` does: sbt-scalafix gives every project a
// ScalafixConfig configuration whose classpath is where scalafix looks for
// rules, and `% ScalafixConfig` puts the compiled `rules` project on that
// classpath instead of on this project's Compile classpath. So this project
// borrows `rules`' sources rather than having any of its own, and
// `dogfood/scalafix` checks them with the rule as it stands in the checkout,
// compiling `rules` first if it has changed.
lazy val dogfood = project
  .dependsOn(rules % ScalafixConfig)
  .settings(
    publish / skip := true,
    semanticdbEnabled := true,
    // As for input: under sbt 2.1 scalafix finds the SemanticDB in the jar.
    semanticdbIncludeInJar := true,
    libraryDependencies ++= ruleDependencies,
    scalacOptions ++= scala3Syntax,
    Compile / unmanagedSourceDirectories :=
      (rules / Compile / unmanagedSourceDirectories).value
  )
