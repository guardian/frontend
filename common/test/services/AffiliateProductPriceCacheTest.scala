package services

import model.dotcomrendering.pageElements.AffiliateProductPrice

import java.net.URLEncoder
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class AffiliateProductPriceCacheTest extends AnyFlatSpec with Matchers {

  "csvToMap" should "convert URL and price rows into a map" in {
    val csv =
      """https://example.com/product-a,£,19.99
        |https://example.com/product-b,$,42.50""".stripMargin

    AffiliateProductPriceCache.csvToMap(csv.linesIterator) shouldBe Map(
      "https://example.com/product-a" -> AffiliateProductPrice("£", "19.99"),
      "https://example.com/product-b" -> AffiliateProductPrice("$", "42.50"),
    )
  }

  it should "trim whitespace and ignore blank lines" in {
    val csv =
      """  https://example.com/product-a , £ , 19.99
        |
        | https://example.com/product-b,$,42.50 """.stripMargin

    AffiliateProductPriceCache.csvToMap(csv.linesIterator) shouldBe Map(
      "https://example.com/product-a" -> AffiliateProductPrice("£", "19.99"),
      "https://example.com/product-b" -> AffiliateProductPrice("$", "42.50"),
    )
  }

  "getLatestPrice" should "find the price of a Skimlinks link by its retailer URL" in {
    val retailerUrl = "https://shop.example/product"
    AffiliateProductPriceCache.setLatestProductPrices(Map(retailerUrl -> AffiliateProductPrice("£", "19.99")))

    AffiliateProductPriceCache.getLatestPrice(
      s"https://go.skimresources.com/?id=123&url=${URLEncoder.encode(retailerUrl, "UTF-8")}",
    ) shouldBe Some(AffiliateProductPrice("£", "19.99"))
  }

  it should "fall back to the original URL when no retailer URL is returned" in {
    val wrapper = "https://go.skimresources.com/?id=123"
    AffiliateProductPriceCache.setLatestProductPrices(Map(wrapper -> AffiliateProductPrice("£", "5.00")))

    AffiliateProductPriceCache.getLatestPrice(wrapper) shouldBe Some(AffiliateProductPrice("£", "5.00"))
  }
}
