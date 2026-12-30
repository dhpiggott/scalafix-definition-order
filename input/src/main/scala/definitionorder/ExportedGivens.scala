/*
rule = DefinitionOrder
*/
package definitionorder.exportedgivens

// The export adds given_Show_Int to Instances' members, so the rule can't tell
// which names belong to the anonymous givens written there, and fails.

object Instances:
  export Exported.given

  given Show[Long] = _.toString

  given Show[Boolean] = _.toString

object Exported:
  given Show[Int] = _.toString

trait Show[A]:
  def show(a: A): String
