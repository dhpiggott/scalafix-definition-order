/*
rule = DefinitionOrder
*/
package definitionorder.enumcasesinorder

// Already in order, so nothing changes. The cases aren't in key order,
// but they keep their written order all the same.
enum Direction:
  case Up, Down
  case Left
  case Right

  def opposite: Direction = flip(this)

  private def flip(direction: Direction): Direction = direction match
    case Up    => Down
    case Down  => Up
    case Left  => Right
    case Right => Left

enum Tree[+A]:
  case Node(left: Tree[A], right: Tree[A])
  case Leaf(value: A)
  case Empty

  def size: Int = this match
    case Node(left, right) => left.size + right.size
    case Leaf(_)           => 1
    case Empty             => 0
