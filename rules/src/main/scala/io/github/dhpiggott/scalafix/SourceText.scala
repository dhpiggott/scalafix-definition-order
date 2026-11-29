package io.github.dhpiggott.scalafix

import scala.annotation.tailrec
import scala.meta.Position
import scala.meta.Stat
import scala.meta.Term
import scala.meta.Token

import io.github.dhpiggott.scalafix.Scopes.*
import io.github.dhpiggott.scalafix.SourceText.*
import scalafix.v1.*

// A file as text: where its definitions and their comments start and end,
// which parts of it the rule mustn't edit, and how an edit to it becomes a
// patch. This is what decides whether a scope can be rewritten at all.
private[scalafix] final class SourceText(implicit doc: SemanticDocument) {

  // Declared before `keptRanges` and `okLines`, whose initialisers read it.
  private val tokens: Vector[Token] = doc.tokens.toVector

  val text: String = doc.input.text

  // The ranges a `scalafix:off` comment disables this rule for, from that
  // comment to the end of the `scalafix:on` that ends it, or to the end of
  // the file if nothing does. A `scalafix:on` with no range open, or a
  // `scalafix:off` inside one, changes nothing; scalafix reports both as
  // unused suppressions.
  private val keptRanges: List[Span] = {
    val markers = tokens.collect { case comment: Token.Comment =>
      wordsOf(comment) match {
        case "scalafix:off" :: rules if appliesHere(rules) =>
          List(Marker(isOff = true, comment))
        case "scalafix:on" :: rules if appliesHere(rules) =>
          List(Marker(isOff = false, comment))
        case _ => Nil
      }
    }.flatten
    val (ranges, open) = markers.foldLeft(
      (List.empty[Span], Option.empty[Int])
    ) {
      case ((ranges, None), Marker(true, off)) => (ranges, Some(off.start))
      case ((ranges, Some(start)), Marker(false, on)) =>
        (Span(start, on.end) :: ranges, None)
      case (state, _) => state
    }
    (open.map(Span(_, text.length)).toList ++ ranges).reverse
  }

  // The lines a `scalafix:ok` comment disables this rule on.
  private val okLines: List[Span] =
    tokens.collect {
      case comment: Token.Comment if isOkComment(comment) =>
        Span(lineStart(comment.start), comment.end)
    }.toList

  private val tokenStarts: Array[Int] = tokens.map(_.start).toArray

  def keptRangeOf(stat: Stat): Option[Span] =
    keptRanges.find(_.encloses(Span(stat.pos.start, stat.pos.end)))

  // Why a scope can't be rewritten into `order`, if it can't, and where.
  // Only whitespace may separate its definitions: anything else between two
  // of them has nowhere to go once they move.
  def obstacle(items: Vector[Item], order: List[ItemId]): Option[Obstacle] = {
    val Run(pieces, run, indent, anchors) = runOf(items)
    val blocks = pieces.map(_.block)
    val gaps = blocks.zip(blocks.drop(1)).map { case (before, after) =>
      Span(before.end, after.start)
    }
    val blocked = gaps.find { gap =>
      gap.start > gap.end || text.substring(gap.start, gap.end).trim.nonEmpty
    }
    blocked match {
      case Some(gap) =>
        Some(
          Obstacle(
            Span(gap.start, gap.end.max(gap.start)),
            "These definitions are out of order, but something other than " +
              "whitespace separates two of them, so they can't be moved " +
              "automatically. A comment moves with the definition directly " +
              "below it; one separated from it by a blank line doesn't."
          )
        )
      case None if indent.trim.nonEmpty =>
        Some(
          Obstacle(
            run,
            "These definitions are out of order, but they don't start " +
              "on a line of their own, so they can't be moved automatically."
          )
        )
      case None if suppressedWithin(run, anchors.map(_.block)) =>
        Some(
          Obstacle(
            run,
            "These definitions are out of order, but a scalafix:off range " +
              "or a scalafix:ok comment straddles two of them, and scalafix " +
              "won't edit inside those. Move them by hand."
          )
        )
      case None
          if anchors.map(_.block.start) !=
            anchorsInOrder(items, order).map(_.block.start) =>
        Some(
          Obstacle(
            run,
            "These definitions are out of order, and putting them in " +
              "order would move one that holds a scalafix:off range or a " +
              "scalafix:ok comment past another, or past an enum's cases, " +
              "and the rule leaves those in place. Move them by hand."
          )
        )
      case None => None
    }
  }

  // A scope's definitions, laid out as written, as the pieces a rewrite
  // moves.
  def runOf(items: Vector[Item]): Run = {
    val pieces = items.indices.toList
      .flatMap { id =>
        val item = items(id)
        wholeBlockOf(item) match {
          case Some(block) => List(Piece(block, Some(id)))
          case None        =>
            item.stats.map { stat =>
              Piece(blockOf(stat), Some(id).filter(_ => holdsSuppression(stat)))
            }
        }
      }
      .sortBy(_.block.start)
    val run = Span(pieces.head.block.start, pieces.last.block.end)
    Run(
      pieces = pieces,
      span = run,
      indent = text.substring(lineStart(run.start), run.start),
      anchors = pieces.filter(_.anchoredItem.isDefined)
    )
  }

  private def lineStart(offset: Int): Int =
    text.lastIndexOf('\n', offset - 1) + 1

  // Whether a suppressed range overlaps the part of the run the rule would
  // rewrite: all of the run except the anchors. Every range inside a
  // definition makes it an anchor, so this only finds one that reaches
  // across from one definition into the next.
  private def suppressedWithin(run: Span, anchors: List[Span]): Boolean =
    (keptRanges ++ okLines).exists { range =>
      range.overlaps(run) && !anchors.exists(_.encloses(range))
    }

  // The anchors in the order `order` puts them in: one for a kept range or
  // a run of enum cases, and one for each definition holding a suppression,
  // so a class and its companion that both hold one are two anchors, class
  // first.
  def anchorsInOrder(items: Vector[Item], order: List[ItemId]): List[Piece] =
    order.flatMap { id =>
      val item = items(id)
      wholeBlockOf(item) match {
        case Some(block) => List(Piece(block, Some(id)))
        case None        =>
          anchoredStats(item).map(stat => Piece(blockOf(stat), Some(id)))
      }
    }

  // The one block an item that stays where it is as a whole is written in
  // (see `Item.isAnchoredWhole`), from its first definition's block to its
  // last's, taking in whatever is written between them.
  private def wholeBlockOf(item: Item): Option[Span] =
    item.kept match {
      case Some(range)               => Some(keptBlockOf(item, range))
      case None if item.isEnumCases =>
        Some(Span(blockOf(item.stats.head).start, blockOf(item.stats.last).end))
      case None => None
    }

  // A kept item's block runs from its `scalafix:off` comment to the end of
  // its `scalafix:on` one, when those sit directly against it, so that
  // nothing the rule writes lands inside the range.
  private def keptBlockOf(item: Item, range: Span): Span = {
    val first = blockOf(item.stats.head).start
    val last = blockOf(item.stats.last).end
    val start =
      if (range.start < first && onlyComments(range.start, first))
        range.start
      else first
    val end =
      if (last < range.end && onlyComments(last, range.end)) range.end
      else last
    Span(start, end)
  }

  private def onlyComments(from: Int, to: Int): Boolean =
    text.substring(from, to).split('\n').forall { line =>
      line.trim.isEmpty || line.trim.startsWith("//")
    }

  // The definitions of an item that stay where they are: all of a kept
  // range's or a run of enum cases', and of any other item those that hold
  // a suppression (see `holdsSuppression`). Of a class and its companion,
  // that can be only one of the two, and the other is still free to move to
  // its side.
  def anchoredStats(item: Item): List[Stat] =
    if (item.isAnchoredWhole) item.stats
    else item.stats.filter(holdsSuppression)

  // Whether a `scalafix:off` range or a `scalafix:ok` comment lies within
  // the definition, such as in the body of an object. Scalafix drops any
  // edit inside one, so the definition can't be moved as text; it stays
  // where it is, like a kept range, and the rest of its scope is ordered
  // around it. Edits to its own body, outside the range, still apply.
  private def holdsSuppression(stat: Stat): Boolean =
    (keptRanges ++ okLines).exists(blockOf(stat).overlaps)

  // A definition together with the comments directly above it, the `end`
  // marker closing it, and a comment trailing it on its last line. Which
  // comments those are is scalameta's call: the parser attaches each comment
  // to the tree beside it, and a blank line or code stops it, so a comment
  // set off by a blank line belongs to nothing and doesn't move.
  def blockOf(stat: Stat): Span = {
    val closing = endMarkerOf(stat).getOrElse(stat)
    val leading = stat.begComment.flatMap(_.values.headOption)
    val trailing = closing.endComment.flatMap(_.values.lastOption)
    Span(
      leading.fold(stat.pos.start)(_.pos.start),
      trailing.fold(closing.pos.end)(_.pos.end)
    )
  }

  // Scala 3 lets a definition close with `end <name>`, which scalameta parses
  // as a statement of its own, the one after the definition rather than part
  // of it. It belongs to the definition all the same: left behind, it would
  // close whatever moved in above it, which doesn't compile. A marker can
  // only close the definition directly above it, so its name needs no check.
  private def endMarkerOf(stat: Stat): Option[Term.EndMarker] =
    stat.parent.flatMap { parent =>
      parent.children.dropWhile(_ ne stat).drop(1).headOption.collect {
        case marker: Term.EndMarker => marker
      }
    }

  // Scalafix patches whole tokens, so a replacement becomes the first token
  // it covers replaced with the new text and the rest removed, and an edit
  // covering nothing is an insertion beside whitespace. Every edit starts
  // where a definition's block does, or at a kept range's edge, and those
  // are always token boundaries; one that isn't is a bug in the rule, so it
  // fails the run rather than leaving the scope as it is.
  def toPatch(edit: Edit): Patch = {
    val patch =
      if (edit.start == edit.end) insertAt(edit.start, edit.text)
      else {
        val inside = tokens
          .drop(firstTokenFrom(edit.start))
          .takeWhile(_.end <= edit.end)
          .toList
        inside.headOption.filter(_.start == edit.start).map { first =>
          Patch.removeTokens(inside.tail) + Patch.replaceToken(first, edit.text)
        }
      }
    patch.getOrElse {
      val position = Position.Range(doc.input, edit.start, edit.end)
      throw new IllegalStateException(
        s"DefinitionOrder: ${DefinitionOrder.pathOf(doc)}:${position.startLine + 1}: " +
          "an edit doesn't start on a token boundary, so it can't be " +
          "written as a patch. This is a bug in the rule; please report it."
      )
    }
  }

  // Beside whitespace rather than on the definition there, which may be
  // the first token of a kept range. Only two tokens matter: the first
  // token from the offset, which starts there if any token does, and the
  // one before it, which ends there if any token that starts earlier does.
  // (A zero-width token at the offset ends there too, but it also starts
  // there, so it is the first of the two.) An insertion is always at the
  // edge of a run or a kept range, so one of them is whitespace: the indent
  // before a definition, or the line break after one.
  private def insertAt(offset: Int, insertion: String): Option[Patch] = {
    val index = firstTokenFrom(offset)
    def whitespaceAt(index: Int, touches: Token => Boolean) =
      tokens.lift(index).filter { token =>
        token.isInstanceOf[Token.Whitespace] && touches(token)
      }
    whitespaceAt(index - 1, _.end == offset)
      .map(Patch.addRight(_, insertion))
      .orElse(
        whitespaceAt(index, _.start == offset).map(Patch.addLeft(_, insertion))
      )
  }

  // The index of the first token starting at or after `offset`. It has to
  // be the first: zero-width tokens, such as Scala 3's `Indent` and
  // `Outdent`, start where the token beside them does, so one offset can
  // have several. That is why this isn't the standard library's `search`,
  // which finds any of them.
  private def firstTokenFrom(offset: Int): Int = {
    @tailrec def search(low: Int, high: Int): Int =
      if (low >= high) low
      else {
        val middle = (low + high) >>> 1
        if (tokenStarts(middle) < offset) search(middle + 1, high)
        else search(low, middle)
      }
    search(0, tokenStarts.length)
  }

  private def isOkComment(comment: Token.Comment): Boolean =
    wordsOf(comment) match {
      case "scalafix:ok" :: rules => appliesHere(rules)
      case _                      => false
    }

  // A comment's words, split on runs of whitespace and commas, so that
  // `// scalafix:off DefinitionOrder, Other` reads as `scalafix:off`,
  // `DefinitionOrder` and `Other`.
  private def wordsOf(comment: Token.Comment): List[String] =
    comment.value.trim.split("[\\s,]+").toList

  private def appliesHere(rules: List[String]): Boolean =
    rules.isEmpty || rules.contains("DefinitionOrder")
}

private[scalafix] object SourceText {

  final case class Edit(start: Int, end: Int, text: String)

  // Why a scope can't be rewritten, and the part of the file to report it at.
  final case class Obstacle(span: Span, message: String)

  // Part of a run of definitions: one definition's block, or a kept range's,
  // along with the item it belongs to if it stays where it is (see
  // `anchoredStats`).
  final case class Piece(block: Span, anchoredItem: Option[ItemId])

  // A scope's definitions as written: the pieces, the span from the first to
  // the last, the indent the first starts at, and the pieces that stay where
  // they are.
  final case class Run(
      pieces: List[Piece],
      span: Span,
      indent: String,
      anchors: List[Piece]
  )

  private final case class Marker(isOff: Boolean, comment: Token.Comment)
}
