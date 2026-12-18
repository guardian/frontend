package ab

import org.scalatest.DoNotDiscover
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.mvc.RequestHeader
import play.api.test.FakeRequest

@DoNotDiscover class MaxiCrosswordExperimentTest extends AnyFlatSpec with Matchers {
  private def requestWithParticipation(participations: String): RequestHeader = {
    val request = FakeRequest().withHeaders("X-GU-Server-AB-Tests" -> participations)
    ABTests.decorateRequest("X-GU-Server-AB-Tests")(request)
  }

  Seq(
    ("", false),
    ("puzzles-crosswords-maxi:variant", true),
    ("puzzles-crosswords-maxi:control", false),
    ("puzzles-crosswords-maxi:unknown", false),
    ("puzzles-new-hub-v3:variant", false),
    ("puzzles-new-hub-v3:control,puzzles-crosswords-maxi:variant", true),
    ("puzzles-new-hub-v3:variant,puzzles-crosswords-maxi:control", false),
    ("another-test:variant", false),
  ).foreach { case (participations, expected) =>
    "MaxiCrosswordExperiment" should s"be $expected outside development for '$participations'" in {
      implicit val request: RequestHeader = requestWithParticipation(participations)
      MaxiCrosswordExperiment.isEnabled(isDevelopment = false) shouldBe expected
      MaxiCrosswordExperiment.isEnabled shouldBe expected
    }
  }

  it should "not trust an undecorated header" in {
    implicit val request: RequestHeader =
      FakeRequest().withHeaders("X-GU-Server-AB-Tests" -> "puzzles-crosswords-maxi:variant")
    MaxiCrosswordExperiment.isEnabled(isDevelopment = false) shouldBe false
  }

  it should "preserve the local development bypass without participation" in {
    implicit val request: RequestHeader = FakeRequest()
    MaxiCrosswordExperiment.isEnabled(isDevelopment = true) shouldBe true
  }
}
