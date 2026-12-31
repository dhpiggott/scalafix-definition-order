package io.github.dhpiggott.scalafix

import scala.meta.*

import scalafix.v1.*

// What the rule orders, read from the tree: the scopes of a file, the
// definitions in each, and the items they are ordered as. SemanticDB adds
// only the symbols of what they define, and the names the compiler gives
// anonymous givens (see `Synthetics.givenNamesIn`).
private[scalafix] object Scopes {

  def covers(stat: Stat, offset: Int): Boolean =
    stat.pos.start <= offset && offset < stat.pos.end

  // The runs of enum cases in a scope: cases written one after another,
  // with nothing but whitespace and comments between them. Maps the position
  // where each case starts to the position where its run starts. No two
  // statements start at the same position, so that identifies both.
  def enumCaseRuns(stats: List[Stat]): Map[Int, Int] = {
    val (runs, _) =
      stats.foldLeft((Map.empty[Int, Int], Option.empty[Int])) {
        case ((runs, run), stat) =>
          if (!isEnumCase(stat)) (runs, None)
          else {
            val start = run.getOrElse(stat.pos.start)
            (runs + (stat.pos.start -> start), Some(start))
          }
      }
    runs
  }

  def isEnumCase(stat: Stat): Boolean = stat match {
    case _: Defn.EnumCase | _: Defn.RepeatedEnumCase => true
    case _                                           => false
  }

  // An abstract member: a `def`, `val`, `var`, `type` or `given` with no
  // body, or an extension block whose methods all have none.
  def isDeclaration(stat: Stat): Boolean = stat match {
    case _: Decl                   => true
    case defn: Defn.ExtensionGroup =>
      extensionMembers(defn).forall(isDeclaration)
    case _ => false
  }

  // A statement in a scope that defines something, with the names it
  // defines and their symbols: one name for most, several for a pattern
  // `val (a, b) = ...`, an extension block or `case A, B`. A statement that
  // defines nothing, such as an import or an expression, isn't a member.
  // Members are grouped into items.
  final case class Member(
      stat: Stat,
      names: List[String],
      symbols: List[Symbol]
  )

  // Offsets into the file, end exclusive.
  final case class Span(start: Int, end: Int) {
    def encloses(other: Span): Boolean =
      start <= other.start && other.end <= end

    def overlaps(other: Span): Boolean = start < other.end && other.start < end
  }

  // Where a definition can be seen from, widest first. A qualified
  // modifier, such as `private[pkg]`, is the same tier as a bare one.
  sealed abstract class Visibility(val rank: Int)

  object Visibility {
    // Kept widest first, as they rank, rather than by name.
    // scalafix:off DefinitionOrder
    case object Public extends Visibility(0)
    case object Protected extends Visibility(1)
    case object Private extends Visibility(2)
    // scalafix:on DefinitionOrder

    implicit val ordering: Ordering[Visibility] = Ordering.by(_.rank)
  }

  // How whatever the uses leave open is ordered: public, then protected,
  // then private, then by name, then by source text, which tells overloads
  // apart.
  final case class SortKey(
      visibility: Visibility,
      name: String,
      source: String
  )

  object SortKey {
    implicit val ordering: Ordering[SortKey] =
      Ordering.by(key => (key.visibility, key.name, key.source))
  }

  // What the rule moves as one: a definition, a class or trait with its
  // companion, everything in one kept range, or one run of enum cases.
  final case class Item(
      stats: List[Stat],
      kept: Option[Span],
      key: SortKey,
      isType: Boolean,
      isDeclaration: Boolean,
      isStrict: Boolean,
      isEnumCases: Boolean,
      symbols: Set[Symbol]
  ) {
    // Whether the whole item stays where it is written, as one block: a kept
    // range, or a run of enum cases, whose ordinals follow their written
    // order.
    def isAnchoredWhole: Boolean = kept.isDefined || isEnumCases
  }

  // An item's index in its scope's `items`. Orders, edges and phases (see
  // `CanonicalOrder.orderOf`) are made of these; most of the other Ints are
  // offsets into the file.
  type ItemId = Int

  // A scope's items, and the order they go in (their ids, top to bottom).
  final case class Ordered(items: Vector[Item], order: List[ItemId])

  // Whether the members are already written in the canonical order.
  def isInOrder(members: List[Member], ordered: Ordered): Boolean = {
    val canonical = ordered.order.flatMap(ordered.items(_).stats)
    canonical.map(_.pos.start) == members.map(_.stat.pos.start)
  }

  def isStrict(stat: Stat): Boolean = stat match {
    case defn: Defn.Val => !defn.mods.exists(_.isInstanceOf[Mod.Lazy])
    case _: Defn.Var    => true
    case _              => false
  }

  def isType(stat: Stat): Boolean = stat match {
    case _: Defn.Type | _: Decl.Type => true
    case _                           => isClassLike(stat)
  }

  // Only a class, trait or enum body is a `classBody`, which puts its
  // declarations and fields first: they are its contract and each instance's
  // state. The strict vals of an object, an extension block or a file's top
  // level are constants, placed by their uses like a `def`.
  final case class Scope(stats: List[Stat], classBody: Boolean)

  // An anonymous given's name is empty in the tree, so it takes the one the
  // compiler gives it (see `Synthetics.givenNamesIn`). One whose name can't
  // be found defines nothing the rule can see, and stays a statement it
  // can't move.
  def membersOf(scope: Scope)(implicit
      doc: SemanticDocument
  ): List[Member] = {
    val named = scope.stats.map(stat => stat -> namedMember(stat))
    val symbols = named.flatMap { case (_, member) =>
      member.toList.flatMap(_.symbols)
    }
    val anonymous =
      if (!scope.stats.exists(isAnonymousGiven))
        Map.empty[Stat, Synthetics.GivenName]
      else Synthetics.givenNamesIn(scope.stats, symbols.toSet)
    named.flatMap { case (stat, member) =>
      member.orElse(anonymous.get(stat).map { name =>
        Member(stat, List(name.value), name.symbols)
      })
    }
  }

  def namedMember(stat: Stat)(implicit
      doc: SemanticDocument
  ): Option[Member] = {
    val names = definedNames(stat)
    if (names.isEmpty) None
    else
      Some(
        Member(
          stat = stat,
          names = names.map(_.value),
          symbols = names.flatMap { name =>
            if (isClassLike(stat)) withCompanion(name.symbol)
            else List(name.symbol)
          }
        )
      )
  }

  // The names written in the source that a statement defines, or none if it
  // isn't a definition, such as an import or an expression, or is an
  // anonymous given, whose name is empty.
  //
  // A `val` or `var` has patterns (`pats`) on its left rather than a name:
  // `val a, b = 0` has two, and `val (x, y) = pair` one, which binds two
  // names. Everything else is a scalameta `Member`, except a given, which is
  // a `GivenLike`. The guard leaves out members that aren't definitions, such
  // as a package.
  private def definedNames(stat: Stat): List[Name] = {
    val names = stat match {
      case defn: Defn.ExtensionGroup   => extensionNames(defn)
      case defn: Defn.RepeatedEnumCase => defn.cases
      case withPats: Tree.WithPats     => withPats.pats.flatMap(patternNames)
      case defn: Stat.GivenLike        => List(defn.name)
      case defn: scala.meta.Member if defn.is[Defn] || defn.is[Decl] =>
        List(defn.name)
      case _ => Nil
    }
    names.filter(_.value.nonEmpty)
  }

  // An extension's methods can be abstract, in a trait.
  private def extensionNames(defn: Defn.ExtensionGroup): List[Name] =
    extensionMembers(defn).flatMap {
      case member: Defn.Def => List(member.name)
      case member: Decl.Def => List(member.name)
      case _                => Nil
    }

  // `Pat.Var` is the only pattern that binds a name; `collect` finds it
  // inside the others, such as a tuple, `x @ ...` or `x: T`.
  private def patternNames(pat: Pat): List[Name] =
    pat.collect { case Pat.Var(name) => name }

  // A class, trait or enum with no companion written out still has one in
  // SemanticDB, and it is what `Type(...)` and `Type.Case` resolve to. A
  // type alias has none, and an object of the same name is its own item.
  private def withCompanion(symbol: Symbol): List[Symbol] =
    List(symbol, Symbol(symbol.value.stripSuffix("#") + "."))

  def isAnonymousGiven(stat: Stat): Boolean = stat match {
    case defn: Defn.Given      => defn.name.value.isEmpty
    case defn: Defn.GivenAlias => defn.name.value.isEmpty
    case decl: Decl.Given      => decl.name.value.isEmpty
    case _                     => false
  }

  def nested(stat: Stat): Option[Scope] = {
    val stats = stat match {
      case defn: Defn.ExtensionGroup => extensionMembers(defn)
      // The tree's own list, not a copy such as `toList.flatMap` would build:
      // `CanonicalOrder.orders` looks scopes up by reference, so a copy would
      // never be found there.
      case _ => templateOf(stat).fold(List.empty[Stat])(_.body.stats)
    }
    Some(Scope(stats, classBody = isClassLike(stat)))
      .filter(_.stats.nonEmpty)
  }

  // `extension (x: Int) def double = x * 2` has the one method as its body.
  // With several methods, indented or in braces, scalameta holds them in a
  // block, which is a `Term` (its type for expressions) like any other.
  private def extensionMembers(defn: Defn.ExtensionGroup): List[Stat] =
    defn.body match {
      case block: Term.Block => block.stats
      case stat              => List(stat)
    }

  def templateOf(stat: Stat): Option[Template] = stat match {
    case defn: Defn.Object => Some(defn.templ)
    case defn: Defn.Class  => Some(defn.templ)
    case defn: Defn.Trait  => Some(defn.templ)
    case defn: Defn.Enum   => Some(defn.templ)
    case _                 => None
  }

  // A class, trait or enum: what has instances, fields, and a companion in
  // SemanticDB even when none is written out.
  def isClassLike(stat: Stat): Boolean = stat match {
    case _: Defn.Class | _: Defn.Trait | _: Defn.Enum => true
    case _                                            => false
  }

  def scopes(tree: Tree): List[Scope] = tree match {
    case source: Source => scopesIn(source.stats)
    case pkg: Pkg       => scopesIn(pkg.body.stats)
    case _              => Nil
  }

  private def scopesIn(stats: List[Stat]): List[Scope] = {
    val (packages, members) = stats.partition(_.isInstanceOf[Pkg])
    Scope(members, classBody = false) :: packages.flatMap(scopes)
  }

  def visibilityOf(stat: Stat): Visibility =
    modsOf(stat)
      .collectFirst {
        case _: Mod.Private   => Visibility.Private
        case _: Mod.Protected => Visibility.Protected
      }
      .getOrElse(Visibility.Public)

  // Every definition with modifiers is a `Stat.WithMods`, so this needs no
  // list of kinds that a new one could be missing from. Only a statement
  // that can't take modifiers, such as an import or an expression, has none.
  private def modsOf(stat: Stat): List[Mod] = stat match {
    case withMods: Stat.WithMods => withMods.mods
    case _                       => Nil
  }
}
