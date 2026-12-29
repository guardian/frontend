package controllers

import ab.{MaxiCrosswordExperiment, PuzzlesHubV3Experiment, PzlrGamesExperiment}
import common.ImplicitControllerExecutionContext
import implicits.{HtmlFormat, JsonFormat}
import implicits.Requests.RichRequestHeader
import model.dotcomrendering.{
  DotcomPuzzlePageRenderingDataModel,
  DotcomPuzzlesPageRenderingDataModel,
  PuzzlePageInstance,
  PuzzleProgressIdentity,
}
import model.{ApplicationContext, CacheTime, Cached, Cors, NoCache, TinyResponse}
import play.api.libs.ws.WSClient
import play.api.libs.json.Json
import play.api.mvc._
import renderers.DotcomRenderingService
import staticpages.StaticPages

import java.time.{LocalDate, YearMonth, ZoneId}
import scala.concurrent.Future
import scala.util.Try
import scala.util.control.NonFatal

class PuzzlesPageController(
    wsClient: WSClient,
    puzzlesLayoutProvider: PuzzlesLayoutProvider,
    puzzlesArchiveApi: PuzzlesArchiveApi,
    puzzlesProgressApi: PuzzlesProgressApi,
    remoteRenderer: DotcomRenderingService,
    puzzlesGameApi: PuzzlesGameApi,
    puzzlesNewsletters: PuzzlesNewsletters,
    val controllerComponents: ControllerComponents,
)(implicit context: ApplicationContext)
    extends BaseController
    with ImplicitControllerExecutionContext {

  private def notFound(implicit request: RequestHeader): Future[Result] =
    Future.successful(
      Cached(CacheTime.NotFound)(Cached.WithoutRevalidationResult(NotFound)),
    )

  private def layoutForRequest(implicit request: RequestHeader) = {
    val layout =
      if (MaxiCrosswordExperiment.isEnabled) puzzlesLayoutProvider.getLayoutWithMaxi()
      else puzzlesLayoutProvider.getLayout()
    if (PzlrGamesExperiment.isEnabled) layout else layout.map(PzlrGames.withoutPzlr)
  }

  private def isMaxiArchive(category: String, puzzle: String): Boolean =
    category == "crosswords" && Set("maxi", "archive-maxi", "crossword-maxi").contains(puzzle)

  private def noStoreMaxiArchive(result: Result): Result =
    NoCache(result).withHeaders("Surrogate-Control" -> "no-store")

  private def isPzlrGame(slug: String): Boolean = PzlrGames.Slugs.contains(slug)

  /** PZLR responses depend on the reader's test group, so the CDN must not share them between groups. */
  private def noStorePzlrGame(result: Result): Result =
    NoCache(result).withHeaders("Surrogate-Control" -> "no-store")

  def renderPuzzles(): Action[AnyContent] =
    Action.async { implicit request =>
      request.getRequestFormat match {
        case HtmlFormat =>
          val page = StaticPages.dcrSimplePuzzlesPage(request.path)

          layoutForRequest.flatMap { layout =>
            val renderingData = DotcomPuzzlesPageRenderingDataModel(page, layout, request)
            remoteRenderer.getPuzzlesPage(
              wsClient,
              DotcomPuzzlesPageRenderingDataModel.toJson(renderingData),
            )
          }

        case _ => notFound
      }
    }

  def renderPuzzlesJson(): Action[AnyContent] =
    Action.async { implicit request =>
      request.getRequestFormat match {
        case JsonFormat =>
          val page = StaticPages.dcrSimplePuzzlesPage(request.path)

          layoutForRequest.map { layout =>
            val renderingData = DotcomPuzzlesPageRenderingDataModel(page, layout, request)
            common
              .renderJson(DotcomPuzzlesPageRenderingDataModel.toJson(renderingData), page)
              .as("application/json")
          }

        case _ => notFound
      }
    }

  def puzzlesProgress(): Action[AnyContent] =
    Action.async { implicit request =>
      val today = LocalDate.now(ZoneId.of("Europe/London"))
      puzzlesProgressApi
        .query(
          today,
          PuzzlesPageController.ProgressPuzzleTypes,
          request.headers.get("Authorization"),
        )
        .map(items => Ok(Json.toJson(PuzzlesApiResponse(items))))
        .recover { case _ => BadGateway(Json.obj("message" -> "Failed to retrieve puzzle progress")) }
        .map(result => Cors(NoCache(result)))
    }

  def puzzlesDataOptions(): Action[AnyContent] = Action { implicit request =>
    TinyResponse.noContent(Some("GET, OPTIONS"))
  }

  /** Look up the selected game with the reader's token. Personalised results must never be cached.
    *
    * Not gated by experiments: DCR calls it on `ajaxUrl`, another domain, which doesn't receive the reader's test
    * participation. Gated games are hidden by their pages instead.
    */
  def puzzleGame(slug: String, date: String): Action[AnyContent] =
    Action.async { implicit request =>
      val crosswordType =
        if (slug.startsWith("crossword-")) PuzzlesArchiveBuilder.apiType("crossword", slug.stripPrefix("crossword-"))
        else None
      val selection = for {
        puzzleType <- crosswordType.orElse(PuzzlesPageController.PuzzleTypesBySlug.get(slug))
        parsedDate <- Try(LocalDate.parse(date)).toOption
      } yield puzzleType -> parsedDate

      val result = selection match {
        case None                           => Future.successful(NotFound)
        case Some((puzzleType, parsedDate)) =>
          puzzlesGameApi
            .get(puzzleType, parsedDate, request.headers.get(AUTHORIZATION))
            .map {
              // The crossword page already has the grid, so it can use the game's status without a gameUrl.
              case Some(game) if crosswordType.isDefined || game.gameUrl.exists(_.trim.nonEmpty) =>
                Ok(Json.toJson(game))
              case _ => NotFound
            }
            .recover {
              case PuzzlesGameApiError(status) if status == 401 || status == 403 =>
                Status(status)(Json.obj("message" -> "Not authorised"))
              case NonFatal(_) => BadGateway(Json.obj("message" -> "Failed to retrieve puzzle"))
            }
      }
      result.map(response => Cors(NoCache(response)))
    }

  def puzzleGameOptions(slug: String, date: String): Action[AnyContent] = puzzlesDataOptions()

  def archiveDataOptions(puzzle: String, year: Int, month: Int): Action[AnyContent] = puzzlesDataOptions()

  def triviaArchiveDataOptions(puzzle: String, year: Int, month: Int): Action[AnyContent] =
    archiveDataOptions(puzzle, year, month)

  def renderCrosswordsArchive(): Action[AnyContent] = renderArchive("crosswords")
  def renderWordGamesArchive(): Action[AnyContent] = renderArchive("word-games")
  def renderLogicPuzzlesArchive(): Action[AnyContent] = renderArchive("logic-puzzles")
  def renderTriviaAndQuizzesArchive(): Action[AnyContent] = renderArchive(PuzzlesPageController.TriviaAndQuizzesGroup)

  // The selected puzzle lives in the path rather than a query parameter, which Fastly strips in CODE/PROD.
  def renderArchiveForPuzzle(category: String, puzzle: String): Action[AnyContent] =
    renderArchive(category, Some(puzzle))

  private def renderArchive(category: String, puzzle: Option[String] = None): Action[AnyContent] =
    Action.async { implicit request =>
      val maxi = puzzle.exists(isMaxiArchive(category, _))
      val pzlr = puzzle.exists(isPzlrGame)
      val result =
        if (maxi && !MaxiCrosswordExperiment.isEnabled) Future.successful(NotFound)
        else if (pzlr && !PzlrGamesExperiment.isEnabled) notFound
        else if (request.getRequestFormat != HtmlFormat)
          notFound
        else
          buildArchive(category, puzzle)
            .flatMap { case (layout, archive) =>
              val unmatched = puzzle.filterNot(value => PuzzlesArchiveBuilder.matches(archive.selectedPuzzle, value))
              // The path names a specific puzzle, so an unknown one is a 404 rather than the category's first puzzle.
              // A puzzle the layout lists but that has no archive (yet) is sent to its category's archive instead.
              if (unmatched.exists(value => PuzzlesArchiveBuilder.isKnownPuzzle(layout, category, value)))
                Future.successful(Redirect(PuzzlesArchiveBuilder.categoryArchivePath(category), FOUND))
              else if (unmatched.isDefined) notFound
              else {
                // A puzzle's own archive page is titled after that puzzle, not after its category.
                val (title, description) =
                  if (puzzle.isDefined)
                    archive.selectedPuzzle.title ->
                      s"Play the full ${archive.selectedPuzzle.title} archive from the Guardian. Track your progress of what you've played and started."
                  else archive.title -> archive.description
                val page = StaticPages.dcrSimplePuzzlesArchivePage(request.path, title, description)
                val renderingData = DotcomPuzzlesPageRenderingDataModel.archive(page, layout, archive, request)
                remoteRenderer.getPuzzlesPage(wsClient, DotcomPuzzlesPageRenderingDataModel.toJson(renderingData))
              }
            }
            .recoverWith { case _: NoSuchElementException => notFound }

      if (maxi) result.map(noStoreMaxiArchive)
      else if (pzlr) result.map(noStorePzlrGame)
      else result
    }

  // Fastly strips unrecognised query parameters. Calendar requests must carry
  // their selection in the path so that CODE/PROD receive the requested month.
  //
  // Not gated by the Maxi or PZLR experiments: DCR calls it on `ajaxUrl`, another domain, which doesn't receive the
  // reader's test participation. Their archive pages are gated instead.
  def archiveDataForMonth(category: String, puzzle: String, year: Int, month: Int): Action[AnyContent] =
    Action.async { implicit request =>
      val maxi = isMaxiArchive(category, puzzle)
      val result =
        Try(YearMonth.of(year, month)).toOption match {
          case None                 => Future.successful(BadRequest)
          case Some(requestedMonth) =>
            buildArchive(
              category,
              Some(puzzle),
              Some(requestedMonth),
              request.headers.get("Authorization"),
              layout =
                if (maxi) Some(puzzlesLayoutProvider.getLayoutWithMaxi())
                else Option.when(isPzlrGame(puzzle))(puzzlesLayoutProvider.getLayout()),
            )
              .map { case (_, archive) =>
                Ok(Json.toJson(archive))
              }
              .recoverWith { case _: NoSuchElementException => notFound }
        }
      result.map(response => Cors(if (maxi) noStoreMaxiArchive(response) else NoCache(response)))
    }

  private def selectedMonth(request: RequestHeader, today: LocalDate): YearMonth = {
    val current = YearMonth.from(today)
    val requested = for {
      year <- request.getQueryString("year").flatMap(value => Try(value.toInt).toOption)
      month <- request.getQueryString("month").flatMap(value => Try(value.toInt).toOption)
      value <- Try(YearMonth.of(year, month)).toOption
    } yield value
    requested.filterNot(_.isAfter(current)).getOrElse(current)
  }

  private def buildArchive(
      category: String,
      puzzle: Option[String] = None,
      requestedMonth: Option[YearMonth] = None,
      authorization: Option[String] = None,
      layout: Option[Future[model.dotcomrendering.PuzzlesLayout]] = None,
  )(implicit
      request: RequestHeader,
  ): Future[(model.dotcomrendering.PuzzlesLayout, model.dotcomrendering.PuzzlesArchive)] = {
    val today = LocalDate.now(ZoneId.of("Europe/London"))
    val selectedYearMonth = requestedMonth
      .map(month => if (month.isAfter(YearMonth.from(today))) YearMonth.from(today) else month)
      .getOrElse(selectedMonth(request, today))

    layout.getOrElse(layoutForRequest).flatMap { layout =>
      val selection = PuzzlesArchiveBuilder
        .select(layout, category, puzzle, includeStartDates = PuzzlesHubV3Experiment.isEnabled)
        .filter { selected =>
          !puzzle.exists(isMaxiArchive(category, _)) || selected.puzzle.set == "maxi"
        }
      selection match {
        case None =>
          Future.failed(
            new NoSuchElementException(
              s"Unknown puzzles archive category: $category",
            ),
          )

        case Some(selection) =>
          val firstDate = selection.puzzle.startDate.map(LocalDate.parse)
          val firstMonth = firstDate.map(YearMonth.from)
          val yearMonth = firstMonth.filter(selectedYearMonth.isBefore).getOrElse(selectedYearMonth)
          val isCurrentMonth = yearMonth == YearMonth.from(today)
          val calendarStart = if (isCurrentMonth) today.minusDays(31) else yearMonth.atDay(1)
          val startDate = firstDate.filter(calendarStart.isBefore).getOrElse(calendarStart)
          val endDate = if (isCurrentMonth) today else yearMonth.atEndOfMonth()
          PuzzleRecommendations
            .resolveForArchive(
              PuzzlesArchiveBuilder.relatedPuzzleKey(selection),
              today.toString,
              PuzzleRecommendations.apiLookup(puzzlesArchiveApi),
            )
            .flatMap { moreFrom =>
              val calendarItems = puzzlesArchiveApi.get(startDate, endDate, selection.apiType, authorization)
              // Recent cards are relative to today, not the calendar's selected month.
              // Reuse the current month's request, which already includes a 31-day lookback.
              val recentItems =
                if (isCurrentMonth) calendarItems
                else puzzlesArchiveApi.get(today.minusDays(31), today, selection.apiType, authorization)

              calendarItems
                .zip(recentItems.recover { case _ => Nil })
                .map { case (items, recent) =>
                  layout -> PuzzlesArchiveBuilder.build(
                    selection,
                    yearMonth.getYear,
                    yearMonth.getMonthValue,
                    items,
                    hasError = false,
                    moreFrom = moreFrom,
                    recentItems = Some(recent),
                  )
                }
                .recover { case _ =>
                  layout -> PuzzlesArchiveBuilder.build(
                    selection,
                    yearMonth.getYear,
                    yearMonth.getMonthValue,
                    Nil,
                    hasError = true,
                    moreFrom = moreFrom,
                  )
                }
            }
      }
    }
  }

  /** Iframe puzzle pages resolve their slug and URL date through GET /game. Crosswords retain their own routes. */
  def renderSudoku(variant: String, date: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PuzzlesPageController.SudokuVariants.contains(variant))
        renderPuzzlePageContent(
          PuzzlesPageController.LogicPuzzlesGroup,
          s"sudoku-$variant",
          PuzzlesPageController.sudokuTitle(variant),
          date,
        )
      else notFound
    }

  def renderSudokuJson(variant: String, date: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PuzzlesPageController.SudokuVariants.contains(variant))
        renderPuzzlePageContentJson(
          PuzzlesPageController.LogicPuzzlesGroup,
          s"sudoku-$variant",
          PuzzlesPageController.sudokuTitle(variant),
          date,
        )
      else notFound
    }

  def redirectSudokuArchive(variant: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PuzzlesPageController.SudokuVariants.contains(variant))
        redirectToArchive(PuzzlesPageController.LogicPuzzlesGroup, s"sudoku-$variant")
      else notFound
    }

  def renderWordWheel(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(
        PuzzlesPageController.WordGamesGroup,
        PuzzlesPageController.WordWheelSlug,
        "Word wheel",
        date,
      )
    }

  def renderWordWheelJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.WordGamesGroup,
        PuzzlesPageController.WordWheelSlug,
        "Word wheel",
        date,
      )
    }

  def redirectWordWheelArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.WordGamesGroup, PuzzlesPageController.WordWheelSlug)
    }

  def renderWordiply(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(
        PuzzlesPageController.WordGamesGroup,
        PuzzlesPageController.WordiplySlug,
        "Wordiply",
        date,
      )
    }

  def renderWordiplyJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.WordGamesGroup,
        PuzzlesPageController.WordiplySlug,
        "Wordiply",
        date,
      )
    }

  def redirectWordiplyArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.WordGamesGroup, PuzzlesPageController.WordiplySlug)
    }

  def renderFilmReveal(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.FilmRevealSlug,
        "Film reveal",
        date,
      )
    }

  def renderFilmRevealJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.FilmRevealSlug,
        "Film reveal",
        date,
      )
    }

  def redirectFilmRevealArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.TriviaAndQuizzesGroup, PuzzlesPageController.FilmRevealSlug)
    }

  def renderOnTheBall(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.OnTheBallSlug,
        "On the ball",
        date,
      )
    }

  def renderOnTheBallJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.OnTheBallSlug,
        "On the ball",
        date,
      )
    }

  def redirectOnTheBallArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.TriviaAndQuizzesGroup, PuzzlesPageController.OnTheBallSlug)
    }

  def renderWordbox(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(PuzzlesPageController.WordGamesGroup, PuzzlesPageController.WordboxSlug, "Wordbox", date)
    }

  def renderWordboxJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.WordGamesGroup,
        PuzzlesPageController.WordboxSlug,
        "Wordbox",
        date,
      )
    }

  def redirectWordboxArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.WordGamesGroup, PuzzlesPageController.WordboxSlug)
    }

  def redirectImpostorsArchive(): Action[AnyContent] =
    Action.async { implicit request =>
      redirectToArchive(PuzzlesPageController.TriviaAndQuizzesGroup, PuzzlesPageController.ImpostorsSlug)
    }

  def redirectColourConnectArchive(variant: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PzlrGames.ColourConnectVariants.contains(variant))
        redirectToArchive(PuzzlesPageController.LogicPuzzlesGroup, s"colour-connect-$variant")
      else notFound
    }

  def renderImpostors(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContent(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.ImpostorsSlug,
        "Impostors",
        date,
      )
    }

  def renderImpostorsJson(date: String): Action[AnyContent] =
    Action.async { implicit request =>
      renderPuzzlePageContentJson(
        PuzzlesPageController.TriviaAndQuizzesGroup,
        PuzzlesPageController.ImpostorsSlug,
        "Impostors",
        date,
      )
    }

  def renderColourConnect(variant: String, date: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PzlrGames.ColourConnectVariants.contains(variant))
        renderPuzzlePageContent(
          PuzzlesPageController.LogicPuzzlesGroup,
          s"colour-connect-$variant",
          PzlrGames.colourConnectTitle(variant),
          date,
        )
      else notFound
    }

  def renderColourConnectJson(variant: String, date: String): Action[AnyContent] =
    Action.async { implicit request =>
      if (PzlrGames.ColourConnectVariants.contains(variant))
        renderPuzzlePageContentJson(
          PuzzlesPageController.LogicPuzzlesGroup,
          s"colour-connect-$variant",
          PzlrGames.colourConnectTitle(variant),
          date,
        )
      else notFound
    }

  /** Temporary (302) redirect to `group`'s archive page, filtered to `slug`. */
  private def redirectToArchive(group: String, slug: String)(implicit request: RequestHeader): Future[Result] = {
    val redirect = Redirect(s"/puzzles-and-games/$group/$slug/archive", FOUND)
    if (!isPzlrGame(slug)) Future.successful(redirect)
    else if (PzlrGamesExperiment.isEnabled) Future.successful(noStorePzlrGame(redirect))
    else notFound.map(noStorePzlrGame)
  }

  private def renderPuzzlePageContent(
      group: String,
      slug: String,
      webTitle: String,
      date: String,
  )(implicit request: RequestHeader): Future[Result] = {
    withPuzzlePageData(group, slug, webTitle, date) { dataModel =>
      remoteRenderer.getPuzzlePage(wsClient, DotcomPuzzlePageRenderingDataModel.toJson(dataModel))
    }
  }

  private def renderPuzzlePageContentJson(
      group: String,
      slug: String,
      webTitle: String,
      date: String,
  )(implicit request: RequestHeader): Future[Result] =
    withPuzzlePageData(group, slug, webTitle, date) { dataModel =>
      Future.successful(
        Cached(CacheTime.NotFound)(
          Cached.WithoutRevalidationResult(
            Ok(DotcomPuzzlePageRenderingDataModel.toJson(dataModel)).as("application/json"),
          ),
        ),
      )
    }

  private def withPuzzlePageData(group: String, slug: String, webTitle: String, date: String)(
      render: DotcomPuzzlePageRenderingDataModel => Future[Result],
  )(implicit request: RequestHeader): Future[Result] =
    if (!isPzlrGame(slug)) withPuzzlePageDataFor(group, slug, webTitle, date)(render)
    else if (!PzlrGamesExperiment.isEnabled) notFound.map(noStorePzlrGame)
    else withPuzzlePageDataFor(group, slug, webTitle, date)(render).map(noStorePzlrGame)

  private def withPuzzlePageDataFor(group: String, slug: String, webTitle: String, date: String)(
      render: DotcomPuzzlePageRenderingDataModel => Future[Result],
  )(implicit request: RequestHeader): Future[Result] = {
    val selection = for {
      puzzleType <- PuzzlesPageController.PuzzleTypesBySlug.get(slug)
      parsedDate <- Try(LocalDate.parse(date)).toOption
    } yield puzzleType -> parsedDate

    selection match {
      case None                           => notFound
      case Some((puzzleType, parsedDate)) =>
        puzzlesGameApi
          .get(puzzleType, parsedDate, None)
          .flatMap {
            case Some(game) if game.gameUrl.exists(_.trim.nonEmpty) =>
              PuzzleRecommendations
                .resolve(
                  slug,
                  currentId = None,
                  date,
                  PuzzleRecommendations.apiLookup(puzzlesArchiveApi),
                )
                .flatMap { recommendations =>
                  val page = StaticPages.dcrSimplePuzzlePage(request.path, webTitle)
                  val instance = PuzzlePageInstance(
                    title = webTitle,
                    puzzleDate = Some(date),
                    gameUrl = game.gameUrl,
                    progressIdentity = Some(PuzzleProgressIdentity(game.puzzleId, game.puzzleType, game.publishDate)),
                    requiresSubscription = Option.when(PuzzlesAccessPolicy.requiresSubscription(parsedDate))(true),
                    moreFromPuzzlesAndGames = recommendations,
                    puzzlesSupporting = puzzlesNewsletters.forGame(usefulLinks = PuzzlesNewsletters.GameLinks),
                  )
                  puzzlesLayoutProvider.getGameCommercialProperties(group).flatMap { commercialProperties =>
                    render(
                      DotcomPuzzlePageRenderingDataModel(page, slug, webTitle, instance, request)
                        .copy(commercialProperties = commercialProperties),
                    )
                  }
                }
            case _ => notFound
          }
          .recover { case NonFatal(_) => NoCache(BadGateway("Failed to retrieve puzzle")) }
    }
  }

}

object PuzzlesPageController {

  val PuzzleTypesBySlug: Map[String, String] = Map(
    "sudoku-easy" -> "SUDOKU_EASY",
    "sudoku-medium" -> "SUDOKU_MEDIUM",
    "sudoku-hard" -> "SUDOKU_HARD",
    "sudoku-killer" -> "SUDOKU_KILLER",
    "word-wheel" -> "WORDWHEEL",
    "wordiply" -> "WORDIPLY",
    "film-reveal" -> "FILMREVEAL",
    "on-the-ball" -> "ONTHEBALL",
  ) ++ PzlrGames.PuzzleTypesBySlug

  val ProgressPuzzleTypes: Seq[String] = Seq(
    "CROSSWORD_GENIUS",
    "CROSSWORD_QUICK",
    "CROSSWORD_MINI",
    "CROSSWORD_CRYPTIC",
    "CROSSWORD_QUICKCRYPTIC",
    "CROSSWORD_WEEKEND",
    "CROSSWORD_PRIZE",
    "CROSSWORD_QUIPTIC",
    "CROSSWORD_SUNDAYQUICK",
    "SUDOKU_EASY",
    "SUDOKU_MEDIUM",
    "SUDOKU_HARD",
    "SUDOKU_KILLER",
    "WORDWHEEL",
    "WORDIPLY",
    "FILMREVEAL",
    "ONTHEBALL",
    "WORDBOX_MEDIUM",
    "COLOURCONNECT_EASY",
    "COLOURCONNECT_MEDIUM",
    "COLOURCONNECT_HARD",
    "IMPOSTORS_MEDIUM",
  )

  val LogicPuzzlesGroup = "logic-puzzles"
  val WordGamesGroup = "word-games"
  val TriviaAndQuizzesGroup = "trivia-and-quizzes"

  /** Accepted sudoku variants for the `/puzzles-and-games/logic-puzzles/sudoku-:variant/:date` route. Play's route
    * regex (`$variant<easy|medium|hard|killer>`) already constrains this at the HTTP layer, but this is re-checked here
    * too since the controller's actions are also exercised directly (bypassing routing) by unit tests, and to guard
    * against this action ever being wired up to a less-constrained route in future.
    */
  val SudokuVariants: Set[String] = Set("easy", "medium", "hard", "killer")

  /** Display title for a sudoku variant. Kept minimal and derived (rather than a curated per-variant map) since DCR
    * owns the canonical puzzle titles in its own `puzzleConfigs.ts` registry; this repo only needs a reasonable,
    * always-correct string for `webTitle` (share-button text) and `instance.title` (the page's rendered heading).
    */
  def sudokuTitle(variant: String): String =
    if (variant == "killer") "Killer sudoku" else s"Sudoku ($variant)"

  val WordWheelSlug = "word-wheel"
  val WordiplySlug = "wordiply"
  val FilmRevealSlug = "film-reveal"
  val OnTheBallSlug = "on-the-ball"
  val WordboxSlug = "wordbox"
  val ImpostorsSlug = "impostors"
}
