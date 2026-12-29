package model.dotcomrendering

import common.commercial.EditionCommercialProperties
import common.{CanonicalLink, Edition}
import conf.Configuration
import model.SimplePage
import navigation.{FooterLinks, Nav}
import play.api.libs.json.{JsObject, JsValue, Json, OWrites}
import play.api.mvc.RequestHeader

case class DotcomPuzzlesPageRenderingDataModel(
    id: String,
    editionId: String,
    editionLongForm: String,
    contributionsServiceUrl: String,
    webTitle: String,
    description: Option[String],
    config: JsObject,
    nav: Nav,
    pageFooter: PageFooter,
    commercialProperties: Map[String, EditionCommercialProperties],
    isAdFreeUser: Boolean,
    canonicalUrl: String,
    layout: PuzzlesLayout,
    archive: Option[PuzzlesArchive] = None,
)

case class PuzzlesArchivePuzzle(
    id: String,
    title: String,
    puzzleType: String,
    slug: Option[String],
    set: String,
    /** Path of this puzzle's own archive page, e.g. `/puzzles-and-games/crosswords/quick/archive`. */
    path: String,
    startDate: Option[String] = None,
)

object PuzzlesArchivePuzzle {
  implicit val writes: OWrites[PuzzlesArchivePuzzle] = Json.writes[PuzzlesArchivePuzzle]
}

case class PuzzlesArchiveItem(
    puzzleType: String,
    date: String,
    progress: Int,
    setterName: Option[String],
    url: String,
    gameStatus: Option[String] = None,
    isWithinFreeWindow: Option[Boolean] = None,
    hasPremiumEntitlement: Option[Boolean] = None,
)

object PuzzlesArchiveItem {
  implicit val writes: OWrites[PuzzlesArchiveItem] = Json.writes[PuzzlesArchiveItem]
}

case class PuzzlesArchive(
    category: String,
    title: String,
    description: String,
    selectedPuzzle: PuzzlesArchivePuzzle,
    puzzles: Seq[PuzzlesArchivePuzzle],
    year: Int,
    month: Int,
    items: Seq[PuzzlesArchiveItem],
    hasError: Boolean,
    moreFrom: Seq[PuzzleItem],
    recentItems: Seq[PuzzlesArchiveItem] = Nil,
)
object PuzzlesArchive {
  implicit val writes: OWrites[PuzzlesArchive] = Json.writes[PuzzlesArchive]
}

object DotcomPuzzlesPageRenderingDataModel {
  implicit val writes: OWrites[DotcomPuzzlesPageRenderingDataModel] =
    Json.writes[DotcomPuzzlesPageRenderingDataModel]

  def apply(
      page: SimplePage,
      layout: PuzzlesLayout,
      request: RequestHeader,
  ): DotcomPuzzlesPageRenderingDataModel = {
    val edition = Edition.edition(request)

    DotcomPuzzlesPageRenderingDataModel(
      id = page.metadata.id,
      editionId = edition.id,
      editionLongForm = edition.displayName,
      contributionsServiceUrl = Configuration.contributionsService.url,
      webTitle = page.metadata.webTitle,
      description = page.metadata.description,
      config = DotcomRenderingConfig(page, request, isPreview = false),
      nav = Nav(page, edition, customSubnav = None),
      pageFooter = PageFooter(FooterLinks.getFooterByEdition(edition)),
      commercialProperties = pageCommercialProperties(page) ++ layout.commercialProperties,
      isAdFreeUser = views.support.Commercial.isAdFree(request),
      canonicalUrl = CanonicalLink(request, page.metadata.webUrl),
      layout = layout,
      archive = None,
    )
  }

  def archive(
      page: SimplePage,
      layout: PuzzlesLayout,
      archive: PuzzlesArchive,
      request: RequestHeader,
  ): DotcomPuzzlesPageRenderingDataModel =
    apply(page, layout, request).copy(
      archive = Some(archive),
      // Archives take the sponsor of their category's section on the hub, not of its game pages.
      commercialProperties = pageCommercialProperties(page) ++ layout.containerCommercialProperties(archive.category),
    )

  private def pageCommercialProperties(page: SimplePage): Map[String, EditionCommercialProperties] =
    page.metadata.commercial
      .map(_.perEdition.map { case (key, value) => key.id -> value })
      .getOrElse(Map.empty)

  def toJson(model: DotcomPuzzlesPageRenderingDataModel): JsValue =
    DotcomRenderingUtils.withoutNull(Json.toJson(model))
}
