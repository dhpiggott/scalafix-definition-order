// A file with no package clause is in the empty package, so that's where the
// object holding these givens is.

trait Show[A]:
  def show(a: A): String

given Show[Boolean] = _.toString

given Show[Long] = _.toString
