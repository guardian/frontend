package controllers

import com.softwaremill.macwire._
import contentapi.{ContentApiClient, SectionsLookUp}
import jobs.{FilterSiteMapJob, SiteMapJob}
import model.ApplicationContext
import play.api.Environment
import play.api.libs.ws.WSClient
import play.api.mvc.ControllerComponents
import services.{ArticleABTestService, SubnavAgent}
import services.eventgraphic.EventGraphicService
import services.newsletters.NewsletterSignupAgent

trait ApplicationsControllers {

  def contentApiClient: ContentApiClient
  def siteMapJob: SiteMapJob
  def filterSiteMapJob: FilterSiteMapJob
  def sectionsLookUp: SectionsLookUp
  def wsClient: WSClient
  def controllerComponents: ControllerComponents
  def environment: Environment
  def subnavAgent: SubnavAgent
  def articleAbTestService: ArticleABTestService
  def newsletterSignupAgent: NewsletterSignupAgent
  def eventGraphicService: EventGraphicService
  implicit def appContext: ApplicationContext

  lazy val remoteRender = wire[renderers.DotcomRenderingService]
  lazy val puzzlesNewsletters = new PuzzlesNewsletters(newsletterSignupAgent)
  lazy val puzzlesLayoutProvider: PuzzlesLayoutProvider =
    new LocalJsonPuzzlesLayoutProvider(environment, puzzlesArchiveApi, newsletterSignupAgent)
  lazy val puzzlesPageController = wire[PuzzlesPageController]
  lazy val puzzlesArchiveApi: PuzzlesArchiveApi = new PuzzlesArchiveApiClient(wsClient)
  lazy val puzzlesGameApi: PuzzlesGameApi = new PuzzlesGameApiClient(wsClient)
  lazy val puzzlesProgressApi: PuzzlesProgressApi = new PuzzlesProgressApiClient(wsClient)
  lazy val puzzlesProgressController = wire[PuzzlesProgressController]
  lazy val puzzlesAccessApi: PuzzlesAccessApi = new PuzzlesAccessApiClient(wsClient)
  lazy val puzzlesAccessController = wire[PuzzlesAccessController]
  lazy val siteMapController = wire[SiteMapController]
  lazy val filterSiteMapController = wire[FilterSiteMapController]
  lazy val dCARAssetsController = wire[DCARAssetsController]
  lazy val crosswordPageController = wire[CrosswordPageController]
  lazy val crosswordSearchController = wire[CrosswordSearchController]
  lazy val crosswordEditionsController = wire[CrosswordEditionsController]
  lazy val tagIndexController = wire[TagIndexController]
  lazy val embedController = wire[EmbedController]
  lazy val AtomPageController = wire[AtomPageController]
  lazy val preferencesController = wire[PreferencesController]
  lazy val newspaperController = wire[NewspaperController]
  lazy val quizController = wire[QuizController]
  lazy val allIndexController = wire[AllIndexController]
  lazy val latestIndexController = wire[LatestIndexController]
  lazy val galleryController = wire[GalleryController]
  lazy val imageContentController = wire[ImageContentController]
  lazy val mediaController = wire[MediaController]
  lazy val interactiveController = wire[InteractiveController]
  lazy val shortUrlsController = wire[ShortUrlsController]
  lazy val indexController = wire[IndexController]
  lazy val siteVerificationController = wire[SiteVerificationController]
  lazy val nx1ConfigController = wire[Nx1ConfigController]
  lazy val componentController = wire[ComponentController]

  // A fake geolocation controller to test it locally
  lazy val geolocationController = wire[FakeGeolocationController]
}
