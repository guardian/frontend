package test

import conf.cricketPa.{CompetitionMatch, Parser}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.time.ZonedDateTime

class CricketPaParserTest extends AnyFlatSpec with Matchers {
  private def descriptions(totalDays: Int, battingTeams: String*): List[String] = {
    val dateTime = "2026-06-01T10:00:00"
    val detail =
      <feed>
        <match>
          <currentDay>1</currentDay>
          <totalDays>{totalDays}</totalDays>
          <dateTime>{dateTime}</dateTime>
        </match>
      </feed>
    val statistics = List(
      "runs-scored",
      "wickets",
      "extra-byes",
      "extra-leg-byes",
      "extra-no-balls",
      "extra-penalties",
      "extra-wides",
      "extra-total",
    )
    val innings = battingTeams.zipWithIndex.map { case (team, index) =>
      <innings order={(index + 1).toString}>
        <batting><team><name>{team}</name></team></batting>
        {statistics.map(stat => <statistic type={stat}>0</statistic>)}
      </innings>
    }
    val scorecard = <feed><match>{innings}</match></feed>
    val fixture = CompetitionMatch("match", "competition", "Cup", ZonedDateTime.parse(s"${dateTime}Z"))

    Parser.parseMatch(scorecard.toString, detail.toString, "<feed/>", fixture).innings.map(_.description)
  }

  "A one-day scorecard" should "label each innings as \"<team>'s innings\"" in {
    descriptions(1, "England", "India") shouldBe List("England's innings", "India's innings")
  }

  "A multi-day scorecard" should "keep first and second innings labels for both teams" in {
    descriptions(5, "England", "India", "England", "India") shouldBe List(
      "England first innings",
      "India first innings",
      "England second innings",
      "India second innings",
    )
  }
}
