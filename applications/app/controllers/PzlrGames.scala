package controllers

/** The PZLR games (Wordbox and Colour Connect), gated by `PzlrGamesExperiment` until launch. */
object PzlrGames {

  /** Puzzle page slug -> Puzzles API type. */
  val PuzzleTypesBySlug: Map[String, String] = Map(
    "wordbox" -> "WORDBOX_MEDIUM",
    "colour-connect-easy" -> "COLOURCONNECT_EASY",
    "colour-connect-medium" -> "COLOURCONNECT_MEDIUM",
    "colour-connect-hard" -> "COLOURCONNECT_HARD",
  )

  val Slugs: Set[String] = PuzzleTypesBySlug.keySet

  val ColourConnectVariants: Set[String] = Set("easy", "medium", "hard")

  def colourConnectTitle(variant: String): String = s"Colour connect ($variant)"
}
