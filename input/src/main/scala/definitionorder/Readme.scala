/*
rule = DefinitionOrder
*/
// The example in README.md. Keep the two the same.
package definitionorder.readme

// A type goes immediately above the first definition that names it.
final case class Order(prices: List[Double])

// Nothing here uses checkout, so it is the entry point.
def checkout(order: Order): Double = subtotal(order) + shipping(order)

// Helpers follow in the order their caller mentions them.
def subtotal(order: Order): Double = round(order.prices.sum)

def shipping(order: Order): Double = round(order.prices.size * 1.5)

// A shared helper goes below the last of its callers.
def round(amount: Double): Double = math.rint(amount * 100) / 100
