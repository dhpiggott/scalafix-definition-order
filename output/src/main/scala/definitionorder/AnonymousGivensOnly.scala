package definitionorder.anonymousgivensonly

// No term here has a name, so the givens' names are found through the
// object Scala 3 puts this file's top-level givens in.

trait Show[A]:
  def show(a: A): String

given Show[Boolean] = _.toString

given Show[Long] = _.toString
