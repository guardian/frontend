package services

import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import app.LifecycleComponent
import common.{GuLogging, JobScheduler, PekkoAsync}
import model.dotcomrendering.pageElements.AffiliateProductPrice
import conf.switches.Switches.AffiliateProductLivePricing
import conf.Configuration.affiliateLinks
import utils.RetailerUrl

import play.api.inject.ApplicationLifecycle

import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration._
import scala.io.Source
import scala.util.Using
import com.gu.etagcaching.FreshnessPolicy.AlwaysWaitForRefreshedValue
import com.gu.etagcaching.aws.s3.ObjectId
import com.gu.etagcaching.ETagCache
import com.gu.etagcaching.aws.sdkv2.s3.S3ObjectFetching
import com.gu.etagcaching.aws.sdkv2.s3.response.Transformer.Bytes
import services.S3.logS3ExceptionWithDevHint
import software.amazon.awssdk.services.s3.model.{NoSuchKeyException, S3Exception}
import utils.AWSv2.S3Async

object AffiliateProductPriceCache extends GuLogging {

  implicit val ec: ExecutionContext = ExecutionContext.global

  private val latestProductPrices = new AtomicReference(Map.empty[String, AffiliateProductPrice])
  private val latestPricesCache: ETagCache[ObjectId, Map[String, AffiliateProductPrice]] = new ETagCache(
    S3ObjectFetching(S3Async, Bytes).thenParsing { bytes =>
      Using.resource(Source.fromInputStream(bytes.asInputStream()))(source => csvToMap(source.mkString))
    },
    AlwaysWaitForRefreshedValue,
    _.maximumSize(1).expireAfterAccess(1.hour),
  )

  def csvToMap(prices: String): Map[String, AffiliateProductPrice] =
    prices.linesIterator
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(_.split(",", 3).map(_.trim))
      .collect { case Array(url, currencySymbol, price) =>
        url -> AffiliateProductPrice(currencySymbol, price)
      }
      .toMap

  def populateLatestProductPrices()(implicit ec: ExecutionContext): Future[Unit] = {
    if (AffiliateProductLivePricing.isSwitchedOn) {
      log.debug("Fetching and caching latest affiliate product prices")
      val objectId = ObjectId(S3.bucket, affiliateLinks.latestPricesKey)
      errorLoggingF("AffiliateProductPriceCache.populateLatestProductPrices") {
        latestPricesCache
          .get(objectId)
          .map {
            case Some(prices) =>
              latestProductPrices.set(prices)
              ()
            case None =>
              latestProductPrices.set(Map.empty)
              ()
          }
          .recover {
            case e: NoSuchKeyException if e.statusCode == 404 =>
              log.warn(s"not found at ${objectId.s3Uri}")
              latestProductPrices.set(Map.empty)
              ()
            case e: S3Exception =>
              logS3ExceptionWithDevHint(objectId, e)
              ()
          }
      }
    } else Future.successful(())
  }

  def getLatestPrice(productUrl: String): Option[AffiliateProductPrice] = {
    val lookupUrl = RetailerUrl.getRetailerUrl(productUrl).getOrElse(productUrl)
    latestProductPrices.get().get(lookupUrl)
  }

  /** Allows tests to inject prices without requiring S3 access. */
  def setLatestProductPrices(prices: Map[String, AffiliateProductPrice]): Unit = latestProductPrices.set(prices)
}

class AffiliateProductPriceCacheLifeCycle(
    appLifecycle: ApplicationLifecycle,
    jobs: JobScheduler,
    pekkoAsync: PekkoAsync,
)(implicit ec: ExecutionContext)
    extends LifecycleComponent {

  appLifecycle.addStopHook { () =>
    Future {
      jobs.deschedule("AffiliateProductPriceJob")
    }
  }
  override def start(): Unit = {
    jobs.deschedule("AffiliateProductPriceJob")
    jobs.scheduleEvery("AffiliateProductPriceJob", 5.minutes) {
      AffiliateProductPriceCache.populateLatestProductPrices()
    }

    pekkoAsync.after1s {
      AffiliateProductPriceCache.populateLatestProductPrices()
    }
  }
}
