package controllers

import common.ImplicitControllerExecutionContext
import jobs.SiteMapJob
import model.{Cached, NoCache}
import model.Cached.RevalidatableResult
import play.api.mvc.{Action, AnyContent, BaseController, ControllerComponents}
import services.PuzzlesSiteMap

import scala.concurrent.Future

// This controller may return 5xx to allow fastly to serve stale when the agent has no data.
class SiteMapController(
    siteMapJob: SiteMapJob,
    puzzlesLayoutProvider: PuzzlesLayoutProvider,
    val controllerComponents: ControllerComponents,
) extends BaseController
    with ImplicitControllerExecutionContext {

  def renderPuzzlesSiteMap(): Action[AnyContent] =
    Action.async { implicit request =>
      puzzlesLayoutProvider.getLayout().map { layout =>
        // The PZLR archives 404 for crawlers until the games launch.
        val sitemap = PuzzlesSiteMap.xml(PuzzlesArchiveBuilder.archivePaths(PzlrGames.withoutPzlr(layout)))
        Cached(60) {
          RevalidatableResult(Ok(sitemap).as("text/xml; charset=utf-8"), sitemap)
        }
      }
    }

  def renderNewsSiteMap(): Action[AnyContent] =
    Action { implicit request =>
      siteMapJob.siteMaps().map { sitemap =>
        Cached(60) {
          RevalidatableResult(Ok(sitemap.news).as("text/xml; charset=utf-8"), sitemap.news)
        }
      } getOrElse ServiceUnavailable
    }

  def renderVideoSiteMap(): Action[AnyContent] =
    Action { implicit request =>
      siteMapJob.siteMaps().map { sitemap =>
        Cached(60) {
          RevalidatableResult(Ok(sitemap.video).as("text/xml; charset=utf-8"), sitemap.video)
        }
      } getOrElse ServiceUnavailable
    }
}
