package services

import java.net.URI
import java.util.concurrent.atomic.AtomicReference

import app.LifecycleComponent
import common.GuLogging
import conf.Configuration.affiliateLinks

import scala.concurrent.ExecutionContext
import scala.util.Try
import com.gu.etagcaching.aws.s3.ObjectId
import com.gu.etagcaching.ETagCache
import com.gu.etagcaching.FreshnessPolicy.AlwaysWaitForRefreshedValue
import com.gu.etagcaching.aws.sdkv2.s3.S3ObjectFetching
import com.gu.etagcaching.aws.sdkv2.s3.response.Transformer.Bytes
import scala.concurrent.duration._
import scala.io.Source
import scala.util.Using
import services.S3.logS3ExceptionWithDevHint
import software.amazon.awssdk.services.s3.model.{NoSuchKeyException, S3Exception}
import utils.AWSv2.S3Async

object SkimLinksCache extends GuLogging {

  implicit val ec: ExecutionContext = ExecutionContext.global

  private val skimLinkDomains = new AtomicReference(Set[String]())
  private val skimLinkDomainsCache: ETagCache[ObjectId, Set[String]] = new ETagCache(
    S3ObjectFetching(S3Async, Bytes).thenParsing { bytes =>
      Using.resource(Source.fromInputStream(bytes.asInputStream())) { source =>
        source.mkString.split(",").toSet
      }
    },
    AlwaysWaitForRefreshedValue,
    _.maximumSize(1).expireAfterAccess(1.hour),
  )

  def populateSkimLinkDomains(): Unit = {
    log.debug("Fetching and caching skimlinks")
    val objectId = ObjectId(S3Skimlinks.bucket, affiliateLinks.domainsKey)
    errorLoggingF("SkimLinksCache.populateSkimLinkDomains") {
      skimLinkDomainsCache
        .get(objectId)
        .map { domains =>
          skimLinkDomains.set(domains.getOrElse(Set.empty))
        }
        .recover {
          case e: NoSuchKeyException if e.statusCode == 404 =>
            log.warn(s"not found at ${objectId.s3Uri}")
            skimLinkDomains.set(Set.empty)
            ()
          case e: S3Exception =>
            logS3ExceptionWithDevHint(objectId, e)
            ()
        }
    }
  }

  def isSkimLink(link: String): Boolean = {
    Try(new URI(link)).toOption
      .flatMap(u => Option(u.getHost))
      .map(_.replace("www.", ""))
      .exists(skimLinkDomains.get().contains)
  }

  /** Allows tests to inject known domains without requiring S3 access. */
  def setDomains(domains: Set[String]): Unit = skimLinkDomains.set(domains)
}

class SkimLinksCacheLifeCycle()(implicit ec: ExecutionContext) extends LifecycleComponent {

  override def start(): Unit = {
    SkimLinksCache.populateSkimLinkDomains()
  }
}
