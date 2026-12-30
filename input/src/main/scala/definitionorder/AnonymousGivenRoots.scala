/*
rule = DefinitionOrder
*/
package definitionorder.anonymousgivenroots

trait Show[A]:
  def show(a: A): String

// Nothing uses these, so they're ordered by name: an anonymous given by the
// one the compiler gives it, given_Show_Long and given_Show_Boolean here.
object Instances:
  given Show[Long] = _.toString

  given Show[Boolean] = _.toString

  given defaultShow: Show[Int] = _.toString
