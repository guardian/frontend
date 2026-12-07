package services

import app.LifecycleComponent
import com.gu.facia.api.CustomSubnavService
import com.gu.facia.api.models.PublicationStatus
import com.gu.facia.api.models.PublicationStatus.{Draft, Live}
import com.gu.facia.client.ApiClient
import com.gu.facia.client.models.TargetedPageType.{Article, HasTag}
import com.gu.facia.client.models.{CustomSubnav, CustomSubnavConfig}
import common._
import fronts.FrontsApi
import model.{ApplicationIdentity, Content}
import play.api.inject.ApplicationLifecycle

import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success}

/** SubnavAgent is a cache for the custom subnav config.
  *
  * The config is authored in CMS Fronts and describes bespoke sub-navigations that can be targeted at specific fronts,
  * articles or tags. It is pulled from a single file in S3 in the CMS Fronts AWS account (via the Fronts API client).
  */
class SubnavAgent(appIdentity: ApplicationIdentity) extends GuLogging {
  private val subnavConfigBox = Box[Option[CustomSubnavConfig]](None)
  private val publicationStatus: PublicationStatus = if (appIdentity.name == "preview") Draft else Live
  private val editorUrl = """https?://[^/]+/v2/subnavs/([^/?#]+)/?(?:[?#].*)?""".r

  // Content IDs for which custom subnav should never be shown, regardless of config.
  private val subnavDisabledContentIds: Set[String] = Set(
    "film/ng-interactive/2026/dec/06/naza-the-official-documentary",
    "film/ng-interactive/2026/dec/07/naza-the-official-documentary",
    "science/grrlscientist/2012/aug/07/3",
  )

  def isLoaded(): Boolean = subnavConfigBox.get().isDefined

  def getSubnavConfig(): Option[CustomSubnavConfig] = subnavConfigBox.get()

  private def findSubnav(status: PublicationStatus)(matches: CustomSubnav => Boolean): Option[CustomSubnav] =
    getSubnavConfig().flatMap { config =>
      val draft = if (status == Draft) config.draft else Nil
      (draft ++ config.live).find(matches)
    }

  def getSubnavById(id: String, status: PublicationStatus = publicationStatus): Option[CustomSubnav] =
    findSubnav(status)(_.id == id)

  def getSubnavByUrl(subnavUrl: String, status: PublicationStatus = publicationStatus): Option[CustomSubnav] =
    subnavUrl match {
      case editorUrl(id) => getSubnavById(id, status)
      case url           => findSubnav(status)(_.header.dotcomPath.contains(url))
    }

  /** Look up the custom subnav targeted at the given front, if any. */
  def getSubnavForFront(frontId: String, status: PublicationStatus = publicationStatus): Option[CustomSubnav] = {
    getSubnavConfig().flatMap { config =>
      CustomSubnavService.getSubnavForFront(config, frontId, status)
    }
  }

  def getSubnavForContent(content: Content, status: PublicationStatus = publicationStatus): Option[CustomSubnav] = {
    if (subnavDisabledContentIds.contains(content.metadata.id)) {
      None
    } else {
      getSubnavConfig().flatMap { config =>
        def subnavMatchesSpecificArticle(subnav: CustomSubnav): Boolean =
          subnav.pages.exists(_.exists(p => p.path == content.metadata.id && p.`type` == Article))
        def subnavMatchesTag(subnav: CustomSubnav, tagId: String): Boolean =
          subnav.pages.exists(_.exists(p => p.`type` == HasTag && p.path == tagId))

        val draft = if (status == Draft) config.draft else Nil
        val all = config.live ++ draft

        // Subnav config is stored oldest to newest, so we use .findLast to make sure we return the freshest match possible
        all
          .findLast(subnavMatchesSpecificArticle)
          .orElse {
            // Match against the content's tags in priority order (first to last)
            content.tags.tags.view.flatMap(tag => all.findLast(subnavMatchesTag(_, tag.id))).headOption
          }
      }
    }
  }

  def getClient(implicit ec: ExecutionContext): ApiClient = FrontsApi.crossAccountClient

  def refresh()(implicit ec: ExecutionContext): Future[Unit] = {
    val futureConfig = getClient.subnavConfig()
    futureConfig.onComplete {
      case Success(_) => log.debug("Successfully got subnav config")
      case Failure(t) => log.error(s"Getting subnav config failed with $t", t)
    }
    futureConfig.map(subnavConfigBox.send)
  }
}

class SubnavAgentLifecycle(
    subnavAgent: SubnavAgent,
    appLifecycle: ApplicationLifecycle,
    jobs: JobScheduler,
    pekkoAsync: PekkoAsync,
)(implicit
    ec: ExecutionContext,
) extends LifecycleComponent {

  appLifecycle.addStopHook { () =>
    Future {
      jobs.deschedule("SubnavAgentJob")
    }
  }

  override def start(): Unit = {
    jobs.deschedule("SubnavAgentJob")
    jobs.schedule("SubnavAgentJob", "15 * * * * ?") {
      subnavAgent.refresh()
    }

    pekkoAsync.after1s {
      subnavAgent.refresh()
    }
  }
}
