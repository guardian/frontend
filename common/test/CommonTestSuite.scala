package test

import ab.{ABTestsTest, MaxiCrosswordExperimentTest, PuzzlesHubV3ExperimentTest, PzlrGamesExperimentTest}
import conf.CachedHealthCheckTest
import conf.audio.FlagshipFrontContainerSpec
import http.ABTestingFilterTest
import navigation.NavigationTest
import model.dotcomrendering.DotcomPuzzlesPageRenderingDataModelTest
import org.scalatest.Suites
import renderers.DotcomRenderingServiceTest

class CommonTestSuite
    extends Suites(
      new ABTestsTest,
      new PuzzlesHubV3ExperimentTest,
      new MaxiCrosswordExperimentTest,
      new PzlrGamesExperimentTest,
      new ABTestingFilterTest,
      new CachedHealthCheckTest,
      new NavigationTest,
      new DotcomPuzzlesPageRenderingDataModelTest,
      new FlagshipFrontContainerSpec,
      new DotcomRenderingServiceTest,
    )
    with SingleServerSuite {}
