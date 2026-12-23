package services.dotcomrendering

sealed trait RenderType
case object RemoteRender extends RenderType
case object LocalRenderArticle extends RenderType
case object PressedArticle extends RenderType
