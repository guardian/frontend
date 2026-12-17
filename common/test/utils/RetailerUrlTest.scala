package utils

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.URLEncoder

class RetailerUrlTest extends AnyFlatSpec with Matchers {

  private val retailerUrl = "https://shop.example/product"

  private def encode(url: String) = URLEncoder.encode(url, "UTF-8")

  "getRetailerUrl" should "unwrap a Skimlinks link to the retailer URL" in {
    RetailerUrl.getRetailerUrl(s"https://go.skimresources.com/?id=123&url=${encode(retailerUrl)}") shouldBe Some(
      retailerUrl,
    )
  }

  it should "return a direct retailer URL unchanged" in {
    RetailerUrl.getRetailerUrl(retailerUrl) shouldBe Some(retailerUrl)
  }

  it should "unwrap nested Skimlinks wrappers" in {
    val inner = s"https://go.skimresources.com/?url=${encode(retailerUrl)}"
    RetailerUrl.getRetailerUrl(s"https://skimresources.com/?url=${encode(inner)}") shouldBe Some(retailerUrl)
  }

  it should "return None for wrappers nested more than two levels deep" in {
    val inner = s"https://go.skimresources.com/?url=${encode(retailerUrl)}"
    val middle = s"https://skimresources.com/?url=${encode(inner)}"
    RetailerUrl.getRetailerUrl(s"https://go.skimresources.com/?url=${encode(middle)}") shouldBe None
  }

  it should "return None for a Skimlinks wrapper without a valid http(s) destination" in {
    RetailerUrl.getRetailerUrl("https://go.skimresources.com/?id=123") shouldBe None
    RetailerUrl.getRetailerUrl("https://go.skimresources.com/?url=not-a-url") shouldBe None
    RetailerUrl.getRetailerUrl("https://go.skimresources.com/?url=javascript:alert(1)") shouldBe None
  }

  it should "return an unparseable URL unchanged" in {
    RetailerUrl.getRetailerUrl("not a url") shouldBe Some("not a url")
  }
}
