package definitionorder.enumcases

// The cases stay where they are, since their ordinals follow the order
// they're written in, and the rest of the body moves below the last of
// them, ordered as usual.
enum Color(val rgb: Int):
  // The primaries.
  case Red extends Color(0xff0000)
  case Green extends Color(0x00ff00)

  case Blue extends Color(0x0000ff)

  val label: String = hex.toUpperCase

  def hex: String = digits(rgb)

  private def digits(n: Int): String = n.toHexString

  def isRed: Boolean = this == Red
