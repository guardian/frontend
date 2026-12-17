package utils

import java.net.{URI, URL, URLDecoder}
import java.util.Locale
import scala.util.Try

object RetailerUrl {

  /** Scala port of `getRetailerUrl` in affiliate-product-directory `packages/common/src/retailer-url.ts`.
    *
    * Unwraps Skimlinks links (skimresources.com and its subdomains) to the retailer URL held in the `url` query
    * parameter. Returns None when a wrapper has no valid http(s) destination, and returns the input unchanged when it
    * is not a Skimlinks link or cannot be parsed.
    */
  def getRetailerUrl(url: String): Option[String] =
    parseUrl(url) match {
      case Some(parsed) if isSkimlinksHost(parsed.getHost) =>
        // Handles at most two levels of nesting; a link still wrapped after that is treated as broken.
        unwrapOnce(parsed).flatMap { firstDestination =>
          parseUrl(firstDestination) match {
            case Some(nested) if isSkimlinksHost(nested.getHost) =>
              unwrapOnce(nested).filterNot(secondDestination =>
                parseUrl(secondDestination).exists(u => isSkimlinksHost(u.getHost)),
              )
            case _ => Some(firstDestination)
          }
        }
      case _ => Some(url)
    }

  private def unwrapOnce(wrapper: URL): Option[String] =
    queryParam(wrapper, "url").filter(_.nonEmpty).filter(destination => parseUrl(destination).exists(isHttp))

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
