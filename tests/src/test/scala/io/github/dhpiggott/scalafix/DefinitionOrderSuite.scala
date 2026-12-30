package io.github.dhpiggott.scalafix

import scalafix.testkit.AbstractSemanticRuleSuite
import scalafix.testkit.RuleTest

// One test per file under input: the rule runs over it and the result has to
// match the file of the same name under output, or, where there is none, leave
// the input unchanged and report exactly the diagnostics its `// assert:`
// comments name. The one exception is code the rule doesn't support, which it
// has to fail on with an error that says where.
class DefinitionOrderSuite extends AbstractSemanticRuleSuite {
  runAllTests()

  override def runOn(diffTest: RuleTest): Unit =
    if (diffTest.path.testName.endsWith("ExportedGivens.scala"))
      test(diffTest.path.testName) {
        val error = intercept[UnsupportedOperationException] {
          evaluateTestBody(diffTest)
        }
        assert(error.getMessage.contains("ExportedGivens.scala:12."))
      }
    else super.runOn(diffTest)
}
