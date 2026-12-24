package test

import controllers.{PuzzlesApiItem, PuzzlesApiResponse, PuzzlesArchiveBuilder}
import model.dotcomrendering.{PuzzleContainer, PuzzleContent, PuzzleItem, PuzzlesLayout}
import org.scalatest.DoNotDiscover
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

@DoNotDiscover class PuzzlesArchiveBuilderTest extends AnyFlatSpec with Matchers {
  private val quick = PuzzleItem("archive-quick", "Quick", "crossword", "quick", "archive")
  private val mini = PuzzleItem("archive-mini", "Mini", "crossword", "mini", "archive")
  private val weekend = PuzzleItem("archive-weekend", "Weekend", "crossword", "weekend", "archive")
  private val sudoku = PuzzleItem(
    "sudoku-easy",
    "Easy sudoku",
    "sudoku",
    "easy",
    "primary",
    slug = Some("logic-puzzles/sudoku-easy"),
  )
  private val wordWheel = PuzzleItem(
    "word-wheel",
    "Word wheel",
    "word-wheel",
    "all",
    "primary",
    slug = Some("word-games/word-wheel"),
  )
  private val wordiply = PuzzleItem(
    "wordiply",
    "Wordiply",
    "wordiply",
    "all",
    "primary",
    slug = Some("word-games/wordiply"),
  )
  private val withoutArchive = PuzzleItem(
    "no-archive",
    "No archive",
    "no-archive",
    "all",
    "primary",
    slug = Some("word-games/no-archive"),
  )
  private val trivia = Seq("film-reveal" -> "Film reveal", "on-the-ball" -> "On the ball").map { case (slug, title) =>
    PuzzleItem(slug, title, slug, "all", "primary", slug = Some(s"trivia-and-quizzes/$slug"))
  }
  private val layout = PuzzlesLayout(
    Seq(
      PuzzleContainer(
        "crosswords",
        "Crosswords",
        Some("standard"),
        PuzzleContent(Nil, Nil, archiveChoices = Some(Seq(quick, mini, weekend))),
      ),
      PuzzleContainer("logic-puzzles", "Logic puzzles", Some("standard"), PuzzleContent(Seq(Seq(sudoku)), Nil)),
      PuzzleContainer("trivia-and-quizzes", "Trivia & quizzes", Some("standard"), PuzzleContent(Seq(trivia), Nil)),
      PuzzleContainer(
        "word-games",
        "Word games",
        Some("standard"),
        PuzzleContent(Seq(Seq(wordWheel, wordiply, withoutArchive)), Nil),
      ),
    ),
  )

  "PuzzlesArchiveBuilder" should "derive the category and puzzle selection from the layout" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", Some("sudoku-easy")).get
    selection.category should be("logic-puzzles")
    selection.apiType should be("SUDOKU_EASY")
  }

  Seq(
    ("crossword", "cryptic", "1999-06-24"),
    ("crossword", "mini", "2025-12-17"),
    ("crossword", "maxi", "2026-01-01"),
    ("crossword", "prize", "1999-06-26"),
    ("crossword", "quick", "1999-06-24"),
    ("crossword", "quick-cryptic", "2024-04-06"),
    ("crossword", "quiptic", "1999-11-23"),
    ("crossword", "sunday-quick", "2025-04-27"),
    ("crossword", "weekend", "2017-03-07"),
    ("sudoku", "easy", "2025-05-07"),
    ("sudoku", "medium", "2025-05-07"),
    ("sudoku", "hard", "2025-05-07"),
    ("sudoku", "killer", "2025-05-07"),
    ("word-wheel", "all", "2025-05-07"),
    ("wordiply", "all", "2022-12-22"),
    ("on-the-ball", "all", "2025-10-01"),
    ("film-reveal", "all", "2025-10-07"),
  ).foreach { case (puzzleType, set, startDate) =>
    it should s"expose the first publication date for $puzzleType/$set" in {
      val item = PuzzleItem("archive", "Archive", puzzleType, set, "archive")
      val dateLayout = PuzzlesLayout(
        Seq(
          PuzzleContainer(
            "crosswords",
            "Crosswords",
            content = PuzzleContent(Nil, Nil, archiveChoices = Some(Seq(item))),
          ),
        ),
      )
      val selection = PuzzlesArchiveBuilder.select(dateLayout, "crosswords", None, includeStartDates = true).get
      selection.puzzle.startDate should be(Some(startDate))
      val json = Json.toJson(PuzzlesArchiveBuilder.build(selection, 2026, 11, Nil, false, Nil))
      (json \ "selectedPuzzle" \ "startDate").as[String] should be(startDate)
      (json \ "puzzles" \ 0 \ "startDate").as[String] should be(startDate)
    }
  }

  it should "find the archive path of a crossword type, and none for a type without an archive page" in {
    PuzzlesArchiveBuilder.archivePathFor(layout, "crosswords", "mini") should be(
      Some("/puzzles-and-games/crosswords/mini/archive"),
    )
    PuzzlesArchiveBuilder.archivePathFor(layout, "crosswords", "genius") should be(None)
    PuzzlesArchiveBuilder.archivePathFor(layout, "unknown-category", "mini") should be(None)
  }

  it should "know puzzles the layout lists, with or without an archive, and no others" in {
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "word-games", "wordiply") should be(true)
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "word-games", "no-archive") should be(true)
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "word-games", "word-wheel") should be(true)
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "word-games", "not-a-puzzle") should be(false)
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "logic-puzzles", "wordiply") should be(false)
    PuzzlesArchiveBuilder.isKnownPuzzle(layout, "unknown-category", "wordiply") should be(false)
  }

  it should "keep puzzles without an archive out of the archive paths" in {
    PuzzlesArchiveBuilder.archivePaths(layout) should contain("/puzzles-and-games/word-games/wordiply/archive")
    PuzzlesArchiveBuilder.archivePaths(layout) should not contain
      "/puzzles-and-games/word-games/no-archive/archive"
    PuzzlesArchiveBuilder.categoryArchivePath("word-games") should be("/puzzles-and-games/word-games/archive")
  }

  it should "use the documented archive titles and meta descriptions" in {
    val expected = Seq(
      "crosswords" -> (
        "Crosswords",
        "Play the full archive of crosswords from the Guardian. Track your progress of what you've played and started.",
      ),
      "word-games" -> (
        "Word games",
        "Play the full archive of word games from the Guardian. Track your progress of what you've played and started.",
      ),
      "logic-puzzles" -> (
        "Logic puzzles",
        "Play the full archive of logic puzzles from the Guardian. Track your progress of what you've played and started.",
      ),
      "trivia-and-quizzes" -> (
        "Trivia & quizzes",
        "Play the full archive of trivia and quizzes from the Guardian. Track your progress of what you've played and started.",
      ),
    )

    expected.foreach { case (category, (title, description)) =>
      val selection = PuzzlesArchiveBuilder.select(layout, category, None).get
      selection.title should be(title)
      selection.description should be(description)
    }
  }

  it should "select MovieGrid API types and build dated trivia links without manufacturing played states" in {
    Seq("film-reveal" -> "FILMREVEAL", "on-the-ball" -> "ONTHEBALL").foreach { case (slug, apiType) =>
      val selection = PuzzlesArchiveBuilder.select(layout, "trivia-and-quizzes", Some(slug)).get
      selection.title shouldBe "Trivia & quizzes"
      selection.apiType shouldBe apiType
      selection.puzzles.map(_.id) shouldBe Seq("film-reveal", "on-the-ball")
      PuzzlesArchiveBuilder.relatedPuzzleKey(selection) shouldBe slug
      val item = PuzzlesApiItem("opaque", apiType, "2026-09-02T00:00:00Z", 0, None, None)
      val archive = PuzzlesArchiveBuilder.build(selection, 2026, 9, Seq(item), false, Nil)
      archive.items.map(_.url) shouldBe Seq(s"/puzzles-and-games/trivia-and-quizzes/$slug/2026-09-02")
      archive.items.map(_.gameStatus) shouldBe Seq(None)
      archive.recentItems.map(_.gameStatus) shouldBe Seq(None)
    }
  }

  it should "use an archive item's exact date in its puzzle page destination" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", None).get
    val destination = PuzzlesArchiveBuilder.destination(
      selection,
      PuzzlesApiItem("guardian-sudoku-20260902", "SUDOKU_EASY", "2026-09-02T00:00:00Z", 0, None, None),
    )
    destination should be("/puzzles-and-games/logic-puzzles/sudoku-easy/2026-09-02")
  }

  it should "use API crossword destinations without rebuilding them" in {
    val miniSelection = PuzzlesArchiveBuilder.select(layout, "crosswords", Some("mini")).get
    val weekendSelection = PuzzlesArchiveBuilder.select(layout, "crosswords", Some("weekend")).get

    PuzzlesArchiveBuilder.destination(
      miniSelection,
      PuzzlesApiItem(
        "287",
        "CROSSWORD_MINI",
        "2026-09-30T00:00:00Z",
        0,
        None,
        Some("/crosswords/mini-crossword/287"),
      ),
    ) should be("/crosswords/mini-crossword/287")
    PuzzlesArchiveBuilder.destination(
      weekendSelection,
      PuzzlesApiItem(
        "820",
        "CROSSWORD_WEEKEND",
        "2026-09-30T00:00:00Z",
        0,
        None,
        Some("/crosswords/weekend-crossword/820"),
      ),
    ) should be("/crosswords/weekend-crossword/820")
  }

  it should "omit crossword items without API destinations from calendar and recent cards" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "crosswords", Some("quick")).get
    val missing = PuzzlesApiItem("123", "CROSSWORD_QUICK", "2026-09-02", 0, None, None)
    val valid = missing.copy(gameUrl = Some("https://www.theguardian.com/crosswords/quick/456"))
    val archive = PuzzlesArchiveBuilder.build(selection, 2026, 9, Seq(missing, valid), false, Nil)
    archive.items.map(_.url) shouldBe Seq(valid.gameUrl.get)
    archive.recentItems.map(_.url) shouldBe Seq(valid.gameUrl.get)
  }

  it should "carry the API game status to the archive items" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", Some("sudoku-easy")).get
    val archive = PuzzlesArchiveBuilder.build(
      selection,
      2026,
      9,
      Seq(
        PuzzlesApiItem("a", "SUDOKU_EASY", "2026-09-02T00:00:00Z", 10, None, None, Some("completed")),
        PuzzlesApiItem("b", "SUDOKU_EASY", "2026-09-03T00:00:00Z", 100, None, None),
      ),
      hasError = false,
      moreFrom = Nil,
    )

    archive.items.map(_.gameStatus) should be(Seq(Some("completed"), None))
    archive.recentItems.map(_.gameStatus) should be(Seq(None, Some("completed")))
    (Json.toJson(archive) \ "items" \ 1 \ "gameStatus").toOption should be(None)
  }

  it should "exclude puzzles without an archive from the archive selector" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "word-games", None).get

    selection.puzzles.map(_.id) should be(Seq("word-wheel", "wordiply"))
  }

  it should "look up recommendations by the selected puzzle" in {
    val sudoku = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", Some("sudoku-easy")).get
    PuzzlesArchiveBuilder.relatedPuzzleKey(sudoku) should be("sudoku-easy")

    val crosswords = PuzzlesArchiveBuilder.select(layout, "crosswords", None).get
    PuzzlesArchiveBuilder.relatedPuzzleKey(crosswords) should be(crosswords.puzzle.set)
  }

  it should "parse the archive API envelope" in {
    Json
      .parse(
        """{"results":[{"puzzleId":"42","puzzleType":"CROSSWORD_QUICK","publishDate":"2026-09-02T00:00:00Z","gameStatus":"completed","progress":100,"lastUpdated":null,"gameUrl":"https://www.theguardian.com/crosswords/quick/42"}]}""",
      )
      .as[PuzzlesApiResponse] should be(
      PuzzlesApiResponse(
        Seq(
          PuzzlesApiItem(
            "42",
            "CROSSWORD_QUICK",
            "2026-09-02T00:00:00Z",
            100,
            None,
            Some("https://www.theguardian.com/crosswords/quick/42"),
            Some("completed"),
          ),
        ),
      ),
    )
  }

  it should "preserve access indicators from the API through calendar and recent-item JSON" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", Some("sudoku-easy")).get
    for {
      withinWindow <- Seq(true, false)
      premium <- Seq(true, false)
    } {
      val response = Json
        .obj(
          "results" -> Json.arr(
            Json.obj(
              "puzzleId" -> "a",
              "puzzleType" -> "SUDOKU_EASY",
              "publishDate" -> "2026-09-02T00:00:00Z",
              "progress" -> 0,
              "isWithinFreeWindow" -> withinWindow,
              "hasPremiumEntitlement" -> premium,
            ),
          ),
        )
        .as[PuzzlesApiResponse]
      val archive = PuzzlesArchiveBuilder.build(selection, 2026, 9, response.results, false, Nil)
      val json = Json.toJson(archive)

      Seq("items", "recentItems").foreach { field =>
        (json \ field \ 0 \ "isWithinFreeWindow").as[Boolean] shouldBe withinWindow
        (json \ field \ 0 \ "hasPremiumEntitlement").as[Boolean] shouldBe premium
      }
    }
  }

  it should "leave access indicators absent when the API does not supply them" in {
    val selection = PuzzlesArchiveBuilder.select(layout, "logic-puzzles", Some("sudoku-easy")).get
    val item = PuzzlesApiItem("a", "SUDOKU_EASY", "2026-09-02T00:00:00Z", 0, None, None)
    val json = Json.toJson(PuzzlesArchiveBuilder.build(selection, 2026, 9, Seq(item), false, Nil))

    Seq("items", "recentItems").foreach { field =>
      (json \ field \ 0 \ "isWithinFreeWindow").toOption shouldBe None
      (json \ field \ 0 \ "hasPremiumEntitlement").toOption shouldBe None
    }
  }
}
