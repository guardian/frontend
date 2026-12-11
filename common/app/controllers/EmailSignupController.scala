package controllers

import com.gu.i18n.CountryGroup
import com.typesafe.scalalogging.LazyLogging
import common.EmailSubsciptionMetrics._
import common.{GuLogging, ImplicitControllerExecutionContext, LinkTo}
import conf.Configuration
import conf.switches.Switches.{
  EmailSignupRecaptcha,
  ManyNewsletterVisibleRecaptcha,
  NewslettersRemoveConfirmationStep,
  ValidateEmailSignupRecaptchaTokens,
}
import model.Cached.{RevalidatableResult, WithoutRevalidationResult}
import model._
import play.api.data.Forms._
import play.api.data._
import play.api.data.format.Formats._
import play.api.data.validation.Constraints.emailAddress
import play.api.libs.json._
import play.api.libs.ws.{WSClient, WSResponse}
import play.api.mvc._
import play.filters.csrf.CSRFAddToken
import services.newsletters.{GoogleRecaptchaValidationService, GoogleResponse, NewsletterSignupAgent}
import utils.RemoteAddress

import scala.concurrent.Future
import scala.concurrent.duration._

object emailLandingPage extends StandalonePage {
  private val id = "email-landing-page"
  override val metadata = MetaData.make(id = id, section = None, webTitle = "Email Landing Page")
}

case class EmailForm(
    email: String,
    listName: Option[String],
    marketing: Option[Boolean],
    marketingOptInHidden: Option[Boolean],
    referrer: Option[String],
    ref: Option[String],
    refViewId: Option[String],
    browserId: Option[String],
    campaignCode: Option[String],
    googleRecaptchaResponse: Option[String],
    name: Option[String],
    // country is a honey pot field used to catch bots filling in the form. It should always be empty for
    // legitimate submissions. If populated, the client receives a successful response but no request is
    // made to the Identity API
    country: Option[String],
    registrationPlatform: Option[String] = None,
) {}

case class EmailFormManyNewsletters(
    email: String,
    listNames: Seq[String],
    marketing: Option[Boolean],
    marketingOptInHidden: Option[Boolean],
    referrer: Option[String],
    ref: Option[String],
    refViewId: Option[String],
    campaignCode: Option[String],
    googleRecaptchaResponse: Option[String],
    name: Option[String],
) {}

class EmailFormService(wsClient: WSClient, emailEmbedAgent: NewsletterSignupAgent)
    extends LazyLogging
    with RemoteAddress {

  private val registrationPlatformPattern = "^[A-Za-z0-9._-]+$".r

  private def getCountryAndRegion(implicit request: Request[AnyContent]): (String, Option[String]) = {
    val countryCode = request.headers
      .get("X-GU-GeoLocation")
      .map(_.replace("country:", ""))
      .getOrElse("row")
    val registrationLocation: String = CountryGroup
      .byFastlyCountryCode(countryCode)
      .map(_.name)
      .filterNot(_ == "International")
      .getOrElse("Other")
    val registrationLocationState: Option[String] =
      for {
        code <- Option(countryCode).filter(Set("US", "AU").contains)
        country <- CountryGroup.countryByCode(code)
        stateCode <- request.headers.get("X-GU-GeoIP-Region")
        stateName <- country.statesByCode.get(stateCode)
      } yield stateName
    (registrationLocation, registrationLocationState)
  }

  def submit(form: EmailForm)(implicit request: Request[AnyContent]): Future[WSResponse] = {
    val consentMailerUrl = serviceUrl(form, emailEmbedAgent)
    val (registrationLocation, registrationLocationState) = getCountryAndRegion

    val consentMailerPayload = JsObject(
      Json
        .obj(
          "email" -> form.email,
          "set-lists" -> List(form.listName),
          "set-consents" -> form.marketing.filter(_ == true).map(_ => List("similar_guardian_products")),
          "unset-consents" -> form.marketing.filter(_ == false).map(_ => List("similar_guardian_products")),
          "consent-actor" -> form.marketingOptInHidden.filter(_ == true).map(_ => "implied-consent"),
          "browser-id" -> form.browserId,
          "registration-location" -> registrationLocation,
          "registration-location-state" -> registrationLocationState,
        )
        .fields ++ form.registrationPlatform
        .filter(platform => registrationPlatformPattern.pattern.matcher(platform).matches())
        .map(platform => "registration-platform" -> JsString(platform))
        .toSeq,
    )

    val queryStringParameters = form.ref.map("ref" -> _).toList ++
      form.refViewId.map("refViewId" -> _).toList ++
      form.listName.map("listName" -> _).toList

    // FIXME: this should go via the identity api client / app
    wsClient
      .url(consentMailerUrl)
      .withQueryStringParameters(queryStringParameters: _*)
      .addHttpHeaders(getHeaders(request): _*)
      .post(consentMailerPayload)
  }

  def submitWithMany(form: EmailFormManyNewsletters)(implicit request: Request[AnyContent]): Future[WSResponse] = {
    val (registrationLocation, registrationLocationState) = getCountryAndRegion
    val consentMailerPayload = JsObject(
      Json
        .obj(
          "email" -> form.email,
          "set-lists" -> form.listNames,
          "refViewId" -> form.refViewId,
          "ref" -> form.ref,
          "set-consents" -> form.marketing.filter(_ == true).map(_ => List("similar_guardian_products")),
          "unset-consents" -> form.marketing.filter(_ == false).map(_ => List("similar_guardian_products")),
          "consent-actor" -> form.marketingOptInHidden.filter(_ == true).map(_ => "implied-consent"),
          "registration-location" -> registrationLocation,
          "registration-location-state" -> registrationLocationState,
        )
        .fields,
    )

    val queryStringParameters = form.ref.map("ref" -> _).toList ++
      form.refViewId.map("refViewId" -> _).toList ++
      form.listNames.map("listName" -> _).toList

    wsClient
      .url(s"${Configuration.id.apiRoot}/consent-email")
      .withQueryStringParameters(queryStringParameters: _*)
      .addHttpHeaders(getHeaders(request): _*)
      .post(consentMailerPayload)
  }

  private def serviceUrl(form: EmailForm, emailEmbedAgent: NewsletterSignupAgent): String = {
    val identityNewsletter = emailEmbedAgent.getV2NewsletterByName(form.listName.get)
    val newsletterRequireConfirmation = identityNewsletter.map(_.get.emailConfirmation).getOrElse(true)

    if (NewslettersRemoveConfirmationStep.isSwitchedOn && !newsletterRequireConfirmation) {
      s"${Configuration.id.apiRoot}/consent-signup"
    } else {
      s"${Configuration.id.apiRoot}/consent-email"
    }
  }

  private def getHeaders(request: Request[AnyContent]): List[(String, String)] = {
    val idAccessClientToken = Configuration.id.apiClientToken

    clientIp(request)
      .map(ip => List("X-Forwarded-For" -> ip))
      .getOrElse(List.empty) :+ "X-GU-ID-Client-Access-Token" -> s"Bearer $idAccessClientToken"
  }
}

class EmailSignupController(
    wsClient: WSClient,
    val controllerComponents: ControllerComponents,
    csrfAddToken: CSRFAddToken,
    emailEmbedAgent: NewsletterSignupAgent,
)(implicit context: ApplicationContext)
    extends BaseController
    with ImplicitControllerExecutionContext
    with GuLogging {
  val emailFormService = new EmailFormService(wsClient, emailEmbedAgent)
  val googleRecaptchaTokenValidationService = new GoogleRecaptchaValidationService(wsClient)

  private sealed abstract class EmailSignupException(message: String) extends RuntimeException(message)
  private case object MissingCaptchaTokenException extends EmailSignupException("Missing reCAPTCHA token")
  private case object InvalidCaptchaTokenException extends EmailSignupException("Invalid reCAPTCHA token")
  private case class CaptchaVerificationUnavailableException(cause: Throwable)
      extends EmailSignupException("reCAPTCHA verification unavailable") {
    initCause(cause)
  }

  private val EmailSignupErrorCodeHeader = "Email-Signup-Error-Code"
  private val MissingRecaptchaTokenErrorCode = "missing-recaptcha-token"
  private val InvalidRecaptchaTokenErrorCode = "invalid-recaptcha-token"
  private val RecaptchaUnavailableErrorCode = "recaptcha-unavailable"
  private val UpstreamBadResponseErrorCode = "upstream-bad-response"
  private val UpstreamUnavailableErrorCode = "upstream-unavailable"

  private def requestLogContext(implicit request: RequestHeader): String =
    s"referer: ${request.headers.get("referer").getOrElse("unknown")}, " +
      s"user-agent: ${request.headers.get("user-agent").getOrElse("unknown")}, " +
      s"x-requested-with: ${request.headers.get("x-requested-with").getOrElse("unknown")}"

  private def logFormValidationFailure(actionName: String, formWithErrors: Form[_])(implicit
      request: Request[AnyContent],
  ): Unit = {
    val submittedKeys = request.body.asFormUrlEncoded.map(_.keys.toSeq.sorted).getOrElse(Seq.empty)
    val hasCaptchaToken = request.body.asFormUrlEncoded.exists(_.contains("g-recaptcha-response"))
    val hasSecureCookie = request.headers.get("Cookie").exists(_.contains("play_session"))

    logInfoWithRequestId(
      s"Newsletter signup form validation failed for $actionName. " +
        s"errors=${formWithErrors.errors.map(e => s"${e.key}:${e.message}").mkString(",")}; " +
        s"submittedKeys=${submittedKeys.mkString("[", ", ", "]")}; " +
        s"hasCaptchaToken=$hasCaptchaToken; " +
        s"hasSecureCookie=$hasSecureCookie; " +
        s"${requestLogContext}",
    )
  }

  val emailForm: Form[EmailForm] = Form(
    mapping(
      "email" -> nonEmptyText.verifying(emailAddress),
      "listName" -> optional[String](of[String]),
      "marketing" -> optional[Boolean](of[Boolean]),
      "marketingOptInHidden" -> optional[Boolean](of[Boolean]),
      "referrer" -> optional[String](of[String]),
      "ref" -> optional[String](of[String]),
      "refViewId" -> optional[String](of[String]),
      "browserId" -> optional[String](of[String]),
      "campaignCode" -> optional[String](of[String]),
      "g-recaptcha-response" -> optional[String](of[String]),
      "name" -> optional[String](of[String]),
      "country" -> optional[String](of[String]),
      "registration-platform" -> optional[String](of[String]),
    )(EmailForm.apply)(EmailForm.unapply),
  )

  val emailFormManyNewsletters: Form[EmailFormManyNewsletters] = Form(
    mapping(
      "email" -> nonEmptyText.verifying(emailAddress),
      "listNames" -> seq(of[String]),
      "marketing" -> optional[Boolean](of[Boolean]),
      "marketingOptInHidden" -> optional[Boolean](of[Boolean]),
      "referrer" -> optional[String](of[String]),
      "ref" -> optional[String](of[String]),
      "refViewId" -> optional[String](of[String]),
      "campaignCode" -> optional[String](of[String]),
      "g-recaptcha-response" -> optional[String](of[String]),
      "name" -> optional[String](of[String]),
    )(EmailFormManyNewsletters.apply)(EmailFormManyNewsletters.unapply),
  )

  def renderFooterForm(listName: String): Action[AnyContent] =
    csrfAddToken {
      Action { implicit request =>
        val identityNewsletter = emailEmbedAgent.getV2NewsletterByName(listName)
        identityNewsletter match {
          case Right(Some(newsletter)) =>
            if (EmailSignupRecaptcha.isSwitchedOn && newsletter.signupPage.isDefined) {
              Cached(1.day)(
                RevalidatableResult
                  .Ok(views.html.linkToEmailSignupPage(emailLandingPage, newsletter.signupPage.get, newsletter.name)),
              )
            } else {
              Cached(1.day)(RevalidatableResult.Ok(views.html.emailFragmentFooter(emailLandingPage, listName)))
            }
          case Right(None) =>
            logNewsletterNotFoundError(listName)
            Cached(15.minute)(WithoutRevalidationResult(NoContent))
          case Left(e) =>
            logApiError(e)
            Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
        }
      }
    }

  def renderThrasherForm(listId: Int): Action[AnyContent] =
    csrfAddToken {
      Action { implicit request =>
        val identityNewsletter = emailEmbedAgent.getV2NewsletterById(listId)

        identityNewsletter match {
          case Right(Some(newsletter)) =>
            Cached(1.hour)(
              RevalidatableResult.Ok(
                views.html.emailFragmentThrasher(
                  emailLandingPage,
                  newsletter,
                ),
              ),
            )
          case Right(None) =>
            logNewsletterNotFoundError(listId.toString)
            Cached(15.minute)(WithoutRevalidationResult(NoContent))
          case Left(e) =>
            logApiError(e)
            Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
        }
      }
    }

  def renderThrasherFormFromName(listName: String): Action[AnyContent] =
    csrfAddToken {
      Action { implicit request =>
        val identityNewsletter = emailEmbedAgent.getV2NewsletterByName(listName)

        identityNewsletter match {
          case Right(Some(newsletter)) =>
            Cached(1.hour)(
              RevalidatableResult.Ok(
                views.html.emailFragmentThrasher(
                  emailLandingPage,
                  newsletter,
                ),
              ),
            )
          case Right(None) =>
            logNewsletterNotFoundError(listName)
            Cached(15.minute)(WithoutRevalidationResult(NoContent))
          case Left(e) =>
            logApiError(e)
            Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
        }
      }
    }

  def renderFormWithParentComponent(emailType: String, listId: Int, parentComponent: String): Action[AnyContent] =
    renderForm(emailType, listId, Option(parentComponent))

  def renderForm(emailType: String, listId: Int, iframeParentComponent: Option[String] = None): Action[AnyContent] =
    csrfAddToken {
      Action { implicit request =>
        val identityNewsletter = emailEmbedAgent.getV2NewsletterById(listId)

        identityNewsletter match {
          case Right(Some(newsletter)) =>
            Cached(1.hour)(
              RevalidatableResult.Ok(
                views.html.emailFragment(
                  emailLandingPage,
                  emailType,
                  newsletter,
                  iframeParentComponent,
                ),
              ),
            )
          case Right(None) =>
            logNewsletterNotFoundError(listId.toString)
            Cached(15.minute)(WithoutRevalidationResult(NoContent))
          case Left(e) =>
            logApiError(e)
            Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
        }
      }
    }

  def logApiError(error: String)(implicit request: RequestHeader): Unit = {
    logErrorWithRequestId(s"API call to get newsletters failed: $error")
  }

  def logNewsletterNotFoundError(newsletterName: String)(implicit request: RequestHeader): Unit = {
    val queryStringContext =
      if (request.rawQueryString.nonEmpty) s", query-string: ${request.rawQueryString}"
      else ""

    logInfoWithRequestId(
      s"The newsletter $newsletterName used in an email sign-up form could not be found by the NewsletterSignupAgent. " +
        s"It may no longer exist or $newsletterName may be an outdated reference number. " +
        s"request-method: ${request.method}, request-uri: ${request.uri}$queryStringContext, $requestLogContext",
    )
  }

  def renderFormFromNameWithParentComponent(
      emailType: String,
      listName: String,
      parentComponent: String,
  ): Action[AnyContent] =
    renderFormFromName(emailType, listName, Option(parentComponent))

  def renderFormFromName(
      emailType: String,
      listName: String,
      iframeParentComponent: Option[String] = None,
  ): Action[AnyContent] =
    csrfAddToken {
      Action { implicit request =>
        val identityNewsletter = emailEmbedAgent.getV2NewsletterByName(listName)
        identityNewsletter match {
          case Right(Some(newsletter)) =>
            Cached(1.hour)(
              RevalidatableResult.Ok(
                views.html.emailFragment(
                  emailLandingPage,
                  emailType,
                  newsletter,
                  iframeParentComponent,
                ),
              ),
            )
          case Right(None) =>
            logNewsletterNotFoundError(listName)
            Cached(15.minute)(WithoutRevalidationResult(NoContent))
          case Left(e) =>
            logApiError(e)
            Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
        }
      }
    }

  def subscriptionResultFooter(result: String): Action[AnyContent] =
    Action { implicit request =>
      Cached(1.hour)(result match {
        case "success" =>
          RevalidatableResult.Ok(views.html.emailSubscriptionResultFooter(emailLandingPage, Subscribed))
        case "invalid" =>
          RevalidatableResult.Ok(views.html.emailSubscriptionResultFooter(emailLandingPage, InvalidEmail))
        case "error" =>
          RevalidatableResult.Ok(views.html.emailSubscriptionResultFooter(emailLandingPage, OtherError))
        case _ => WithoutRevalidationResult(NoContent)
      })
    }

  def subscriptionSuccessResult(listName: String): Action[AnyContent] =
    Action { implicit request =>
      val identityNewsletter = emailEmbedAgent.getV2NewsletterByName(listName)
      identityNewsletter match {
        case Right(Some(newsletter)) =>
          Cached(1.hour)(
            RevalidatableResult.Ok(
              views.html.emailSubscriptionSuccessResult(emailLandingPage, newsletter, listName),
            ),
          )
        case Right(None) =>
          logNewsletterNotFoundError(listName)
          Cached(15.minute)(WithoutRevalidationResult(NoContent))
        case Left(e) =>
          logApiError(e)
          Cached(15.minute)(WithoutRevalidationResult(InternalServerError))
      }
    }

  def subscriptionNonsuccessResult(result: String): Action[AnyContent] =
    Action { implicit request =>
      Cached(1.hour)(result match {
        case "invalid" =>
          RevalidatableResult.Ok(
            views.html.emailSubscriptionNonsuccessResult(emailLandingPage, InvalidEmail),
          )
        case "error" =>
          RevalidatableResult.Ok(
            views.html.emailSubscriptionNonsuccessResult(emailLandingPage, OtherError),
          )
        case _ => WithoutRevalidationResult(NoContent)
      })
    }

  def submitFooter(): Action[AnyContent] =
    Action.async { implicit request =>
      AllEmailSubmission.increment()

      emailForm
        .bindFromRequest()
        .fold(
          formWithErrors => {
            logFormValidationFailure("/email/footer", formWithErrors)
            EmailFormError.increment()
            Future.successful(respondFooter(InvalidEmail))
          },
          form => {
            logDebugWithRequestId(
              s"Post request received to /email/ - " +
                s"ref: ${form.ref}, " +
                s"refViewId: ${form.refViewId}, " +
                requestLogContext,
            )

            (for {
              _ <- validateCaptcha(form.googleRecaptchaResponse, ValidateEmailSignupRecaptchaTokens.isSwitchedOn)
              result <- submitFormFooter(form)
            } yield {
              result
            }) recover {
              case MissingCaptchaTokenException =>
                respondError(BadRequest("Missing reCAPTCHA token"), MissingRecaptchaTokenErrorCode, isFooter = true)
              case InvalidCaptchaTokenException =>
                respondError(BadRequest("Invalid reCAPTCHA token"), InvalidRecaptchaTokenErrorCode, isFooter = true)
              case _: CaptchaVerificationUnavailableException =>
                respondError(
                  ServiceUnavailable("reCAPTCHA verification unavailable"),
                  RecaptchaUnavailableErrorCode,
                  isFooter = true,
                )
            }
          },
        )
    }

  private def respondError(jsonResult: Result, errorCode: String, isFooter: Boolean = false)(implicit
      request: Request[AnyContent],
  ): Result =
    render {
      case Accepts.Html() =>
        if (isFooter) SeeOther(LinkTo(s"/email/error/footer")).withHeaders(EmailSignupErrorCodeHeader -> errorCode)
        else SeeOther(LinkTo(s"/email/error")).withHeaders(EmailSignupErrorCodeHeader -> errorCode)
      case Accepts.Json() =>
        Cors(NoCache(jsonResult)).withHeaders(EmailSignupErrorCodeHeader -> errorCode)
      case _ =>
        NotAccepted.increment()
        NotAcceptable
    }

  private def respondFooter(result: SubscriptionResult)(implicit
      request: Request[AnyContent],
  ): Result = {
    render {
      case Accepts.Html() =>
        result match {
          case Subscribed   => SeeOther(LinkTo(s"/email/success/footer"))
          case InvalidEmail => SeeOther(LinkTo(s"/email/invalid/footer"))
          case OtherError   => SeeOther(LinkTo(s"/email/error/footer"))
        }

      case Accepts.Json() =>
        Cors(NoCache(result match {
          case Subscribed   => Created("Subscribed")
          case InvalidEmail => BadRequest("Invalid email")
          case OtherError   => InternalServerError("Internal error")
        }))
      case _ =>
        NotAccepted.increment()
        NotAcceptable
    }
  }

  private def submitFormFooter(form: EmailForm)(implicit request: Request[AnyContent]): Future[Result] = {
    emailFormService
      .submit(form)
      .map(_.status match {
        case 200 | 201 =>
          EmailSubmission.increment()
          respondFooter(Subscribed)

        case status =>
          logErrorWithRequestId(s"Error posting to Identity API: HTTP $status")
          APIHTTPError.increment()
          respondError(
            BadGateway("Email subscription service returned an unexpected response"),
            UpstreamBadResponseErrorCode,
            isFooter = true,
          )

      }) recover {
      case _: IllegalAccessException =>
        respondFooter(Subscribed)
      case e: Exception =>
        logErrorWithRequestId(s"Error posting to Identity API: ${e.getMessage}")
        APINetworkError.increment()
        respondError(
          ServiceUnavailable("Email subscription service unavailable"),
          UpstreamUnavailableErrorCode,
          isFooter = true,
        )
    }
  }

  private def validateCaptcha(
      googleRecaptchaResponse: Option[String],
      shouldValidateCaptcha: Boolean,
      shouldUseVisibleKey: Boolean = false,
  )(implicit
      request: Request[AnyContent],
  ) = {
    if (shouldValidateCaptcha) {
      for {
        token <- googleRecaptchaResponse match {
          case Some(token) => Future.successful(token)
          case None        =>
            RecaptchaMissingTokenError.increment()
            Future.failed(MissingCaptchaTokenException)
        }
        wsResponse <- googleRecaptchaTokenValidationService.submit(token, shouldUseVisibleKey) recoverWith { case e =>
          RecaptchaAPIUnavailableError.increment()
          Future.failed(CaptchaVerificationUnavailableException(e))
        }
        googleResponse <- scala.util.Try(wsResponse.json.as[GoogleResponse]) match {
          case scala.util.Success(r) => Future.successful(r)
          case scala.util.Failure(e) =>
            logErrorWithRequestId(
              s"reCAPTCHA API returned non-JSON response (HTTP ${wsResponse.status}): ${e.getMessage}",
            )
            RecaptchaAPIUnavailableError.increment()
            Future.failed(CaptchaVerificationUnavailableException(e))
        }
        _ <- {
          if (googleResponse.success) {
            RecaptchaValidationSuccess.increment()
            Future.successful(())
          } else {
            val errorCodes = googleResponse.`error-codes`.getOrElse(Seq.empty).mkString(",")
            logErrorWithRequestId(s"reCAPTCHA validation failed. error-codes: [$errorCodes]")
            RecaptchaValidationError.increment()
            Future.failed(InvalidCaptchaTokenException)
          }
        }
      } yield ()
    } else {
      Future.successful(())
    }
  }

  def submit(): Action[AnyContent] =
    Action.async { implicit request =>
      AllEmailSubmission.increment()

      emailForm
        .bindFromRequest()
        .fold(
          formWithErrors => {
            logFormValidationFailure("/email", formWithErrors)
            EmailFormError.increment()
            Future.successful(respond(InvalidEmail))
          },
          form => {
            // the country form field here is used to catch bots filling it in. It is a honey pot trap.
            // So the client gets a successful response but no subsequent request is made to Identity API.
            if (form.country.exists(_.nonEmpty)) {
              logInfoWithRequestId(s"Rejecting /email submission: country (bot honey pot field) field was populated")
              Future.successful(respond(Subscribed, form.listName))
            } else {
              logDebugWithRequestId(
                s"Post request received to /email/ - " +
                  s"ref: ${form.ref}, " +
                  s"refViewId: ${form.refViewId}, " +
                  requestLogContext,
              )

              (for {
                _ <- validateCaptcha(form.googleRecaptchaResponse, ValidateEmailSignupRecaptchaTokens.isSwitchedOn)
                result <- buildSubmissionResult(emailFormService.submit(form), form.listName)
              } yield {
                result
              }) recover {
                case MissingCaptchaTokenException =>
                  respondError(BadRequest("Missing reCAPTCHA token"), MissingRecaptchaTokenErrorCode)
                case InvalidCaptchaTokenException =>
                  respondError(BadRequest("Invalid reCAPTCHA token"), InvalidRecaptchaTokenErrorCode)
                case _: CaptchaVerificationUnavailableException =>
                  respondError(ServiceUnavailable("reCAPTCHA verification unavailable"), RecaptchaUnavailableErrorCode)
              }
            }
          },
        )
    }

  def submitMany(): Action[AnyContent] =
    Action.async { implicit request =>
      AllEmailSubmission.increment()

      emailFormManyNewsletters
        .bindFromRequest()
        .fold(
          formWithErrors => {
            logFormValidationFailure("/email/many", formWithErrors)
            EmailFormError.increment()
            Future.successful(respond(InvalidEmail))
          },
          form => {
            logDebugWithRequestId(
              s"Post request received to /email/many/ - " +
                s"listNames.size: ${form.listNames.size.toString()}, " +
                s"ref: ${form.ref}, " +
                s"refViewId: ${form.refViewId}, " +
                requestLogContext,
            )

            (for {
              _ <- validateCaptcha(
                form.googleRecaptchaResponse,
                ValidateEmailSignupRecaptchaTokens.isSwitchedOn,
                shouldUseVisibleKey = ManyNewsletterVisibleRecaptcha.isSwitchedOn,
              )
              result <- buildSubmissionResult(emailFormService.submitWithMany(form), Option.empty[String])
            } yield {
              result
            }) recover {
              case MissingCaptchaTokenException =>
                respondError(BadRequest("Missing reCAPTCHA token"), MissingRecaptchaTokenErrorCode)
              case InvalidCaptchaTokenException =>
                respondError(BadRequest("Invalid reCAPTCHA token"), InvalidRecaptchaTokenErrorCode)
              case _: CaptchaVerificationUnavailableException =>
                respondError(ServiceUnavailable("reCAPTCHA verification unavailable"), RecaptchaUnavailableErrorCode)
            }
          },
        )
    }

  private def buildSubmissionResult(wsResponse: Future[WSResponse], listName: Option[String] = None)(implicit
      request: Request[AnyContent],
  ): Future[Result] = {
    wsResponse.map(_.status match {
      case 200 | 201 =>
        EmailSubmission.increment()
        respond(Subscribed, listName)

      case status =>
        logErrorWithRequestId(s"Error posting to Identity API: HTTP $status")
        APIHTTPError.increment()
        respondError(
          BadGateway("Email subscription service returned an unexpected response"),
          UpstreamBadResponseErrorCode,
        )

    }) recover {
      case _: IllegalAccessException =>
        respond(Subscribed)
      case e: Exception =>
        logErrorWithRequestId(s"Error posting to Identity API: ${e.getMessage}")
        APINetworkError.increment()
        respondError(ServiceUnavailable("Email subscription service unavailable"), UpstreamUnavailableErrorCode)
    }
  }

  private def respond(result: SubscriptionResult, listName: Option[String] = None)(implicit
      request: Request[AnyContent],
  ): Result = {
    render {
      case Accepts.Html() =>
        result match {
          case Subscribed   => SeeOther(LinkTo(s"/email/success/${listName.get}"))
          case InvalidEmail => SeeOther(LinkTo(s"/email/invalid"))
          case OtherError   => SeeOther(LinkTo(s"/email/error"))
        }

      case Accepts.Json() =>
        Cors(NoCache(result match {
          case Subscribed   => Created("Subscribed")
          case InvalidEmail => BadRequest("Invalid email")
          case OtherError   => InternalServerError("Internal error")
        }))
      case _ =>
        NotAccepted.increment()
        NotAcceptable
    }
  }

  def options(): Action[AnyContent] =
    Action { implicit request =>
      TinyResponse.noContent(Some("GET, POST, OPTIONS"))
    }
}
