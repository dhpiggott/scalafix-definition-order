/*
rule = DefinitionOrder
*/
package definitionorder.enumcases

// The cases stay where they are, since their ordinals follow the order
// they're written in, and the rest of the body moves below the last of
// them, ordered as usual.
enum Color(val rgb: Int):
  def isRed: Boolean = this == Red

  // The primaries.
  case Red extends Color(0xff0000)
  case Green extends Color(0x00ff00)

  def hex: String = digits(rgb)

  case Blue extends Color(0x0000ff)

  private def digits(n: Int): String = n.toHexString

  val label: String = hex.toUpperCase
