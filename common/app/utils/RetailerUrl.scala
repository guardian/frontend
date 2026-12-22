package utils

import java.net.{URI, URL, URLDecoder}
import java.util.Locale
import scala.util.Try

object RetailerUrl {

  /** Scala port of `getRetailerUrl` in affiliate-product-directory `packages/common/src/retailer-url.ts`.
    *
    * Unwraps a Skimlinks link (skimresources.com and its subdomains) to the retailer URL in its `url` query parameter.
    * Returns None when the wrapper has no valid http(s) destination, and returns the input unchanged when it is not a
    * Skimlinks link or cannot be parsed.
    */
  def getRetailerUrl(url: String): Option[String] =
    parseUrl(url) match {
      case Some(parsed) if isSkimlinksHost(parsed.getHost) =>
        queryParam(parsed, "url").filter(_.nonEmpty).filter(destination => parseUrl(destination).exists(isHttp))
      case _ => Some(url)
    }

  private def parseUrl(url: String): Option[URL] = Try(URI.create(url).toURL).toOption

  private def isSkimlinksHost(host: String): Boolean = {
    val lowerHost = Option(host).map(_.toLowerCase(Locale.ROOT)).getOrElse("")
    lowerHost == "skimresources.com" || lowerHost.endsWith(".skimresources.com")
  }

  private def isHttp(url: URL): Boolean = url.getProtocol == "http" || url.getProtocol == "https"

  private def queryParam(url: URL, name: String): Option[String] =
    Option(url.getQuery).flatMap { query =>
      query
        .split("&")
        .iterator
        .map { pair =>
          val (key, value) = pair.span(_ != '=')
          (decode(key), decode(value.drop(1)))
        }
        .collectFirst { case (`name`, value) => value }
    }

  private def decode(value: String): String = Try(URLDecoder.decode(value, "UTF-8")).getOrElse(value)
}
