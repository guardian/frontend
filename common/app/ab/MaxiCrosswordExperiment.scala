package ab

import conf.Configuration
import play.api.mvc.RequestHeader

/** The Maxi crossword rollout is independent of every other test. It requires explicit variant participation outside
  * local development.
  */
object MaxiCrosswordExperiment {
  val TestName = "puzzles-crosswords-maxi"
  val VariantGroup = "variant"

  def isEnabled(implicit request: RequestHeader): Boolean =
    isEnabled(Configuration.environment.isDev)

  private[ab] def isEnabled(isDevelopment: Boolean)(implicit request: RequestHeader): Boolean =
    isDevelopment || ABTests.isUserInTestGroup(TestName, VariantGroup)
}
