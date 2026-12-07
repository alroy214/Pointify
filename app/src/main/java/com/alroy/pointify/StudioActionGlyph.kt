package com.alroy.pointify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable internal fun ActionGlyph(kind:String) {
    val c=LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w=size.width; val h=size.height
        val stroke=Stroke(1.7.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(c,Offset(w*x1,h*y1),Offset(w*x2,h*y2),stroke.width,StrokeCap.Round)
        fun rect(x:Float,y:Float,ww:Float,hh:Float)=drawRect(c,Offset(w*x,h*y),Size(w*ww,h*hh),style=stroke)
        when(kind) {
            "reset" -> { drawArc(c,45f,285f,false,Offset(w*.16f,h*.16f),Size(w*.68f,h*.68f),style=stroke);line(.82f,.10f,.82f,.36f);line(.82f,.36f,.56f,.36f) }
            "apply" -> { line(.15f,.51f,.4f,.76f);line(.4f,.76f,.85f,.25f) }
            "preview" -> {
                val path=Path().apply {
                    moveTo(w*.07f,h*.50f)
                    cubicTo(w*.31f,h*.16f,w*.69f,h*.16f,w*.93f,h*.50f)
                    cubicTo(w*.69f,h*.84f,w*.31f,h*.84f,w*.07f,h*.50f)
                    close()
                }
                drawPath(path,c,style=stroke)
                drawCircle(c,w*.125f,style=stroke)
            }
            "shield-alert" -> {
                val path=Path().apply {
                    moveTo(w*.50f,h*.08f);lineTo(w*.86f,h*.23f);lineTo(w*.82f,h*.59f)
                    cubicTo(w*.766667f,h*.73f,w*.66f,h*.84f,w*.50f,h*.92f)
                    cubicTo(w*.34f,h*.84f,w*.233333f,h*.73f,w*.18f,h*.59f)
                    lineTo(w*.14f,h*.23f);close()
                }
                drawPath(path,c,style=stroke)
                line(.5f,.31f,.5f,.56f)
                drawCircle(c,w*.045f,Offset(w*.5f,h*.69f))
            }
            "heart" -> {
                val p=Path().apply {
                    moveTo(w*.5f,h*.85f)
                    cubicTo(w*.16f,h*.63f,w*.06f,h*.44f,w*.17f,h*.26f)
                    cubicTo(w*.27f,h*.10f,w*.43f,h*.16f,w*.5f,h*.31f)
                    cubicTo(w*.57f,h*.16f,w*.73f,h*.10f,w*.83f,h*.26f)
                    cubicTo(w*.94f,h*.44f,w*.84f,h*.63f,w*.5f,h*.85f)
                    close()
                }
                drawPath(p,c,style=stroke)
            }
            "library" -> {
                rect(.12f,.12f,.3f,.3f);rect(.58f,.12f,.3f,.3f)
                rect(.12f,.58f,.3f,.3f);rect(.58f,.58f,.3f,.3f)
            }
            "sparkles" -> {
                val p=Path().apply {
                    moveTo(w*.46f,h*.13f);lineTo(w*.56f,h*.40f);lineTo(w*.83f,h*.5f)
                    lineTo(w*.56f,h*.60f);lineTo(w*.46f,h*.87f);lineTo(w*.36f,h*.60f)
                    lineTo(w*.09f,h*.5f);lineTo(w*.36f,h*.40f);close()
                }
                drawPath(p,c,style=stroke)
                line(.83f,.08f,.83f,.30f);line(.72f,.19f,.94f,.19f)
            }
            "palette" -> {
                val p=Path().apply {
                    moveTo(w*.78f,h*.67f)
                    cubicTo(w*.98f,h*.46f,w*.8f,h*.09f,w*.48f,h*.10f)
                    cubicTo(w*.08f,h*.09f,w*.03f,h*.50f,w*.19f,h*.75f)
                    cubicTo(w*.33f,h*.98f,w*.63f,h*.94f,w*.62f,h*.78f)
                    cubicTo(w*.60f,h*.64f,w*.68f,h*.61f,w*.78f,h*.67f)
                    close()
                }
                drawPath(p,c,style=stroke)
                listOf(.28f to .38f,.46f to .25f,.66f to .31f).forEach { (x,y)->drawCircle(c,w*.055f,Offset(w*x,h*y)) }
            }
            "display" -> { rect(.10f,.15f,.80f,.55f);line(.5f,.70f,.5f,.86f);line(.27f,.86f,.73f,.86f) }
            "target" -> {
                drawCircle(c,w*.30f,style=stroke)
                drawCircle(c,w*.09f)
                line(.5f,.06f,.5f,.20f);line(.5f,.80f,.5f,.94f)
                line(.06f,.5f,.20f,.5f);line(.80f,.5f,.94f,.5f)
            }
            "info" -> { drawCircle(c,w*.39f,style=stroke);drawCircle(c,w*.055f,Offset(w*.5f,h*.31f));line(.5f,.46f,.5f,.73f) }
            "share" -> { line(.26f,.5f,.74f,.24f);line(.26f,.5f,.74f,.76f);listOf(.24f to .5f,.76f to .2f,.76f to .8f).forEach { (x,y)-> drawCircle(c,w*.10f,Offset(w*x,h*y)) } }
            "remove" -> { line(.15f,.26f,.85f,.26f);line(.35f,.14f,.65f,.14f);rect(.25f,.30f,.5f,.58f);line(.43f,.42f,.43f,.76f);line(.57f,.42f,.57f,.76f) }
            "image" -> { rect(.1f,.15f,.8f,.7f);drawCircle(c,w*.08f,Offset(w*.32f,h*.35f));line(.14f,.73f,.43f,.47f);line(.43f,.47f,.64f,.67f);line(.64f,.67f,.86f,.45f) }
            else -> {
                val down=kind=="import"
                line(.5f,.13f,.5f,.67f)
                val y=if(down) .67f else .13f
                val from=if(down) .47f else .33f
                line(.30f,from,.5f,y);line(.70f,from,.5f,y)
                line(.15f,.65f,.15f,.88f);line(.15f,.88f,.85f,.88f);line(.85f,.88f,.85f,.65f)
            }
        }
    }
}
