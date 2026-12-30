/*
rule = DefinitionOrder
*/
package definitionorder.exportedgivens

// An export adds the names of the givens it exports to the scope's own, but
// after them, so the givens written here still get the right names.

export Exported.given

given Show[Long] = _.toString

given Show[Double] = _.toString

object Instances:
  export Exported.given

  given Show[Long] = _.toString

  given Show[Boolean] with
    def show(a: Boolean): String = a.toString

trait Show[A]:
  def show(a: A): String

object Exported:
  given Show[Int] = _.toString

  given Show[Char] with
    def show(a: Char): String = a.toString

  given [A](using s: Show[A]): Show[List[A]] with
    def show(as: List[A]): String = as.map(s.show).mkString
