/*
rule = DefinitionOrder
*/
// A file with no package clause is in the empty package, so that's where the
// object holding these givens is.

given Show[Long] = _.toString

given Show[Boolean] = _.toString

trait Show[A]:
  def show(a: A): String
