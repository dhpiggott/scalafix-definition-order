package io.github.dhpiggott.scalafix

import scala.annotation.tailrec
import scala.math.Ordering.Implicits.*
import scala.meta.Defn
import scala.meta.Name
import scala.meta.Stat
import scala.meta.Type

import io.github.dhpiggott.scalafix.CanonicalOrder.*
import io.github.dhpiggott.scalafix.Scopes.*
import io.github.dhpiggott.scalafix.Synthetics.Occurrence
import scalafix.v1.*

// Works out the order each scope's definitions go in: groups them into items,
// finds what each item uses, and walks those uses (see `Walk`).
private[scalafix] final class CanonicalOrder(source: SourceText)(implicit
    doc: SemanticDocument
) {

  private val inferredUses: List[Occurrence] = Synthetics.inferredUses(doc)

  // Each scope's canonical order, keyed by the scope's own list of
  // statements, compared by reference, so a lookup doesn't hash the whole
  // list. A scope's list is the one its tree holds, so it is the same each
  // time it's read, except for an extension with a single method, whose
  // list `Scopes.nested` builds afresh; that only means its one-item order
  // is worked out again.
  private val orders =
    new java.util.IdentityHashMap[List[Stat], Ordered]

  // Each definition's `settledOrder`, compared by reference, as in `orders`.
  private val settledOrders =
    new java.util.IdentityHashMap[Stat, Option[Ordered]]

  // Worked out once per scope: the scope around it reads it too (see
  // `settledKey`).
  def apply(scope: Scope, members: List[Member]): Ordered =
    Option(orders.get(scope.stats)).getOrElse {
      val order = orderOf(scope, members)
      orders.put(scope.stats, order)
      order
    }

  private def orderOf(scope: Scope, members: List[Member]): Ordered = {
    val items = itemsOf(scope, members)
    // The item that defines each symbol in the scope. A use in a body is a
    // name with a symbol, and this is how it becomes a use of an item (see
    // `ownerIn`, which also finds the item for a member nested inside one).
    val owners = items.indices
      .flatMap(id => items(id).symbols.map(_ -> id))
      .toMap
    val mentions =
      items.indices.toVector.map(mentionsBy(_, items, owners))
    val executed = mentions.map(_.executed)
    // The walk runs in phases, each placing all of its items before the next
    // starts. A class, trait or enum body has three: its declarations, its
    // fields, then the rest, which is how its declarations and fields come
    // first. An enum's cases come before all three: they say what the enum
    // is, as a trait's abstract members say what the trait is. Any other
    // scope has one.
    val phaseOf = items.map { item =>
      if (!scope.classBody || item.isEnumCases) 0
      else if (item.isDeclaration) 1
      else if (item.isStrict) 2
      else 3
    }
    // An item in an earlier phase comes first whatever uses it, so it isn't
    // placed below a user in a later one. Nor does one run of enum cases use
    // another: the runs keep their written order, which their ordinals
    // follow, so a case that names an earlier one doesn't put it below.
    val uses = items.indices.toVector.map { user =>
      mentions(user).used.filterNot { used =>
        phaseOf(used) < phaseOf(user) ||
        (items(user).isEnumCases && items(used).isEnumCases)
      }
    }
    // A type's subtypes in the scope, which go below it even where it names
    // them, as a sealed type's body often does: a hierarchy reads from the
    // top.
    val subtypes = Walk.reverse(
      items.indices.toVector.map(supertypesOf(_, items, owners))
    )
    // What has to sit directly above an item rather than below its users:
    // the types it names, other than its subtypes, and, for a strict val,
    // every strict val its initialiser reads. Everything else it uses is a
    // child, placed below. A subtype names its supertype where it extends
    // it, so its supertype is always one of its pulls, and above it.
    val pulls = items.indices.toVector.map { user =>
      val reads =
        if (items(user).isStrict) strictReads(user, items, executed) else Nil
      // One list, filtered, rather than the types and the reads joined:
      // pulls are placed above the item in this order, so each keeps the
      // place where the item first uses it. Every read is kept.
      val candidates = (uses(user) ++ reads).distinct
      candidates.filter { used =>
        (items(used).isType && !subtypes(user).contains(used)) ||
        reads.contains(used)
      }
    }
    val children = items.indices.toVector.map { user =>
      uses(user).filterNot(pulls(user).contains)
    }
    val walk = new Walk(items, pulls, children)
    val phases = phaseOf.distinct.sorted.map { phase =>
      items.indices.filter(phaseOf(_) == phase)
    }
    // The walk starts from every root (ready, and not waiting to be pulled
    // above something) in key order, then places whatever it didn't reach.
    // Runs of enum cases, which use none of each other, are all roots of
    // their phase, and go in their written order, which is the order of
    // their ids.
    phases.foreach { phase =>
      val ids = phase.toSet
      val roots = phase.filter(id => walk.isReady(id) && !walk.isPulled(id))
      val sorted =
        if (roots.forall(items(_).isEnumCases)) roots
        else roots.sortBy(items(_).key)
      sorted.foreach(walk.visit(_, ids))
      walk.finish(ids)
    }
    Ordered(items, walk.order)
  }

  // Members grouped into items (see `Group`). Items come in the order their
  // first member was written, and a class goes before its companion.
  private def itemsOf(scope: Scope, members: List[Member]): Vector[Item] = {
    val caseRuns = enumCaseRuns(scope.stats)
    members.zipWithIndex
      .groupBy { case (member, index) => groupOf(member, index, caseRuns) }
      .values
      .toVector
      // `groupBy` keeps each group in written order, so its head was written
      // first.
      .sortBy { group =>
        val (_, index) = group.head
        index
      }
      .map { group =>
        val written = group.map { case (member, _) => member.stat }
        val kept = source.keptRangeOf(written.head)
        val stats =
          if (kept.isDefined) written
          else
            written
              .sortBy(stat => if (stat.isInstanceOf[Defn.Object]) 1 else 0)
        val names = group.flatMap { case (member, _) => member.names }
        val symbols = group.flatMap { case (member, _) => member.symbols }
        // An item is sorted as one, so its key comes from one stat: the
        // class over its companion, or a kept range's first definition.
        // Whatever applies to any part applies to the whole item: being a
        // type, being strict, and the symbols a use can name.
        val lead = stats.head
        Item(
          stats = stats,
          kept = kept,
          key = SortKey(
            visibility = visibilityOf(lead),
            name = names.head,
            source = source.text.substring(lead.pos.start, lead.pos.end)
          ),
          isType = stats.exists(isType),
          isDeclaration = stats.forall(isDeclaration),
          isStrict = stats.exists(isStrict),
          isEnumCases = stats.forall(isEnumCase),
          symbols = symbols.toSet
        )
      }
  }

  private def groupOf(
      member: Member,
      index: Int,
      caseRuns: Map[Int, Int]
  ): Group = {
    val pairs =
      isClassLike(member.stat) || member.stat.isInstanceOf[Defn.Object]
    val kept = source.keptRangeOf(member.stat)
    (kept, caseRuns.get(member.stat.pos.start)) match {
      case (Some(range), _)    => Group.Kept(range)
      case (None, _) if pairs  => Group.Companions(member.names.head)
      case (None, Some(start)) => Group.EnumCases(start)
      case (None, None)        => Group.Alone(index)
    }
  }

  // The other items an item uses, in the order its body first mentions
  // them once the scopes nested in it are in order (see `settledKey`); and,
  // of those, the ones whose code it runs: everything it mentions other than
  // as a bare type.
  private def mentionsBy(
      id: ItemId,
      items: Vector[Item],
      owners: Map[Symbol, ItemId]
  ): Mentions = {
    val stats = items(id).stats
    val named = stats
      .flatMap(_.collect { case name: Name => name })
      .map(name => Occurrence(name.pos.start, name.symbol))
    val inferred = inferredUses.filter { use =>
      stats.exists(covers(_, use.offset))
    }
    val kept = items(id).kept.isDefined
    // `settledKey` is slow, and `sortBy` calls its function again for every
    // comparison. So names that aren't uses of another item are dropped
    // first, and each remaining one's key is worked out once, before sorting.
    val mentioned = (named ++ inferred)
      .flatMap { occurrence =>
        val executes = !occurrence.symbol.value.endsWith("#")
        ownerIn(owners, occurrence.symbol).filter(_ != id).map { item =>
          val place =
            if (kept) List(Place.AsWritten(occurrence.offset))
            else settledKey(stats, occurrence.offset)
          place -> Mention(item, executes)
        }
      }
      .sortBy { case (place, _) => place }
      .map { case (_, mention) => mention }
    Mentions(
      used = mentioned.map(_.item).distinct,
      executed = mentioned.filter(_.executes).map(_.item).distinct
    )
  }

  // Where an offset among `stats` will be once every scope nested in them is
  // in the order this run of the rule writes, as a key that sorts in that
  // order. A scope reads the order its items' bodies first mention things
  // in; read from the bodies as written, that would change once the bodies
  // were rewritten, and the next run would move the scope again.
  private def settledKey(stats: List[Stat], offset: Int): List[Place] =
    stats.zipWithIndex
      .collectFirst {
        case (stat, index) if covers(stat, offset) =>
          Place.InItem(index) :: keyWithin(stat, offset)
      }
      .getOrElse(List(Place.AsWritten(offset)))

  // Inside a definition, whatever keeps its written place comes first (the
  // part before its body, or all of a definition with no body to reorder),
  // then its body's items in the order they will be in.
  private def keyWithin(stat: Stat, offset: Int): List[Place] =
    settledOrder(stat)
      .flatMap { case Ordered(items, order) =>
        order.zipWithIndex.collectFirst {
          case (id, position) if items(id).stats.exists(covers(_, offset)) =>
            val inside =
              if (items(id).kept.isDefined) List(Place.AsWritten(offset))
              else settledKey(items(id).stats, offset)
            Place.InItem(position) :: inside
        }
      }
      .getOrElse(List(Place.AsWritten(offset)))

  // The order the scope nested in a definition will end up in: its
  // canonical order, unless the rule can't rewrite it, which leaves it as
  // written (None). Worked out once per definition, since `settledKey` asks
  // for it again for every name inside one.
  private def settledOrder(stat: Stat): Option[Ordered] =
    Option(settledOrders.get(stat)).getOrElse {
      val settled = nested(stat).flatMap { scope =>
        val members = membersOf(scope)
        Some(apply(scope, members)).filter { ordered =>
          isInOrder(members, ordered) ||
          source.obstacle(ordered.items, ordered.order).isEmpty
        }
      }
      settledOrders.put(stat, settled)
      settled
    }

  // The items an item's classes, traits, enums and objects extend.
  private def supertypesOf(
      id: ItemId,
      items: Vector[Item],
      owners: Map[Symbol, ItemId]
  ): List[ItemId] =
    items(id).stats
      .flatMap(templateOf)
      .flatMap(_.inits)
      .flatMap(init => parentName(init.tpe))
      .map(_.symbol)
      .flatMap(ownerIn(owners, _))
      .filter(_ != id)
      .distinct

  // The name of the type a parent is, leaving out its type arguments:
  // `Node` in `Node[Item]`, which extends `Node` and only mentions `Item`.
  // `Outer.Node` gives `Node`, which `ownerIn` traces back to `Outer`.
  private def parentName(tpe: Type): Option[Name] = tpe match {
    case name: Type.Name         => Some(name)
    case select: Type.Select     => Some(select.name)
    case project: Type.Project   => Some(project.name)
    case apply: Type.Apply       => parentName(apply.tpe)
    case annotate: Type.Annotate => parentName(annotate.tpe)
    case _                       => None
  }

  private def ownerIn(
      owners: Map[Symbol, ItemId],
      symbol: Symbol
  ): Option[ItemId] =
    Iterator
      .iterate(symbol)(_.owner)
      .takeWhile(s => !s.isNone && !s.isRootPackage && !s.isEmptyPackage)
      .collectFirst(owners)

  // The strict vals a strict val's initialiser reads, directly or through
  // what it runs, all of which have to be initialised before it. `executed`
  // leaves out mentions that only name a type, which run nothing, but
  // follows the rest into a type: constructing a class runs its body, and
  // touching a companion initialises it.
  private def strictReads(
      start: ItemId,
      items: Vector[Item],
      executed: Vector[List[ItemId]]
  ): List[ItemId] = {
    @tailrec def loop(
        todo: List[ItemId],
        seen: Set[ItemId],
        found: List[ItemId]
    ): List[ItemId] = todo match {
      case Nil        => found.reverse
      case id :: rest =>
        if (seen(id)) loop(rest, seen, found)
        else if (items(id).isStrict) loop(rest, seen + id, id :: found)
        else loop(executed(id) ++ rest, seen + id, found)
    }
    // `start` counts as seen, so a trail leading back to it, as in
    // `val x = f` with `def f = x`, doesn't list it as one of its own reads.
    loop(executed(start), Set(start), Nil)
  }
}

private[scalafix] object CanonicalOrder {

  // Which item a member belongs to.
  private sealed trait Group

  private object Group {
    // Any other definition, alone, by its position among the scope's members.
    final case class Alone(index: Int) extends Group

    // A class, trait or enum and its companion object, which share a name.
    final case class Companions(name: String) extends Group

    // One run of enum cases, by where its first case starts.
    final case class EnumCases(start: Int) extends Group

    // Every definition in one kept range, which keeps its written order.
    final case class Kept(range: Span) extends Group
  }

  // `executes` is false where the item is only named as a type, which runs
  // none of its code.
  private final case class Mention(item: ItemId, executes: Boolean)

  private final case class Mentions(
      used: List[ItemId],
      executed: List[ItemId]
  )

  // One step of where an offset will end up, outermost first: inside the
  // item at a position in its scope's settled order, or, outside any item
  // the rule reorders, at its written offset. What stays as written is the
  // part of a class, trait, object or enum before its body; all of a `def`
  // or `val`, which has no body to reorder; a statement that isn't a
  // definition; and anything inside a kept range. It comes before the
  // items, as a definition's header stays above its body.
  private sealed trait Place

  private object Place {
    final case class AsWritten(offset: Int) extends Place

    final case class InItem(position: Int) extends Place

    implicit val ordering: Ordering[Place] = Ordering.by {
      case AsWritten(offset) => (0, offset)
      case InItem(position)  => (1, position)
    }
  }
}
