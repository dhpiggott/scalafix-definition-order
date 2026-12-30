# scalafix-definition-order

A [Scalafix](https://scalacenter.github.io/scalafix/) rule that puts the
definitions in each scope of a Scala file into one canonical order, and moves
them there for you. It follows the "newspaper" layout from chapter 5 of *Clean
Code*: a file reads from top to bottom, starting at its entry points and ending
at its smallest helpers. It reads from the bottom up too: since what a function
calls sits below it, reading upwards you meet each helper before anything
that calls it.

The order is worked out from the code alone, so it never matters what order the
definitions were written in. `scalafix DefinitionOrder` rewrites a file into
that order, and `scalafix --check DefinitionOrder` fails if a file isn't in it.

## Example

This file is in the rule's order, and the comments say why each definition is
where it is. Shuffle the definitions and the rule puts them back.

```scala
// A type goes immediately above the first definition that names it.
final case class Order(prices: List[Double])

// Nothing here uses checkout, so it is the entry point.
def checkout(order: Order): Double = subtotal(order) + shipping(order)

// Helpers follow in the order their caller mentions them.
def subtotal(order: Order): Double = round(order.prices.sum)

def shipping(order: Order): Double = round(order.prices.size * 1.5)

// A shared helper goes below the last of its callers.
def round(amount: Double): Double = math.rint(amount * 100) / 100
```

## Installation

The rule is a semantic rule, so SemanticDB has to be enabled. With
[sbt-scalafix](https://scalacenter.github.io/scalafix/docs/users/installation.html):

```scala
// build.sbt
ThisBuild / semanticdbEnabled := true
ThisBuild / scalafixDependencies +=
  "io.github.dhpiggott" %% "scalafix-definition-order" % "<version>"
```

```hocon
# .scalafix.conf
rules = [DefinitionOrder]
```

Then `sbt scalafixAll` rewrites your sources, and `sbt "scalafixAll --check"`
fails the build on anything out of place.

The rule is published for Scala 2.12 and 2.13, and sbt-scalafix picks the one
that matches your project (a Scala 3 project gets the 2.13 build), so the same
two lines work for all three.

The tests are Scala 3 sources, including the fewer-braces syntax. The rule's
own sources are Scala 2.13, and CI checks them with the rule, but no test
covers Scala 2.13 on its own. Nor does any cover Scala 2.12: what does is a
run over an sbt 1 plugin's sources, sbt-ci-release, before every release.

## The order

A scope is a file's top level, or the body of one object, class, trait, enum or
extension block. Each scope has exactly one order:

- **A term goes below everything in its scope that uses it**, as soon as all of
  them have been placed. The rule walks depth first from each root, visiting
  what a definition uses in the order its body first mentions it, reading a
  class or object body in the order the rule puts it in. Terms are
  `def`s, `val`s, `var`s, `object`s and extension blocks. A helper with several
  callers sits below the last of them.
- **A type goes immediately above the first definition that names it.** Types
  are classes, traits, enums and type aliases. A class and its companion object
  are one definition, with the class first.
- **A subtype goes below the type it extends**, when both are in the same
  scope, even where the supertype's body names it, as a sealed type's often
  does. Naming a subtype doesn't put it above the supertype; it goes below,
  as a term would, so a hierarchy reads from the top.
- **Initialisation order beats all three.** Top-level and object `val`s initialise
  in file order, so a strict `val` that an initialiser reads goes immediately
  above that initialiser. That holds whether the initialiser reads it directly
  or through what it runs, even where this puts the `val` above a `def` that
  uses it. What an initialiser runs includes the `def`s it calls, the body of a
  class it constructs, and the companion object it touches. A type it only names
  runs nothing.
- **Whatever the uses leave open goes public, then protected, then private,
  then by name.**
  That covers a scope's roots (entry points, and siblings that share no use) and
  the members of a cycle that no root leads into. A qualified modifier, such as
  `private[pkg]`, counts the same as a bare one, and overloads that share a
  name are ordered by their source text, so the result never depends on the
  order they were written in. An anonymous `given` goes by the name the
  compiler gives it, such as `given_Show_Int` for `given Show[Int]`, which
  every Scala 3 release so far gives alike.
- **A class, trait or enum body puts its declarations first, then its fields**
  (strict `val`s and `var`s), then everything else. A declaration is an
  abstract member, a `def`, `val`, `var`, `type` or `given` with no body, so a
  trait reads as its contract first. Each part is ordered as above.
- **An enum's cases stay where they are, and the rest of its body goes below
  them.** A case's ordinal is its place in the order the cases are written,
  so the rule never moves one. Each run of cases written together stays
  put as a block, and the enum's other members move below the last run,
  in the order above. Cases split into several runs stay split.

## How this relates to *Clean Code*

The order follows the vertical formatting rules in chapter 5 of *Clean Code*,
with some decisions of its own where the chapter is silent or Scala doesn't
allow it.

What it takes from the chapter:

- **The newspaper metaphor and vertical ordering.** High-level code comes
  first and detail further down, so a function that is called sits below the
  one that calls it. The depth-first walk puts definitions in the order the
  chapter's own examples use.
- **Dependent functions.** The chapter says "the caller should be above the
  callee, if at all possible". This rule makes that mandatory.
- **Instance variables at the top of the class.** This is the "fields first"
  rule. Declarations go above them: they use nothing, and they are what the
  rest of the class, and every subclass, is written against.
- **Team rules.** There is exactly one order, so there is nothing to agree on
  or argue about in review.

Where it goes its own way:

- **Shared helpers.** The chapter wants a callee close to its caller, but says
  nothing about a function with several callers. This rule puts it below the
  last of them, which can leave it some way from the first.
- **Conceptual affinity.** The chapter groups related functions that don't
  call each other, such as a family of overloads. Nothing in the code tells the
  rule they are related, so it orders them by visibility, then by name. Wrap them in `scalafix:off` to keep a grouping like that.
- **Initialisation order.** A strict `val` must come before anything that
  reads it while initialising, even when that puts it above a `def` that uses
  it. This is how Scala works, not a style choice, and the chapter doesn't
  cover it.
- **Types.** A type goes immediately above the first definition that names it.
  The chapter doesn't say where types go. This is the closest match to its
  advice to declare a variable close to where it is used. A subtype is the
  exception: it goes below its supertype, so the abstraction comes before
  what implements it, which is the chapter's general to specific.

Vertical openness, vertical density and horizontal formatting, the rest of the
chapter, are a formatter's job.

## Comments

A comment moves with the definition directly below it, as long as no blank line
separates them. So does a trailing comment on the definition's last line, and
a Scala 3 `end` marker closing the definition, with any comment trailing that. A
comment that covers several definitions moves with the first of them only, so
word it to stand on its own.

In two cases the rule can't rewrite a scope safely, so it reports the scope as
out of order and leaves it for you to fix by hand:

- **Something that isn't a definition sits between two definitions**, such as
  a comment with a blank line below it, or an expression. The rule doesn't
  know which definition it belongs with, so it has nowhere to move it to.
  An anonymous `given` counts as one too in the rare case that the rule
  can't find the name the compiler gave it.
- **Two definitions that each contain a `scalafix:off` range or a
  `scalafix:ok` comment have to swap places.** Scalafix discards any edit
  inside one of those, so a definition holding one, such as an object with a
  range in its body, stays where it is and the rest of its scope is arranged
  around it, as with a range of its own (see below). Two of them can't both
  stay put and change places. Nor can one of them and an enum's cases, which
  stay put too.

## Keeping an order the code can't express

Wrap definitions in `// scalafix:off DefinitionOrder` …
`// scalafix:on DefinitionOrder` to keep them in their written order, for
example log levels listed from most to least severe:

```scala
object Log:
  // Most to least severe, which no use between them says.
  // scalafix:off DefinitionOrder
  def error(message: String): Unit = ...
  def warn(message: String): Unit = ...
  def info(message: String): Unit = ...
  // scalafix:on DefinitionOrder
```

The definitions between the two comments are ordered as one item, and the rest
of the scope is arranged around them. Scalafix drops any patch inside such a
range, so the rule only ever edits either side of it. Add a comment saying why,
since the rule can't.

Being one item means the range is placed as a whole. Anything that uses any of
its definitions counts as using the range, so the range goes below all of
them. Anything any of its definitions uses goes below the range, even if only
one of them uses it. So if one definition in a range would belong near the top
of the scope and another near the bottom, the range keeps them together and
lands where the whole group fits, which may suit neither. Keep a range to a
small run that belongs together, and use two ranges for definitions that don't.

Where the range sits in the file doesn't change, so the other definitions move
around it instead. The same goes for a definition with a range inside it, such
as an object whose body holds one: the rule orders its body on either side of
the range, but never moves the definition itself. If it is a class or its
companion, the other half still moves, to directly above or below it, class
first. When both halves hold a range, neither moves, but anything written
between them still moves out. Whatever comes before the range in the order fills the space above it,
and the rest fills the space below, so how many definitions sit on each side
can change from how they were written.

## Configuration

```hocon
# Regexes matched against each file's path. A matching file is left alone.
DefinitionOrder.exclude = ["src/main/scala/vendored/", "/Generated\\.scala$"]
```

That is the only setting. A key the rule doesn't know, such as a misspelt
`exclud`, fails the run rather than being ignored.

## Limitations

- The rule only sees uses that SemanticDB records. That includes what the
  compiler fills in, read from SemanticDB's synthetics, so a `given` passed as
  a context argument counts as used where it is passed. One gap: in Scala
  2.13, SemanticDB doesn't record an implicit argument passed to a macro, such
  as the `Surface` that metaconfig's `deriveDecoder` takes, so the rule can't
  see that use.
- A use from another scope doesn't count. Initialisation order across scopes is
  still yours to watch.

## Development

The tests use
[scalafix-testkit](https://scalacenter.github.io/scalafix/docs/developers/setup.html).
Every file under `input/` (headed `rule = DefinitionOrder`) is compiled with
SemanticDB, run through the rule, and compared with the file of the same name
under `output/`. An input with no output file must come out unchanged, with
exactly the diagnostics its `// assert: DefinitionOrder` comments name.

```
sbt tests/test
```

### What upstream changes would simplify

Some of the rule's code works around what Scalafix and scalameta don't offer
yet. These changes would let it go, most useful first:

- **A Scalafix patch that moves text.** Scalafix drops any edit that touches a
  `scalafix:off` range or a `scalafix:ok` line, and moving a definition is an
  edit, so a definition holding one stays where it is and the rest of its
  scope is arranged around it. A move that Scalafix carried out without
  editing the moved text would remove most of that, and would let two such
  definitions swap places, which the rule can't do now.
- **Scalafix's suppressions as an API.** Scalafix's own reading of
  `scalafix:off`, `scalafix:on` and `scalafix:ok` is internal, so the rule
  reads those comments itself. Reading them from Scalafix would remove that
  code and guarantee the two never disagree.
- **A Scalafix patch that replaces a range of the file.** Patches replace whole
  tokens or trees, so the rule turns each edit, which is a span of text, into
  token patches, and fails if one doesn't start on a token boundary.
- **Exhaustive matches over scalameta's trees.** scalameta's quasiquote
  placeholders are private subtypes of `Defn` and `Decl`, so a match over
  every kind still needs a wildcard case, and the compiler can't say when a
  new kind is added.

## Licence

[Apache 2.0](LICENSE).
