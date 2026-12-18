package controllers

import common.GuLogging
import conf.Configuration
import play.api.libs.ws.WSClient

import java.time.LocalDate
import scala.concurrent.duration._
import scala.concurrent.{ExecutionContext, Future}

trait PuzzlesGameApi {
  def get(puzzleType: String, date: LocalDate, authorization: Option[String] = None)(implicit
      executionContext: ExecutionContext,
  ): Future[Option[PuzzlesApiItem]]
}

case class PuzzlesGameApiError(status: Int) extends RuntimeException(s"Puzzles game returned HTTP $status")

/** Page rendering uses anonymous data; browser lookups forward the reader's token to the Puzzles API. */
class PuzzlesGameApiClient(wsClient: WSClient) extends PuzzlesGameApi with GuLogging {
  // Temporary PoC: reuse the existing game pages with the provider's fixed staging examples in local development.
  private val stagingGameUrls = Map(
    "SUDOKU_EASY" -> "https://staging.amuselabs.com/pmm/sudoku?id=guardian-sudoku-easy-20250301&set=success-guardian-sudoku-easy",
    "SUDOKU_MEDIUM" -> "https://staging.amuselabs.com/pmm/sudoku?id=guardian-sudoku-medium-20250222&set=success-guardian-sudoku-medium",
    "SUDOKU_HARD" -> "https://staging.amuselabs.com/pmm/sudoku?id=guardian-sudoku-hard-20250301&set=success-guardian-sudoku-hard",
    "SUDOKU_KILLER" -> "https://staging.amuselabs.com/pmm/sudoku?id=guardian-ksudoku-medium-20250215&set=success-guardian-killer-sudoku",
    "WORDWHEEL" -> "https://staging.amuselabs.com/pmm/wordf?id=guardian-wordwheel-20260705&set=success-guardian-wordwheel",
  )

  override def get(puzzleType: String, date: LocalDate, authorization: Option[String])(implicit
      executionContext: ExecutionContext,
  ): Future[Option[PuzzlesApiItem]] = {
    val url = s"${Configuration.puzzlesApi.baseUrl.stripSuffix("/")}/game"
    errorLoggingF(s"Puzzles game request failed: puzzleType=$puzzleType, date=$date") {
      wsClient
        .url(url)
        .withHttpHeaders(
          (Seq("X-Api-Key" -> Configuration.puzzlesApi.apiKey, "Accept" -> "application/json") ++
            authorization.map("Authorization" -> _)): _*,
        )
        .withQueryStringParameters("puzzleType" -> puzzleType, "date" -> date.toString)
        .withRequestTimeout(3.seconds)
        .get()
        .flatMap { response =>
          response.status match {
            case 404 => Future.successful(None)
            case 200 =>
              response.json
                .validate[PuzzlesApiItem]
                .fold(
                  errors => Future.failed(new IllegalArgumentException(s"Invalid puzzles game response: $errors")),
                  item =>
                    if (item.puzzleType == puzzleType && item.publishDate.take(10) == date.toString)
                      Future.successful(
                        Some(
                          if (Configuration.environment.isDev || Configuration.environment.isCode)
                            item.copy(gameUrl = stagingGameUrls.get(puzzleType).orElse(item.gameUrl))
                          else item,
                        ),
                      )
                    else Future.failed(new IllegalArgumentException("Puzzles game response does not match the request")),
                )
            case status => Future.failed(PuzzlesGameApiError(status))
          }
        }
    }
  }
}
