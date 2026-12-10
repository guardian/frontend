package controllers

import conf.Configuration
import conf.switches.Switches.NewslettersRemoveConfirmationStep
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers._
import org.mockito.Mockito._
import org.scalatest.concurrent.ScalaFutures
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.mockito.MockitoSugar
import play.api.libs.json._
import play.api.libs.ws._
import play.api.mvc.AnyContentAsEmpty
import play.api.test.FakeRequest
import services.newsletters.NewsletterSignupAgent
import services.newsletters.model.NewsletterResponseV2
import test.WithTestExecutionContext

import scala.concurrent.Future

class EmailFormServiceTest
    extends AnyWordSpec
    with Matchers
    with MockitoSugar
    with ScalaFutures
    with WithTestExecutionContext {

  trait Fixture {
    val wsClient: WSClient = mock[WSClient]
    val wsRequest: WSRequest = mock[WSRequest]
    val wsResponse: WSResponse = mock[WSResponse]
    val newsletterSignupAgent: NewsletterSignupAgent = mock[NewsletterSignupAgent]

    val service = new EmailFormService(wsClient, newsletterSignupAgent)

    val singleNewsletterBaseForm: EmailForm = EmailForm(
      email = "test@example.com",
      listName = Some("the-long-read"),
      marketing = None,
      marketingOptInHidden = None,
      referrer = None,
      ref = None,
      refViewId = None,
      browserId = None,
      campaignCode = None,
      googleRecaptchaResponse = None,
      name = None,
      country = None,
    )

    val multipleNewslettersBaseForm: EmailFormManyNewsletters = EmailFormManyNewsletters(
      email = "test@example.com",
      listNames = Seq("the-long-read", "morning-briefing"),
      marketing = None,
      marketingOptInHidden = None,
      referrer = None,
      ref = None,
      refViewId = None,
      campaignCode = None,
      googleRecaptchaResponse = None,
      name = None,
    )

    when(newsletterSignupAgent.getV2NewsletterByName(any[String])) thenReturn Left("test")
    when(wsClient.url(any[String])) thenReturn wsRequest
    when(wsRequest.withQueryStringParameters(any())) thenReturn wsRequest
    when(wsRequest.addHttpHeaders(any())) thenReturn wsRequest
    when(wsRequest.post(any[JsValue])(any[BodyWritable[JsValue]])) thenReturn Future.successful(wsResponse)
    when(wsResponse.status) thenReturn 200

    def withSingleOptInNewsletter(test: => Unit): Unit = {
      val switchWasOn = NewslettersRemoveConfirmationStep.isSwitchedOn
      val newsletter = mock[NewsletterResponseV2]
      when(newsletter.emailConfirmation) thenReturn false
      when(newsletterSignupAgent.getV2NewsletterByName(any[String])) thenReturn Right(Some(newsletter))
      NewslettersRemoveConfirmationStep.switchOn()
      try test
      finally {
        if (switchWasOn) NewslettersRemoveConfirmationStep.switchOn()
        else NewslettersRemoveConfirmationStep.switchOff()
      }
    }
  }

  def capturePostedBody(wsRequest: WSRequest): JsObject = {
    val captor: ArgumentCaptor[JsValue] = ArgumentCaptor.forClass(classOf[JsValue])
    verify(wsRequest).post(captor.capture())(any())
    captor.getValue.as[JsObject]
  }

  def registrationLocation(body: JsObject): String =
    (body \ "registration-location").get.as[String]

  def registrationLocationState(body: JsObject): JsValue =
    (body \ "registration-location-state").get

  "EmailFormService.submit" when {

    "forwarding registrationPlatform" should {
      "include the custom platform as a JSON string for consent-signup" in new Fixture {
        withSingleOptInNewsletter {
          implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
          service.submit(singleNewsletterBaseForm.copy(registrationPlatform = Some("newsletter-banner"))).futureValue

          verify(wsClient).url(s"${Configuration.id.apiRoot}/consent-signup")
          (capturePostedBody(wsRequest) \ "registration-platform").get shouldBe JsString("newsletter-banner")
        }
      }

      "omit the field entirely when no platform is provided" in new Fixture {
        withSingleOptInNewsletter {
          implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
          service.submit(singleNewsletterBaseForm).futureValue

          verify(wsClient).url(s"${Configuration.id.apiRoot}/consent-signup")
          capturePostedBody(wsRequest).keys should not contain "registration-platform"
        }
      }

      "not forward the platform to consent-email" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submit(singleNewsletterBaseForm.copy(registrationPlatform = Some("newsletter-banner"))).futureValue

        verify(wsClient).url(s"${Configuration.id.apiRoot}/consent-email")
        capturePostedBody(wsRequest).keys should not contain "registration-platform"
      }

      "not forward the platform when the single opt-in switch is disabled" in new Fixture {
        withSingleOptInNewsletter {
          NewslettersRemoveConfirmationStep.switchOff()
          implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
          service.submit(singleNewsletterBaseForm.copy(registrationPlatform = Some("newsletter-banner"))).futureValue

          verify(wsClient).url(s"${Configuration.id.apiRoot}/consent-email")
          capturePostedBody(wsRequest).keys should not contain "registration-platform"
        }
      }
    }

    "getting registrationLocation from X-GU-GeoLocation header" should {

      "use the country group name for a known country code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:GB")
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "United Kingdom"
      }

      "use 'Other' for an unrecognised country code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:XX")
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }

      "use 'Other' when the country resolves to International" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:IN")
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }

      "use 'Other' when the X-GU-GeoLocation header isn't present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }
    }

    "getting registrationLocationState from X-GU-GeoIP-Region header" should {

      "get US state name from state code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:US",
          "X-GU-GeoIP-Region" -> "CA",
        )
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsString("California")
      }

      "get AU state name from state code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:AU",
          "X-GU-GeoIP-Region" -> "NSW",
        )
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsString("New South Wales")
      }

      "not be there (None) when the country is US but no state header is present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:US")
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) when the country is US but the state code is unrecognised" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:US",
          "X-GU-GeoIP-Region" -> "ZZ",
        )
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) for a non-US/AU country even when a region header is present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:GB",
          "X-GU-GeoIP-Region" -> "ENG",
        )
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) when the X-GU-GeoLocation header is missing" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submit(singleNewsletterBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }
    }

    "handling DCR soft opt-in (marketingOptInHidden)" should {

      "include consent-actor 'implied-consent' when marketingOptInHidden is true" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submit(singleNewsletterBaseForm.copy(marketingOptInHidden = Some(true)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe Some("implied-consent")
      }

      "omit consent-actor when marketingOptInHidden is absent" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submit(singleNewsletterBaseForm).futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe None
      }

      "omit consent-actor when marketingOptInHidden is false" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submit(singleNewsletterBaseForm.copy(marketingOptInHidden = Some(false)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe None
      }

      "not forward marketingOptInHidden to Identity" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submit(singleNewsletterBaseForm.copy(marketingOptInHidden = Some(true)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "marketingOptInHidden").asOpt[Boolean] shouldBe None
        (body \ "marketing-opt-in-hidden").asOpt[Boolean] shouldBe None
      }
    }
  }

  "EmailFormService.submitWithMany" when {

    "getting registrationLocation from X-GU-GeoLocation header" should {

      "use the country group name for a known country code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:GB")
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "United Kingdom"
      }

      "use 'Other' for an unrecognised country code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:XX")
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }

      "use 'Other' when the country resolves to International" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:IN")
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }

      "use 'Other' when the X-GU-GeoLocation header isn't present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocation(capturePostedBody(wsRequest)) shouldBe "Other"
      }
    }

    "getting registrationLocationState from X-GU-GeoIP-Region header" should {

      "get US state name from state code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:US",
          "X-GU-GeoIP-Region" -> "CA",
        )
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsString("California")
      }

      "get AU state name from state code" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:AU",
          "X-GU-GeoIP-Region" -> "NSW",
        )
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsString("New South Wales")
      }

      "not be there (None) when the country is US but no state header is present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] =
          FakeRequest().withHeaders("X-GU-GeoLocation" -> "country:US")
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) when the country is US but the state code is unrecognised" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:US",
          "X-GU-GeoIP-Region" -> "ZZ",
        )
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) for a non-US/AU country even when a region header is present" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest().withHeaders(
          "X-GU-GeoLocation" -> "country:GB",
          "X-GU-GeoIP-Region" -> "ENG",
        )
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }

      "not be there (None) when the X-GU-GeoLocation header is missing" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        registrationLocationState(capturePostedBody(wsRequest)) shouldBe JsNull
      }
    }

    "handling DCR soft opt-in (marketingOptInHidden)" should {

      "include consent-actor 'implied-consent' when marketingOptInHidden is true" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submitWithMany(multipleNewslettersBaseForm.copy(marketingOptInHidden = Some(true)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe Some("implied-consent")
      }

      "omit consent-actor when marketingOptInHidden is absent" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service.submitWithMany(multipleNewslettersBaseForm).futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe None
      }

      "omit consent-actor when marketingOptInHidden is false" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submitWithMany(multipleNewslettersBaseForm.copy(marketingOptInHidden = Some(false)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "consent-actor").asOpt[String] shouldBe None
      }

      "not forward marketingOptInHidden to Identity" in new Fixture {
        implicit val request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest()
        service
          .submitWithMany(multipleNewslettersBaseForm.copy(marketingOptInHidden = Some(true)))
          .futureValue
        val body = capturePostedBody(wsRequest)
        (body \ "marketingOptInHidden").asOpt[Boolean] shouldBe None
        (body \ "marketing-opt-in-hidden").asOpt[Boolean] shouldBe None
      }
    }
  }
}
