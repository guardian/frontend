package controllers

import model.dotcomrendering.{
  PuzzleContainer,
  PuzzleItem,
  PuzzlesArchive,
  PuzzlesArchiveItem,
  PuzzlesArchivePuzzle,
  PuzzlesLayout,
}

object PuzzlesArchiveBuilder {
  private val apiTypes: Map[(String, String), String] = Map(
    ("crossword", "quick") -> "CROSSWORD_QUICK",
    ("crossword", "genius") -> "CROSSWORD_GENIUS",
    ("crossword", "mini") -> "CROSSWORD_MINI",
    ("crossword", "maxi") -> "CROSSWORD_MAXI",
    ("crossword", "cryptic") -> "CROSSWORD_CRYPTIC",
    ("crossword", "weekend") -> "CROSSWORD_WEEKEND",
    ("crossword", "quick-cryptic") -> "CROSSWORD_QUICKCRYPTIC",
    ("crossword", "quiptic") -> "CROSSWORD_QUIPTIC",
    ("crossword", "prize") -> "CROSSWORD_PRIZE",
    ("crossword", "sunday-quick") -> "CROSSWORD_SUNDAYQUICK",
    ("sudoku", "easy") -> "SUDOKU_EASY",
    ("sudoku", "medium") -> "SUDOKU_MEDIUM",
    ("sudoku", "hard") -> "SUDOKU_HARD",
    ("sudoku", "killer") -> "SUDOKU_KILLER",
    ("word-wheel", "all") -> "WORDWHEEL",
    ("film-reveal", "all") -> "FILMREVEAL",
    ("on-the-ball", "all") -> "ONTHEBALL",
    ("wordbox", "all") -> "WORDBOX_MEDIUM",
    ("colour-connect", "easy") -> "COLOURCONNECT_EASY",
    ("colour-connect", "medium") -> "COLOURCONNECT_MEDIUM",
    ("colour-connect", "hard") -> "COLOURCONNECT_HARD",
    ("impostors", "all") -> "IMPOSTORS_MEDIUM",
  )

  private val archiveStartDates: Map[String, String] = Map(
    "CROSSWORD_CRYPTIC" -> "1999-06-24",
    "CROSSWORD_MINI" -> "2025-12-17",
    "CROSSWORD_MAXI" -> "2026-01-01",
    "CROSSWORD_PRIZE" -> "1999-06-26",
    "CROSSWORD_QUICK" -> "1999-06-24",
    "CROSSWORD_QUICKCRYPTIC" -> "2024-04-06",
    "CROSSWORD_QUIPTIC" -> "1999-11-23",
    "CROSSWORD_SUNDAYQUICK" -> "2025-04-27",
    "CROSSWORD_WEEKEND" -> "2017-03-07",
    "SUDOKU_EASY" -> "2025-05-07",
    "SUDOKU_MEDIUM" -> "2025-05-07",
    "SUDOKU_HARD" -> "2025-05-07",
    "SUDOKU_KILLER" -> "2025-05-07",
    "WORDWHEEL" -> "2025-05-07",
    "ONTHEBALL" -> "2025-10-01",
    "FILMREVEAL" -> "2025-10-07",
  )

  def apiType(puzzleType: String, set: String): Option[String] = apiTypes.get((puzzleType, set))

  case class Selection(
      category: String,
      title: String,
      description: String,
      puzzle: PuzzlesArchivePuzzle,
      puzzles: Seq[PuzzlesArchivePuzzle],
      apiType: String,
  )

  private def items(container: PuzzleContainer): Seq[PuzzleItem] =
    container.content.items.flatten ++ container.content.nestedContainers.flatMap(items)

  private def archiveItems(container: PuzzleContainer): Seq[PuzzleItem] =
    if (container.id == "crosswords") container.content.archiveChoices.getOrElse(Nil)
    else items(container)

  private def toPuzzle(
      category: String,
      item: PuzzleItem,
      includeStartDates: Boolean = false,
  ): Option[(PuzzlesArchivePuzzle, String)] =
    apiTypes.get((item.`type`, item.set)).map { apiType =>
      val segment = item.slug.flatMap(_.split('/').lastOption).getOrElse(item.set)
      val path = s"/puzzles-and-games/$category/$segment/archive"
      PuzzlesArchivePuzzle(
        item.id,
        item.title,
        apiType,
        item.slug,
        item.set,
        path,
        if (includeStartDates) archiveStartDates.get(apiType) else None,
      ) -> apiType
    }

  private val archiveCategories = Seq("crosswords", "word-games", "logic-puzzles", "trivia-and-quizzes")

  private def matchesValue(id: String, set: String, slug: Option[String], value: String): Boolean =
    id == value || set == value || slug.exists(_.split('/').lastOption.contains(value))

  /** Whether `value`, from the query string or the path, identifies `puzzle`. */
  def matches(puzzle: PuzzlesArchivePuzzle, value: String): Boolean =
    matchesValue(puzzle.id, puzzle.set, puzzle.slug, value)

  /** The path of the archive page that lists every puzzle in `category`. */
  def categoryArchivePath(category: String): String = s"/puzzles-and-games/$category/archive"

  /** Whether `value` identifies a puzzle listed in `category`, whether or not that puzzle has an archive. Puzzles
    * without an archive have no entry in `apiTypes`, so they can be known to the layout yet never appear in an archive
    * page's choices.
    */
  def isKnownPuzzle(layout: PuzzlesLayout, category: String, value: String): Boolean =
    layout.containers
      .find(_.id == category)
      .toSeq
      .flatMap(items)
      .exists(item => matchesValue(item.id, item.set, item.slug, value))

  /** The path of every puzzle's own archive page, e.g. `/puzzles-and-games/crosswords/quick/archive`. */
  def archivePaths(layout: PuzzlesLayout): Seq[String] =
    layout.containers
      .filter(container => archiveCategories.contains(container.id))
      .flatMap(container =>
        archiveItems(container).flatMap(toPuzzle(container.id, _)).map { case (puzzle, _) => puzzle.path },
      )
      .distinct

  /** The path of the archive page for the puzzle with this `set` in `category`, if it has one. */
  def archivePathFor(layout: PuzzlesLayout, category: String, set: String): Option[String] =
    layout.containers
      .find(_.id == category)
      .toSeq
      .flatMap(archiveItems)
      .flatMap(toPuzzle(category, _))
      .collectFirst { case (puzzle, _) if puzzle.set == set => puzzle.path }

  def select(
      layout: PuzzlesLayout,
      category: String,
      selected: Option[String],
      includeStartDates: Boolean = false,
  ): Option[Selection] = {
    val container = layout.containers.find(_.id == category)
    val candidates = container.toSeq.flatMap(archiveItems).flatMap(toPuzzle(category, _, includeStartDates))
    val chosen = selected
      .flatMap(value => candidates.find { case (puzzle, _) => matches(puzzle, value) })
      .orElse(candidates.headOption)

    chosen.map { case (puzzle, apiType) =>
      val (title, description) = category match {
        case "crosswords" =>
          "Crosswords" -> "Play the full archive of crosswords from the Guardian. Track your progress of what you've played and started."
        case "word-games" =>
          "Word games" -> "Play the full archive of word games from the Guardian. Track your progress of what you've played and started."
        case "logic-puzzles" =>
          "Logic puzzles" -> "Play the full archive of logic puzzles from the Guardian. Track your progress of what you've played and started."
        case "trivia-and-quizzes" =>
          "Trivia & quizzes" -> "Play the full archive of trivia and quizzes from the Guardian. Track your progress of what you've played and started."
        case _ => container.map(_.title).getOrElse("Puzzles") -> "Choose a puzzle from our archive."
      }
      Selection(category, title, description, puzzle, candidates.map(_._1), apiType)
    }
  }

  def destination(selection: Selection, item: PuzzlesApiItem): String =
    if (selection.puzzle.puzzleType.startsWith("CROSSWORD_"))
      item.gameUrl
        .filter(_.trim.nonEmpty)
        .getOrElse(
          throw new IllegalArgumentException("Crossword archive item is missing gameUrl"),
        )
    else {
      val slug = selection.puzzle.slug.flatMap(_.split('/').lastOption).getOrElse(selection.puzzle.id)
      s"/puzzles-and-games/${selection.category}/$slug/${item.publishDate.take(10)}"
    }

  /** The key of the puzzle being browsed, used to look up its "More from Puzzles & games" recommendations. */
  def relatedPuzzleKey(selection: Selection): String =
    if (selection.category == "crosswords") selection.puzzle.set
    else selection.puzzle.slug.flatMap(_.split('/').lastOption).getOrElse(selection.puzzle.id)

  /** Every archive item, wherever it is listed (the month's calendar or the recent cards), is built here so that none
    * of them can drop a field such as the game status.
    */
  private def archiveItem(selection: Selection, item: PuzzlesApiItem): PuzzlesArchiveItem =
    PuzzlesArchiveItem(
      item.puzzleType,
      item.publishDate.take(10),
      item.progress,
      item.setterName,
      destination(selection, item),
      item.gameStatus,
      item.isWithinFreeWindow,
      item.hasPremiumEntitlement,
    )

  def build(
      selection: Selection,
      year: Int,
      month: Int,
      items: Seq[PuzzlesApiItem],
      hasError: Boolean,
      moreFrom: Seq[PuzzleItem],
      recentItems: Option[Seq[PuzzlesApiItem]] = None,
  ): PuzzlesArchive = {
    // Missing crossword destinations must not become fabricated links in either list.
    def playable(values: Seq[PuzzlesApiItem]): Seq[PuzzlesApiItem] =
      values.filter(item =>
        item.puzzleType == selection.apiType &&
          (!selection.apiType.startsWith("CROSSWORD_") || item.gameUrl.exists(_.trim.nonEmpty)),
      )

    PuzzlesArchive(
      category = selection.category,
      title = selection.title,
      description = selection.description,
      selectedPuzzle = selection.puzzle,
      puzzles = selection.puzzles,
      year = year,
      month = month,
      items = playable(items).map(archiveItem(selection, _)),
      hasError = hasError,
      moreFrom = moreFrom,
      recentItems = playable(recentItems.getOrElse(items))
        .sortBy(_.publishDate)
        .reverse
        .take(3)
        .map(archiveItem(selection, _)),
    )
  }
}
