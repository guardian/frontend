package controllers

import model.dotcomrendering.{PuzzleContainer, PuzzleItem, PuzzlesLayout}

/** The PZLR games (Wordbox, Colour Connect and Impostors), gated by `PzlrGamesExperiment` until launch. */
object PzlrGames {

  /** Puzzle page slug -> Puzzles API type. Each slug is also the id of the game's hub card. */
  val PuzzleTypesBySlug: Map[String, String] = Map(
    "wordbox" -> "WORDBOX_MEDIUM",
    "colour-connect-easy" -> "COLOURCONNECT_EASY",
    "colour-connect-medium" -> "COLOURCONNECT_MEDIUM",
    "colour-connect-hard" -> "COLOURCONNECT_HARD",
    "impostors" -> "IMPOSTORS_MEDIUM",
  )

  val Slugs: Set[String] = PuzzleTypesBySlug.keySet

  val ColourConnectVariants: Set[String] = Set("easy", "medium", "hard")

  def colourConnectTitle(variant: String): String = s"Colour connect ($variant)"

  private val ItemTypes: Set[String] = Set("wordbox", "colour-connect", "impostors")

  private def isPzlr(item: PuzzleItem): Boolean = ItemTypes.contains(item.`type`)

  /** The layout for readers outside the experiment: no PZLR cards or archive links, nor any container that held only
    * them. Everything else keeps its shape.
    */
  def withoutPzlr(layout: PuzzlesLayout): PuzzlesLayout = {
    def filter(container: PuzzleContainer): Option[PuzzleContainer] = {
      val content = container.content
      val items = content.items.flatMap { row =>
        val kept = row.filterNot(isPzlr)
        Option.unless(row.nonEmpty && kept.isEmpty)(kept)
      }
      val nested = content.nestedContainers.flatMap(filter)
      val emptied = content.items.exists(_.nonEmpty) && items.forall(_.isEmpty) && nested.isEmpty
      Option.unless(emptied)(
        container.copy(content =
          content.copy(
            items = items,
            nestedContainers = nested,
            archive = content.archive.filterNot(isPzlr),
            archiveChoices = content.archiveChoices.map(_.filterNot(isPzlr)),
          ),
        ),
      )
    }
    layout.copy(containers = layout.containers.flatMap(filter))
  }
}
