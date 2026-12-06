package definitionorder.anonymousgivens

// Nothing names an anonymous given, but the compiler passes each one where
// render calls describe, so they go below render, in the order its calls
// use them.

def render: String = describe(1) + describe("one") + describe(List(2))

trait Show[A]:
  def show(a: A): String

def describe[A](a: A)(using s: Show[A]): String = s.show(a)

given Show[Int] = _.toString

given Show[String] with
  def show(a: String): String = a

given [A](using element: Show[A]): Show[List[A]] with
  def show(as: List[A]): String = as.map(element.show).mkString(", ")
