/*
rule = DefinitionOrder
*/
package definitionorder.anonymousgivensonly

// No term here has a name, so the givens' names are found through the
// object Scala 3 puts this file's top-level givens in.

given Show[Long] = _.toString

given Show[Boolean] = _.toString

trait Show[A]:
  def show(a: A): String
