package ab

import org.scalatest.DoNotDiscover
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.mvc.RequestHeader
import play.api.test.FakeRequest

@DoNotDiscover class PzlrGamesExperimentTest extends AnyFlatSpec with Matchers {
  private def requestWithParticipation(participations: String): RequestHeader = {
    val request = FakeRequest().withHeaders("X-GU-Server-AB-Tests" -> participations)
    ABTests.decorateRequest("X-GU-Server-AB-Tests")(request)
  }

  Seq(
    ("", false),
    ("puzzles-pzlr-games:variant", true),
    ("puzzles-pzlr-games:control", false),
    ("puzzles-crosswords-maxi:variant", false),
    ("puzzles-crosswords-maxi:control,puzzles-pzlr-games:variant", true),
  ).foreach { case (participations, expected) =>
    "PzlrGamesExperiment" should s"be $expected outside development for '$participations'" in {
      implicit val request: RequestHeader = requestWithParticipation(participations)
      PzlrGamesExperiment.isEnabled(isDevelopment = false) shouldBe expected
    }
  }

  it should "preserve the local development bypass without participation" in {
    implicit val request: RequestHeader = FakeRequest()
    PzlrGamesExperiment.isEnabled(isDevelopment = true) shouldBe true
  }
}
