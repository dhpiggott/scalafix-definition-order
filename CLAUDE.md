# CLAUDE.md

`README.md` describes the rule for its users: the order, the opt-out, the
configuration and the limits. Read it first. This file only adds what matters
when working on the rule itself.

## Layout and checks

- `rules/` is the rule, cross-built for Scala 2.13 and 2.12, because scalafix
  loads the build matching the project it runs on (2.13 for Scala 3). `input/` and `output/` are the testkit fixtures (Scala 3), and
  `tests/` runs them. CI runs
  `sbt "scalafmtCheckAll; scalafmtSbtCheck; +rules/compile; tests/testFull; dogfood/scalafix --check DefinitionOrder"`
  on Linux, so a cloud session can run it too. Maven Central sometimes answers a
  cold dependency download there with HTTP 429; retrying after a pause gets
  through, because what did download stays cached. The workflows all take
  their JDK from `.java-version`. It only affects the build: scalac emits Java
  8 bytecode either way, so the published rule loads on any JDK from 8 up.
- The build sets `dependencyMode := DependencyMode.Direct`, so each project
  compiles against its declared dependencies only. A "missing from the
  classpath" or "not found" error after an import or a version bump usually
  means a library needs declaring: `ruleCompileDependencies` for the rule
  (Provided, so the published POM still names only scalafix-core), the
  `tests` list for the suites. Those versions track what scalafix-core and
  scalafix-testkit depend on, so move them with a scalafix bump.
- Every behaviour change comes with a fixture: an input headed
  `rule = DefinitionOrder`, plus an output of the same name unless the rule must
  leave the input unchanged, in which case its `// assert: DefinitionOrder`
  comments name the diagnostics it reports. The fixtures are excluded from
  scalafmt, because formatting one would change what it tests. The one
  exception is configuration that fails to load, where the rule never runs:
  `DefinitionOrderConfigSuite` tests the decoder on its own.
  `ExportedGivens` has no output either: the rule has to fail on it, and
  `DefinitionOrderSuite` checks the error.
- The rule is run on its own sources. Scalafix can't load a rule into the
  project that compiles it, so `dogfood` compiles `rules`' sources a second time
  and loads the rule from `rules` (`rules % ScalafixConfig`). After changing the
  rule's sources, `sbt "dogfood/scalafix DefinitionOrder" scalafmtAll` puts them
  back in order. One run settles them; if a second run moves anything, that's
  a bug in the rule (the first bug dogfooding found was exactly that).
- When the order itself changes, change the README's description of it in the
  same pull request. The header comment in `DefinitionOrder.scala` summarises
  it too.

## Trying it on other projects

`trial.yml` builds the rule, runs it over each project in its matrix with
`.github/scripts/trial.sh`, prints the rewrite and the diagnostics, and checks
that the result still compiles. It runs when dispatched by hand, and as a gate
before every publish in `release.yml`, which it fails only if the rule
doesn't run on a project, or the rewrite breaks one that compiled before it. After a change to the order,
dispatch it and read the diffs it prints. Add a project to the
matrix rather than passing one in, so everything it runs is named in a commit.

## Releasing

`release.yml` runs `sbt ci-release`. A `v*` tag publishes that version to Maven
Central, and every push to `main` publishes a snapshot. The signing
key and Central token are secrets in the `release` environment, which only
`main` and `v*` tags can use. A cloud session can't push tags, so the maintainer
creates the tag and the GitHub release.

## Pull requests

`main` takes squash merges only, and `Build` must pass. Pull requests from
Dependabot and Scala Steward are merged by Mergify once `Build` passes.
