package controllers

import com.gu.contentapi.client.model.SearchQuery
import contentapi.ContentApiClient
import implicits.Dates.CapiRichDateTime
import common.GuLogging
import model.dotcomrendering.PuzzleItem
import views.support.CamelCase

import java.time.format.TextStyle
import java.time.{LocalDate, ZoneId}
import java.util.Locale
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try
import scala.util.control.NonFatal

/** Table-driven "More from Puzzles & games" recommendations, shared by every page that shows the rail.
  *
  * The table is keyed by the puzzle being played and lists the (up to) 3 puzzles to recommend, in slot order. A key
  * that equals the row's own key means "most recent of the same puzzle, excluding the current one". Resolution depends
  * on the kind of puzzle referenced:
  *   - crossword: the most recent crossword of that series, using the supplied API lookup (never the current article)
  *   - iframe game: date arithmetic, no CAPI. Any puzzle => today (London), except the one being played when it is
  *     itself today's, which would just repeat the page: that one => the day before.
  *
  * A key without a catalogue entry is simply left out of the result, so the rail shows fewer cards rather than failing.
  */
object PuzzleRecommendations extends GuLogging {

  /** Static card metadata for a recommendable puzzle. */
  private sealed trait Card {
    def key: String
    def title: String
    def backgroundColour: String
  }

  private case class CrosswordCard(
      key: String,
      title: String,
  ) extends Card {
    val backgroundColour = "#FCE1CE"
  }

  private case class IframeCard(
      key: String,
      title: String,
      `type`: String,
      set: String,
      group: String,
      backgroundColour: String,
  ) extends Card

  private val London = ZoneId.of("Europe/London")

  def londonToday(): LocalDate = LocalDate.now(London)

  /** The label of a card: "Today" for the current day (in London), otherwise the short date, e.g. "Sat 10 Oct". The
    * same wording as the Puzzles & games archive pages, for every card in the rail: no "Yesterday" and no crossword
    * numbers.
    */
  private[controllers] def cadenceFor(date: LocalDate, today: LocalDate): String =
    if (date == today) "Today"
    else {
      val weekday = date.getDayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)
      val month = date.getMonth.getDisplayName(TextStyle.SHORT, Locale.UK).take(3)
      s"$weekday ${date.getDayOfMonth} $month"
    }

  val LogicPuzzlesGroup = "logic-puzzles"
  val WordGamesGroup = "word-games"
  val TriviaAndQuizzesGroup = "trivia-and-quizzes"

  private val crosswordCards: Seq[CrosswordCard] = Seq(
    CrosswordCard("quick", "Quick crossword"),
    CrosswordCard("mini", "Mini crossword"),
    CrosswordCard("cryptic", "Cryptic crossword"),
    CrosswordCard("weekend", "Weekend crossword"),
    CrosswordCard("quick-cryptic", "Quick cryptic crossword"),
    CrosswordCard("quiptic", "Quiptic crossword"),
    CrosswordCard("prize", "Prize crossword"),
    CrosswordCard("sunday-quick", "Sunday quick crossword"),
    CrosswordCard("genius", "Genius crossword"),
    CrosswordCard("special", "Special crossword"),
  )

  private val iframeCards: Seq[IframeCard] = Seq(
    IframeCard("sudoku-easy", "Easy sudoku", "sudoku", "easy", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard("sudoku-medium", "Medium sudoku", "sudoku", "medium", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard("sudoku-hard", "Hard sudoku", "sudoku", "hard", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard("sudoku-killer", "Killer sudoku", "sudoku", "killer", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard("word-wheel", "Word wheel", "word-wheel", "all", WordGamesGroup, "#F9D4E8"),
    IframeCard("wordiply", "Wordiply", "wordiply", "all", WordGamesGroup, "#F8D0C9"),
    IframeCard("film-reveal", "Film reveal", "film-reveal", "all", TriviaAndQuizzesGroup, "#F3FBFB"),
    IframeCard("on-the-ball", "On the ball", "on-the-ball", "all", TriviaAndQuizzesGroup, "#F3FBFB"),
    IframeCard("wordbox", "Wordbox", "wordbox", "all", WordGamesGroup, "#F9D4E8"),
    IframeCard("colour-connect-easy", "Easy colour connect", "colour-connect", "easy", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard(
      "colour-connect-medium",
      "Medium colour connect",
      "colour-connect",
      "medium",
      LogicPuzzlesGroup,
      "#CDECFB",
    ),
    IframeCard("colour-connect-hard", "Hard colour connect", "colour-connect", "hard", LogicPuzzlesGroup, "#CDECFB"),
    IframeCard("impostors", "Impostors", "impostors", "all", TriviaAndQuizzesGroup, "#F3FBFB"),
  )

  private val crosswordCatalogue: Map[String, CrosswordCard] = crosswordCards.map(c => c.key -> c).toMap
  private val iframeCatalogue: Map[String, IframeCard] = iframeCards.map(c => c.key -> c).toMap

  /** The design table: puzzle being played -> the 3 puzzles to recommend, in slot order. A key equal to the row's own
    * key means "most recent, excluding the current one".
    */
  val Table: Map[String, Seq[String]] = Map(
    "mini" -> Seq("mini", "quick", "cryptic"),
    "quick" -> Seq("quick", "mini", "cryptic"),
    "cryptic" -> Seq("cryptic", "quick", "quick-cryptic"),
    "quick-cryptic" -> Seq("quick-cryptic", "cryptic", "quick"),
    "weekend" -> Seq("weekend", "quick", "mini"),
    "prize" -> Seq("cryptic", "quick-cryptic", "quick"),
    "quiptic" -> Seq("cryptic", "quick-cryptic", "quick"),
    "genius" -> Seq("cryptic", "quick-cryptic", "quick"),
    "special" -> Seq("cryptic", "quick-cryptic", "quick"),
    "sunday-quick" -> Seq("quick", "mini", "cryptic"),
    "word-wheel" -> Seq("word-wheel", "quick", "mini"),
    "wordiply" -> Seq("mini", "word-wheel", "sudoku-easy"),
    "sudoku-easy" -> Seq("sudoku-easy", "sudoku-medium", "mini"),
    "sudoku-medium" -> Seq("sudoku-medium", "sudoku-hard", "quick"),
    "sudoku-hard" -> Seq("sudoku-hard", "sudoku-medium", "quick"),
    "sudoku-killer" -> Seq("sudoku-killer", "sudoku-hard", "sudoku-medium"),
    "on-the-ball" -> Seq("on-the-ball", "film-reveal", "quick"),
    "film-reveal" -> Seq("film-reveal", "on-the-ball", "quick"),
    // PZLR games may only be recommended on their own pages, which are gated, until they launch.
    "wordbox" -> Seq("wordbox", "word-wheel", "quick"),
    "colour-connect-easy" -> Seq("colour-connect-easy", "colour-connect-medium", "sudoku-easy"),
    "colour-connect-medium" -> Seq("colour-connect-medium", "colour-connect-hard", "sudoku-medium"),
    "colour-connect-hard" -> Seq("colour-connect-hard", "colour-connect-medium", "sudoku-hard"),
    "impostors" -> Seq("impostors", "film-reveal", "quick"),
  )

  /** The design table for archive pages: the archived puzzle -> the 3 puzzles to recommend, in slot order. An archive
    * has no "current" instance, so a row never repeats its own puzzle.
    */
  val ArchiveTable: Map[String, Seq[String]] = Map(
    "mini" -> Seq("quick", "cryptic", "quick-cryptic"),
    "quick" -> Seq("mini", "cryptic", "quick-cryptic"),
    "cryptic" -> Seq("quick", "mini", "quick-cryptic"),
    "quick-cryptic" -> Seq("cryptic", "quick", "mini"),
    "weekend" -> Seq("quick", "cryptic", "mini"),
    "prize" -> Seq("cryptic", "quick", "mini"),
    "quiptic" -> Seq("cryptic", "quick", "mini"),
    "genius" -> Seq("cryptic", "quick", "mini"),
    "special" -> Seq("cryptic", "quick", "mini"),
    "sunday-quick" -> Seq("quick", "mini", "cryptic"),
    "word-wheel" -> Seq("mini", "quick", "sudoku-easy"),
    "wordiply" -> Seq("word-wheel", "quick", "sudoku-medium"),
    "sudoku-easy" -> Seq("sudoku-medium", "sudoku-hard", "quick"),
    "sudoku-medium" -> Seq("sudoku-easy", "sudoku-hard", "quick"),
    "sudoku-hard" -> Seq("sudoku-medium", "sudoku-killer", "quick"),
    "sudoku-killer" -> Seq("sudoku-medium", "sudoku-hard", "quick"),
    "on-the-ball" -> Seq("film-reveal", "quick", "sudoku-medium"),
    "film-reveal" -> Seq("on-the-ball", "quick", "sudoku-medium"),
    "wordbox" -> Seq("word-wheel", "quick", "sudoku-easy"),
    "colour-connect-easy" -> Seq("colour-connect-medium", "colour-connect-hard", "sudoku-easy"),
    "colour-connect-medium" -> Seq("colour-connect-easy", "colour-connect-hard", "sudoku-medium"),
    "colour-connect-hard" -> Seq("colour-connect-medium", "colour-connect-easy", "sudoku-hard"),
    "impostors" -> Seq("film-reveal", "on-the-ball", "quick"),
  )

  /** Used for any puzzle without a row in [[Table]] (e.g. everyman, speedy, azed): one puzzle from each group. */
  val Default: Seq[String] = Seq("quick", "sudoku-easy", "word-wheel")

  /** Most recent crossword of a series, as needed to build a card. */
  case class LatestCrossword(
      crosswordType: String,
      number: Int,
      date: Option[LocalDate] = None,
      gameUrl: Option[String] = None,
  )

  /** Looks up the most recent crossword of `set`, ignoring the article whose CAPI id is `excludeId`. */
  type CrosswordLookup = (String, Option[String]) => Future[Option[LatestCrossword]]

  /** The recommendations for the puzzle `currentKey`, with the current crossword article id (if the current page is a
    * crossword) and the `date` (yyyy-MM-dd) of the current page. `today` is the current day in London, which the cards'
    * labels are relative to. Always succeeds: anything that cannot be resolved is left out.
    */
  def resolve(
      currentKey: String,
      currentId: Option[String],
      date: String,
      lookup: CrosswordLookup,
      today: LocalDate = londonToday(),
  )(implicit
      ec: ExecutionContext,
  ): Future[Seq[PuzzleItem]] = {
    resolveKeys(keysFor(currentKey), currentKey, currentId, date, lookup, today)
  }

  /** The recommendations for the archive of the puzzle `archivedKey`, as of `date` (yyyy-MM-dd). Uses [[ArchiveTable]]
    * and, as there is no current page, never excludes an article.
    */
  def resolveForArchive(
      archivedKey: String,
      date: String,
      lookup: CrosswordLookup,
      today: LocalDate = londonToday(),
  )(implicit
      ec: ExecutionContext,
  ): Future[Seq[PuzzleItem]] =
    resolveKeys(archiveKeysFor(archivedKey), archivedKey, None, date, lookup, today)

  private def resolveKeys(
      keys: Seq[String],
      currentKey: String,
      currentId: Option[String],
      date: String,
      lookup: CrosswordLookup,
      today: LocalDate,
  )(implicit ec: ExecutionContext): Future[Seq[PuzzleItem]] =
    Future.sequence(keys.map(key => resolveSlot(key, currentKey, currentId, date, lookup, today))).map(_.flatten)

  /** Puzzles pages use the API's destination verbatim, including article-style crossword URLs. */
  def apiLookup(api: PuzzlesArchiveApi)(implicit ec: ExecutionContext): CrosswordLookup =
    (set, excludeId) =>
      PuzzlesArchiveBuilder
        .apiType("crossword", set)
        .fold(Future.successful(Option.empty[LatestCrossword])) { puzzleType =>
          val today = londonToday()
          api
            .get(today.minusDays(62), today, puzzleType)
            .map { items =>
              items
                .filter(_.puzzleType == puzzleType)
                .sortBy(_.publishDate)
                .reverse
                .flatMap { item =>
                  item.gameUrl
                    .filter(_.trim.nonEmpty)
                    .filterNot(url => excludeId.exists(id => url.stripPrefix("/") == id))
                    .map(url =>
                      LatestCrossword(set, 0, Try(LocalDate.parse(item.publishDate.take(10))).toOption, Some(url)),
                    )
                }
                .headOption
            }
            .recover { case NonFatal(error) =>
              log.warn(s"Failed to fetch '$set' recommendations from the Puzzles API", error)
              None
            }
        }

  /** The [[CrosswordLookup]] backed by CAPI. Failures are logged and degrade to "no card". */
  def capiLookup(contentApiClient: ContentApiClient)(implicit ec: ExecutionContext): CrosswordLookup =
    (set, excludeId) =>
      LocalJsonPuzzlesLayoutProvider.CrosswordSeriesTags
        .get(set)
        .fold(Future.successful(Option.empty[LatestCrossword])) { tag =>
          // Fetch 2 so the current article can be skipped when it is itself the newest of its series.
          val query = SearchQuery()
            .contentType("crossword")
            .tag(tag)
            .useDate("newspaper-edition")
            .orderBy("newest")
            .pageSize(2)
            .showFields("all")

          contentApiClient
            .getResponse(query)
            .map { response =>
              response.results
                .filterNot(content => excludeId.contains(content.id))
                .flatMap(_.crossword)
                .headOption
                .map { crossword =>
                  LatestCrossword(
                    CamelCase.toHyphenated(crossword.`type`.name),
                    crossword.number,
                    Try(LocalDate.parse(crossword.date.toJoda.toString("yyyy-MM-dd"))).toOption,
                  )
                }
            }
            .recover { case NonFatal(error) =>
              log.warn(s"Failed to fetch latest '$set' crossword for puzzle recommendations", error)
              None
            }
        }

  private[controllers] def keysFor(currentKey: String): Seq[String] =
    Table.getOrElse(currentKey, Default.filterNot(_ == currentKey))

  private[controllers] def archiveKeysFor(archivedKey: String): Seq[String] =
    ArchiveTable.getOrElse(archivedKey, Default.filterNot(_ == archivedKey))

  private def resolveSlot(
      key: String,
      currentKey: String,
      currentId: Option[String],
      date: String,
      lookup: CrosswordLookup,
      today: LocalDate,
  )(implicit ec: ExecutionContext): Future[Option[PuzzleItem]] =
    (crosswordCatalogue.get(key), iframeCatalogue.get(key)) match {
      case (Some(card), _) =>
        lookup(card.key, currentId)
          .map(_.map(latest => crosswordItem(card, latest, today)))
          .recover { case NonFatal(_) => None }
      case (_, Some(card)) =>
        // Today's puzzle is what is recommended, unless it is the one already being played.
        val isPlayingToday = key == currentKey && date == today.toString
        val targetDate = if (isPlayingToday) previousDay(date) else Some(today.toString)
        Future.successful(targetDate.map(iframeItem(card, _, today)))
      case _ => Future.successful(None)
    }

  private def previousDay(date: String): Option[String] =
    Try(LocalDate.parse(date).minusDays(1).toString).toOption

  /** The card links to the most recent crossword of the series (by number), and is labelled with that crossword's date
    * like every other card. A crossword whose date is unknown has no label rather than a wrong one.
    */
  private def crosswordItem(card: CrosswordCard, latest: LatestCrossword, today: LocalDate): PuzzleItem =
    PuzzleItem(
      id = s"crossword-${card.key}",
      title = card.title,
      `type` = "crossword",
      set = card.key,
      cardVariant = "compact",
      cadence = latest.date.map(cadenceFor(_, today)),
      url = latest.gameUrl.orElse(Some(s"/crosswords/${latest.crosswordType}/${latest.number}")),
      backgroundColour = Some(card.backgroundColour),
      date = latest.date.map(_.toString),
    )

  private def iframeItem(card: IframeCard, date: String, today: LocalDate): PuzzleItem =
    PuzzleItem(
      id = card.key,
      title = card.title,
      `type` = card.`type`,
      set = card.set,
      cardVariant = "compact",
      cadence = Try(LocalDate.parse(date)).toOption.map(cadenceFor(_, today)),
      url = Some(s"/puzzles-and-games/${card.group}/${card.key}/$date"),
      backgroundColour = Some(card.backgroundColour),
      date = Some(date),
    )
}
