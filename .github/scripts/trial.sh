#!/usr/bin/env bash
# Runs the rule, as built from this checkout, over another project's sources
# and prints what it changed and whether the result still compiles. Takes the
# project as owner/name. Used by trial.yml.
set -uo pipefail

repo=$1
# A fixed version that Maven Central can never serve, so the target build can
# only resolve the rule just published locally. It also needs no tag history
# or extra sbt run to work out, as sbt-dynver's version would.
version=0.0.0-trial
here=$(pwd)

# `+` publishes every Scala version the rule is built for, so a 2.12 project
# finds one too.
sbt --batch --no-colors "set ThisBuild / version := \"$version\"; +rules/publishLocal" ||
  exit 1

git clone --quiet --depth 1 "https://github.com/$repo" "$RUNNER_TEMP/target"
cd "$RUNNER_TEMP/target" || exit 1

# sbt-scalafix is published for sbt 1 and sbt 2 alike, so the project keeps
# whichever it uses.
echo 'addSbtPlugin("ch.epfl.scala" % "sbt-scalafix" % "0.14.10")' >> project/plugins.sbt
echo 'rules = [DefinitionOrder]' > .scalafix.conf

# `set every` reaches projects that turn SemanticDB off themselves. Every sbt
# run with a `set` in it is one `;`-separated argument, here and above,
# because under sbt 2 a `set` given as its own argument also swallows the
# arguments after it. sbt 2 puts each project's jar, not its classes
# directory, on the classpath scalafix searches, and leaves the SemanticDB
# files out of that jar, so scalafix finds none ("SemanticDB not found")
# unless they're put in it.
semanticdb="set every semanticdbEnabled := true; set every semanticdbIncludeInJar := true"
rule="set ThisBuild / scalafixDependencies += \"io.github.dhpiggott\" %% \"scalafix-definition-order\" % \"$version\""

# Whether the project compiles as cloned, under this JDK and with SemanticDB
# on. A project that doesn't can't show the rule breaking it. log4cats is one:
# its slf4j tests fail on a javac warning under -Werror, in a Java source the
# rule never touches.
echo "::group::compile before the rewrite"
sbt --batch --no-colors "$semanticdb; Test/compile" 2>&1 | tail -40
baseline=${PIPESTATUS[0]}
echo "::endgroup::"

# One task at a time. A cross-built project's platforms (ox's JVM and Native,
# say) compile the same shared source files, and each keeps its own SemanticDB
# for them, which records a hash of the text it was made from. Run side by
# side, scalafix on one platform can read a shared file halfway through
# another platform rewriting it, and fail with an UnexpectedError (as ox's
# local.scala and ChannelClosed.scala did). Run one after another, the first
# platform rewrites the file and finishes; the next finds the text no longer
# matches its SemanticDB's hash, so it skips the file with a
# StaleSemanticdbError, which is harmless here and tolerated below.
serial="set Global / concurrentRestrictions += Tags.limitAll(1)"

# sbt 2 colours its output even with --no-colors on GitHub's runners, so the
# log is stripped of escape codes before anything below greps it for lines
# that start with `[error]`.
echo "::group::scalafixAll"
sbt --batch --no-colors "$semanticdb; $rule; $serial; scalafixAll" 2>&1 |
  tee "$here/scalafix-raw.log"
fixed=${PIPESTATUS[0]}
sed -E 's/\x1b\[[0-9;]*[A-Za-z]//g' "$here/scalafix-raw.log" > "$here/scalafix.log"
echo "::endgroup::"

# scalafixAll fails whenever the rule reports a scope it can't rewrite
# (LinterError), and on a cross-built project's second and third platforms,
# whose shared sources the first one has already rewritten
# (StaleSemanticdbError). Any other failure means the rule didn't run where
# it should have, such as when its artifact couldn't be fetched, which would
# otherwise pass as a project with nothing to change.
ran=$(grep -c 'Running scalafix on' "$here/scalafix.log")
unexpected=$(grep -E '^\[error\] \([^)]*scalafix[^)]*\) ' "$here/scalafix.log" |
  grep -vE 'ScalafixFailed:( (StaleSemanticdbError|LinterError))+$')

# Wide enough that git never shortens a path to `...`, so the list can be
# compared between runs.
git diff --stat=1000 -- . ':!project' ':!.scalafix.conf' > "$here/stat.txt"
git diff -- . ':!project' ':!.scalafix.conf' > "$here/diff.patch"

echo "::group::compile after the rewrite"
# The check doesn't need SemanticDB, but leaving it on keeps the compiler
# options the same as the runs before it, so sbt recompiles only what was
# rewritten instead of the whole build.
sbt --batch --no-colors "$semanticdb; Test/compile" 2>&1 | tail -40
compiled=${PIPESTATUS[0]}
echo "::endgroup::"

{
  echo "## $repo"
  echo
  echo "- compile before rewrite exit: $baseline"
  echo "- scalafixAll exit: $fixed"
  echo "- scalafix runs: $ran"
  echo "- compile after rewrite exit: $compiled"
  echo "- diagnostics: $(grep -c 'DefinitionOrder' "$here/scalafix.log")"
  echo
  echo '```'
  tail -n 30 "$here/stat.txt"
  echo '```'
} >> "$GITHUB_STEP_SUMMARY"

echo "::group::diagnostics"
grep -A3 'DefinitionOrder' "$here/scalafix.log" | head -200
echo "::endgroup::"
# Every changed file, in full: the diff below is cut short on a big project,
# and this is what shows two runs changed the same files by the same amounts.
echo "::group::changed files"
cat "$here/stat.txt"
echo "::endgroup::"
echo "::group::diff"
head -n 1500 "$here/diff.patch"
lines=$(wc -l < "$here/diff.patch")
if [[ $lines -gt 1500 ]]; then
  echo "... first 1500 of $lines lines; the whole diff is in this job's artifact."
fi
echo "::endgroup::"

# Fail the job if the rule didn't run, or if the rewrite broke a build that
# compiled before it, so a red matrix entry is a finding to look at.
# scalafixAll's own exit code isn't used, for the reasons above; the summary
# shows it alongside the diagnostics.
if [ "$ran" -eq 0 ] || [ -n "$unexpected" ]; then
  echo "::error::scalafix didn't run on $repo as it should have:"
  printf '%s\n' "$unexpected"
  exit 1
fi
if [ "$baseline" -ne 0 ]; then
  echo "::warning::$repo doesn't compile before the rewrite, so the trial can't tell whether the rule broke it."
  exit 0
fi
[ "$compiled" -eq 0 ]
