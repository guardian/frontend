package jobs

import app.LifecycleComponent
import common._
import services.FilterSiteMap

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Try}

class FilterSiteMapLifecycle(jobs: JobScheduler, pekkoAsync: PekkoAsync, filterSiteMapJob: FilterSiteMapJob)(implicit
    ec: ExecutionContext,
) extends LifecycleComponent {

  override def start(): Unit = {
    jobs.deschedule("FilterSiteMap")
    jobs.schedule("FilterSiteMap", "0 0/15 * * * ?") {
      filterSiteMapJob.update()
    }

    pekkoAsync.after1s {
      filterSiteMapJob.update()
    }
  }
}

class FilterSiteMapJob(filterSiteMapService: FilterSiteMap) extends GuLogging {
  // None until the first successful refresh; afterwards only regions with articles are present
  private val filterSiteMapContent = Box[Option[Map[FilterSiteMap.Region, xml.NodeSeq]]](None)

  def update()(implicit executionContext: ExecutionContext): Future[Unit] = {
    // Replace both regions together only after every source and page has loaded and passed validation.
    Future
      .fromTry(Try(filterSiteMapService.buildLatestSitemaps()))
      .flatten
      .flatMap {
        case Some(sitemaps) if sitemaps.isEmpty =>
          Future.failed(new IllegalStateException("Every Filter sitemap region is empty"))
        case Some(sitemaps) => Future.successful(filterSiteMapContent.send(Some(sitemaps)))
        case None           => Future.unit
      }
      .andThen { case Failure(error) =>
        log.error("Failed to refresh Filter sitemaps; retaining the last successful result", error)
      }
  }

  def index(): Option[xml.NodeSeq] =
    filterSiteMapContent().map(sitemaps => FilterSiteMap.index(sitemaps.keys.toSeq))

  def siteMaps(): Option[Map[FilterSiteMap.Region, xml.NodeSeq]] = filterSiteMapContent()
}
