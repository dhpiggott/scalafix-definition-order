package io.github.dhpiggott.scalafix

import scala.meta.Defn
import scala.meta.Pkg
import scala.meta.Stat
import scala.meta.Template

import io.github.dhpiggott.scalafix.Scopes.*
import scalafix.v1.*

// What the compiler fills in that the source doesn't spell out, read from
// SemanticDB: uses it inserts, and the names it gives anonymous givens.
private[scalafix] object Synthetics {

  // The name the compiler gives an anonymous given, such as
  // `given_Show_Int` for `given Show[Int] with ...`, and the symbols that
  // carry it: one, or for a given with parameters and a body, a class and
  // the method that makes one, which share the name.
  final case class GivenName(value: String, symbols: List[Symbol])

  // The names of a scope's anonymous givens. They're what an anonymous
  // given is ordered by, and their symbols are how a use of one, which is
  // always inserted (see `inferredUses`), is traced to it. The latest
  // release of every Scala 3 minor version from 3.0 to 3.10 gives the same
  // names, so the order doesn't change with the compiler.
  //
  // An anonymous given's name is invented by the compiler. From Scala 3.1,
  // SemanticDB only records where a symbol is defined if its name is written
  // there, so nothing points from the given to its symbol. So the givens are
  // matched to the symbols by order instead. The scope's owner (the object,
  // class, trait or enum whose body it is, or a file's top-level definitions)
  // declares its members in the order they're written, and its anonymous
  // givens are the ones named `given_...` that no written name defines
  // (`named`). There should be as many of those as there are anonymous givens
  // in the scope, and the nth is then the nth's name.
  //
  // Some valid code breaks that, and the rule fails on it. The known case is
  // an `export` of givens, which adds names to the scope that no given in it
  // accounts for. This is a gap, left open on purpose: one person maintains
  // this rule, and only puts time into what their own projects need. Failing
  // tells anyone who does need it exactly what's missing, where skipping the
  // scope would hide it. Contributions that close it are welcome.
  def givenNamesIn(stats: List[Stat], named: Set[Symbol])(implicit
      doc: SemanticDocument
  ): Map[Stat, GivenName] = {
    val givens = stats.filter(isAnonymousGiven)
    val names = ownerOf(stats).toList.flatMap(givenDeclarations(_, named))
    val matched = givens.zip(names)
    val lineUp = givens.size == names.size && matched.forall {
      case (stat, name) => membersBelongTo(stat, name)
    }
    if (!lineUp) {
      val path = DefinitionOrder.pathOf(doc)
      val line = givens.headOption.fold(1)(_.pos.startLine + 1)
      throw new UnsupportedOperationException(
        "DefinitionOrder can't tell which names the compiler gave the " +
          s"anonymous givens in the scope at $path:$line. This is a gap in " +
          "the rule, which an export of givens in the same scope is known to " +
          "hit. To get past it, name those givens or add the file to " +
          "DefinitionOrder.exclude. Contributions that close the gap are " +
          "welcome: https://github.com/dhpiggott/scalafix-definition-order"
      )
    }
    matched.toMap
  }

  // The symbol that declares a scope's members: the object, class, trait or
  // enum whose body it is. At a file's top level it's the object that Scala 3
  // wraps givens in, along with vals, defs and type aliases, which is named
  // after the file (`Givens$package` for `Givens.scala`).
  private def ownerOf(stats: List[Stat])(implicit
      doc: SemanticDocument
  ): Option[Symbol] =
    stats.headOption.flatMap(_.parent).flatMap {
      case body: Template.Body =>
        body.parent.flatMap(_.parent).collect {
          case defn: Defn.Object => defn.name.symbol
          case defn: Defn.Class  => defn.name.symbol
          case defn: Defn.Trait  => defn.name.symbol
          case defn: Defn.Enum   => defn.name.symbol
          case defn: Pkg.Object  => defn.name.symbol
        }
      case parent =>
        // The object's symbol is its package's symbol, then its own name:
        // `a/shapes/Shapes$package.` for `Shapes.scala` in `package a.shapes`.
        // A file with no package clause is in the empty package.
        val pkg = parent.parent
          .collect { case pkg: Pkg => pkg.ref.symbol }
          .getOrElse(Symbol.EmptyPackage)
        val file = DefinitionOrder.pathOf(doc).split('/').last
        val name = s"${file.stripSuffix(".scala")}$$package"
        val escaped =
          if (isIdentifier(name)) name else "`" + name + "`"
        Some(Symbol(pkg.value + escaped + "."))
    }

  // Whether a name can be written in a symbol as it is, or has to be put in
  // backticks: SemanticDB's rule is Java's.
  private def isIdentifier(name: String): Boolean =
    name.nonEmpty && Character.isJavaIdentifierStart(name.head) &&
      name.tail.forall(Character.isJavaIdentifierPart)

  // The names of the anonymous givens `owner` declares, in the order
  // they're written. A given with parameters and a body, such as
  // `given [A](using Show[A]): Show[List[A]] with ...`, declares two things
  // with the same name: a class, and the method that makes an instance of it.
  private def givenDeclarations(owner: Symbol, named: Set[Symbol])(implicit
      doc: SemanticDocument
  ): List[GivenName] = {
    val declarations = owner.info.map(_.signature).toList.flatMap {
      case signature: ClassSignature => signature.declarations
      case _                         => Nil
    }
    val synthesised = declarations.filter { info =>
      info.displayName.startsWith("given_") && !named(info.symbol)
    }
    val byName = synthesised.groupBy(_.displayName)
    synthesised.map(_.displayName).distinct.map { name =>
      GivenName(name, byName(name).map(_.symbol))
    }
  }

  // Checks that a given was matched with the right name, using the members
  // written in its body. The given's own name isn't in the source, but its
  // members' names are, so SemanticDB says which given each belongs to: `show`
  // in `given Show[Int] with ...` belongs to `given_Show_Int`. A given with no
  // named members in its body passes too.
  private def membersBelongTo(stat: Stat, name: GivenName)(implicit
      doc: SemanticDocument
  ): Boolean = stat match {
    case defn: Defn.Given =>
      defn.templ.body.stats
        .flatMap(namedMember)
        .flatMap(_.symbols)
        .filterNot(_.isNone)
        .forall(symbol => name.symbols.contains(symbol.owner))
    // `given Show[Int] = ...` (a `Defn.GivenAlias`) or an abstract
    // `given Show[Int]` (a `Decl.Given`): there are no members to check, so
    // the match rests on the order alone.
    case _ => true
  }

  final case class Occurrence(offset: Int, symbol: Symbol)

  // Uses the source never spells out. In the Givens fixture,
  //
  //   given defaultShow: Show[Int] with ...
  //   def describe(n: Int)(using s: Show[Int]): String = s.show(n)
  //   def render: String = describe(1)
  //
  // `render` uses `defaultShow`, because the compiler turns `describe(1)`
  // into `describe(1)(using defaultShow)`, but nothing in `render`'s source
  // names it. SemanticDB records each such insertion as a synthetic: a tree
  // of what was inserted (`defaultShow`), with the code it was attached to
  // (`describe(1)`) inside it. Uses are found by position: a name written
  // in the source is used by whichever definition's text contains it, at
  // the point it's written. An inserted symbol has no position of its own,
  // so it takes the position where the code it was attached to starts, as
  // if `defaultShow` were written at the start of `describe(1)`. That puts
  // the use inside `render`, so `defaultShow` goes below `render`, and
  // among `render`'s uses it comes where `describe(1)` does. Without this,
  // a given used only implicitly would have no users at all. A synthetic
  // can wrap several pieces of written code: Scala 2 records
  // `for (x <- xs; y <- ys) yield (x, y)` as `xs.flatMap(x => ys.map(...))`,
  // with `xs`, `ys` and `(x, y)` as originals. They all lie in one
  // definition, so which is used decides only where the use ranks among
  // that definition's others. The first is used. `originsOf` lists them
  // in the order they're written, because a call's function (`xs.flatMap`)
  // is written before its arguments, and it looks in that order.
  def inferredUses(doc: SemanticDocument): List[Occurrence] =
    doc.synthetics.toList.flatMap { synthetic =>
      originsOf(synthetic).headOption.toList.flatMap { origin =>
        symbolsIn(synthetic).map(Occurrence(origin, _))
      }
    }

  // Where in the source a synthetic was inserted: the start of the
  // `OriginalTree` or `OriginalSubTree` inside it, which stands for the code
  // as written. The other cases only look further in, apart from the leaves,
  // which hold no code as written: an inserted symbol or literal, or
  // `NoTree`, which SemanticDB leaves where it records no tree. Every case is
  // named, so a new kind of tree is a compile error here, not a silent miss.
  private def originsOf(tree: SemanticTree): List[Int] = tree match {
    case OriginalTree(original)        => List(original.pos.start)
    case OriginalSubTree(original)     => List(original.pos.start)
    case ApplyTree(function, args)     => (function :: args).flatMap(originsOf)
    case SelectTree(qualifier, _)      => originsOf(qualifier)
    case TypeApplyTree(function, _)    => originsOf(function)
    case FunctionTree(_, body)         => originsOf(body)
    case MacroExpansionTree(before, _) => originsOf(before)
    case _: IdTree | _: LiteralTree | NoTree => Nil
  }

  // The symbols of the inserted code: every `IdTree` in a synthetic. The
  // original code inside it is skipped, since the names written there are
  // already mentions in their own right.
  private def symbolsIn(tree: SemanticTree): List[Symbol] = tree match {
    case id: IdTree                    => List(id.symbol)
    case SelectTree(qualifier, id)     => symbolsIn(qualifier) :+ id.symbol
    case ApplyTree(function, args)     => (function :: args).flatMap(symbolsIn)
    case TypeApplyTree(function, _)    => symbolsIn(function)
    case FunctionTree(_, body)         => symbolsIn(body)
    case MacroExpansionTree(before, _) => symbolsIn(before)
    case _: OriginalTree | _: OriginalSubTree | _: LiteralTree | NoTree => Nil
  }
}
