package io.github.dhpiggott.scalafix

import metaconfig.Conf
import metaconfig.Configured
import metaconfig.typesafeconfig.typesafeConfigMetaconfigParser
import org.scalatest.funsuite.AnyFunSuite

// The fixtures can't cover configuration that fails to load, since the rule
// never runs, so the decoder is tested on its own.
class DefinitionOrderConfigSuite extends AnyFunSuite {

  test("reads exclude") {
    assert(
      decode("exclude = [\"vendored/\"]") ==
        Configured.Ok(DefinitionOrderConfig(exclude = List("vendored/")))
    )
  }

  test("rejects a misspelt key") {
    assert(decode("exclud = []").isNotOk)
  }

  private def decode(hocon: String): Configured[DefinitionOrderConfig] =
    Conf.parseString(hocon).andThen(DefinitionOrderConfig.decoder.read)
}
