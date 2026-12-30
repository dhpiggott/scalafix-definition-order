/*
rule = DefinitionOrder
*/
package definitionorder.enumcasesswap

// Ranks holds a kept range, so it stays where it is, as the cases do, and
// it can't move below them.
enum Level:
  object Ranks: // assert: DefinitionOrder
    // scalafix:off DefinitionOrder
    def low: Int = 0
    def high: Int = 1
    // scalafix:on DefinitionOrder

  case Low, High
