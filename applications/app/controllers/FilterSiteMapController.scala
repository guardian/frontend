package controllers

import jobs.FilterSiteMapJob
import model.{Cached, NoCache}
import model.Cached.RevalidatableResult
import play.api.mvc.{Action, AnyContent, BaseController, ControllerComponents, RequestHeader, Result}
import services.FilterSiteMap

// This controller may return 5xx to allow fastly to serve stale when the job has no data.
class FilterSiteMapController(
    filterSiteMapJob: FilterSiteMapJob,
    val controllerComponents: ControllerComponents,
) extends BaseController {

  def renderIndex(): Action[AnyContent] =
    Action { implicit request =>
      filterSiteMapJob.index().map(cached) getOrElse ServiceUnavailable
    }

  def renderRegion(region: String): Action[AnyContent] =
    Action { implicit request =>
      FilterSiteMap.regionFor(region) match {
        case None               => NoCache(NotFound)
        case Some(filterRegion) =>
          filterSiteMapJob.siteMaps() match {
            case None           => ServiceUnavailable
            case Some(sitemaps) => sitemaps.get(filterRegion).map(cached) getOrElse NoCache(NotFound)
          }
      }
    }

  private def cached(sitemap: xml.NodeSeq)(implicit request: RequestHeader): Result =
    Cached(60) {
      RevalidatableResult(Ok(sitemap).as("text/xml; charset=utf-8"), sitemap)
    }
}
