package jobs

import controllers.FilterSiteMapController
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.when
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.mockito.MockitoSugar
import play.api.test.FakeRequest
import play.api.test.Helpers._
import services.FilterSiteMap
import services.FilterSiteMap.{Region, Uk, Us}
import test.WithTestExecutionContext

import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._
import scala.xml.{NodeSeq, XML}

class FilterSiteMapJobTest extends AnyFlatSpec with Matchers with MockitoSugar with WithTestExecutionContext {
  private val xml = <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"/>
  private val request = FakeRequest()

  private def setup(results: Future[Option[Map[Region, NodeSeq]]]*): (FilterSiteMapJob, FilterSiteMapController) = {
    val service = mock[FilterSiteMap]
    when(service.buildLatestSitemaps()(any[ExecutionContext])).thenReturn(results.head, results.tail: _*)
    val job = new FilterSiteMapJob(service)
    (job, new FilterSiteMapController(job, stubControllerComponents()))
  }

  private def indexLocations(controller: FilterSiteMapController): Seq[String] =
    (XML.loadString(contentAsString(controller.renderIndex()(request))) \ "sitemap" \ "loc").map(_.text)

  "Filter sitemap refresh" should "serve 503 before success and retain both regions and the index after failure" in {
    val failure = new RuntimeException("CAPI unavailable")
    val (job, controller) = setup(
      Future.successful(None),
      Future.successful(Some(Map(Uk -> xml, Us -> xml))),
      Future.successful(None),
      Future.failed(failure),
    )

    Await.result(job.update(), 5.seconds)
    job.index() should be(None)
    job.siteMaps() should be(None)

    Await.result(job.update(), 5.seconds)
    val index = controller.renderIndex()(request)
    status(index) should be(OK)
    indexLocations(controller).size should be(2)
    header(CACHE_CONTROL, index).get should include("max-age=60")
    for (region <- Seq(Uk, Us)) {
      val result = controller.renderRegion(region.id)(request)
      status(result) should be(OK)
      header(CACHE_CONTROL, result).get should include("max-age=60")
    }

    Await.result(job.update(), 5.seconds)
    job.siteMaps() should be(Some(Map(Uk -> xml, Us -> xml)))
    status(controller.renderIndex()(request)) should be(OK)

    intercept[RuntimeException](Await.result(job.update(), 5.seconds)) should be(failure)
    job.siteMaps() should be(Some(Map(Uk -> xml, Us -> xml)))
    status(controller.renderIndex()(request)) should be(OK)
    status(controller.renderRegion("unknown")(request)) should be(NOT_FOUND)
  }

  it should "return 503 from the index and both regions before the first load" in {
    val (_, controller) = setup(Future.successful(None))

    status(controller.renderIndex()(request)) should be(SERVICE_UNAVAILABLE)
    status(controller.renderRegion("uk")(request)) should be(SERVICE_UNAVAILABLE)
    status(controller.renderRegion("us")(request)) should be(SERVICE_UNAVAILABLE)
    status(controller.renderRegion("unknown")(request)) should be(NOT_FOUND)
  }

  it should "list only UK in the index and return 404 for US when only UK has articles" in {
    val (job, controller) = setup(Future.successful(Some(Map(Uk -> xml))))
    Await.result(job.update(), 5.seconds)

    indexLocations(controller) should be(Seq("https://www.theguardian.com/sitemaps/thefilter-uk.xml"))
    status(controller.renderRegion("uk")(request)) should be(OK)
    val us = controller.renderRegion("us")(request)
    status(us) should be(NOT_FOUND)
    header(CACHE_CONTROL, us).get should include("no-cache")
  }

  it should "treat every region being empty as a failure and keep the last good result" in {
    val (job, controller) = setup(Future.successful(Some(Map(Uk -> xml))), Future.successful(Some(Map.empty)))
    Await.result(job.update(), 5.seconds)

    intercept[IllegalStateException](Await.result(job.update(), 5.seconds))
    job.siteMaps() should be(Some(Map(Uk -> xml)))
    status(controller.renderRegion("uk")(request)) should be(OK)
    indexLocations(controller) should be(Seq("https://www.theguardian.com/sitemaps/thefilter-uk.xml"))
  }
}
