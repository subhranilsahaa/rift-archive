package dev.rift.archive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.widget.TextView

/** Compact original line icons, tintable without bitmap allocations. */
class IconText(context:Context):TextView(context){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevron=Path().apply{moveTo(15f,5f);lineTo(8f,12f);lineTo(15f,19f)}
    companion object {private val icons=setOf("☰","▦","☷","⋮","‹","↻","×","⌕","+")}
    override fun onDraw(canvas:Canvas){
        val symbol=text.toString()
        if(symbol !in icons){super.onDraw(canvas);return}
        val size=24*resources.displayMetrics.density
        canvas.save();canvas.translate((width-size)/2,(height-size)/2);canvas.scale(size/24,size/24)
        paint.color=currentTextColor;paint.style=Paint.Style.STROKE;paint.strokeWidth=1.9f;paint.strokeCap=Paint.Cap.ROUND;paint.strokeJoin=Paint.Join.ROUND
        fun line(x1:Float,y1:Float,x2:Float,y2:Float){canvas.drawLine(x1,y1,x2,y2,paint)}
        when(symbol){
            "☰"->{line(4f,6f,20f,6f);line(4f,12f,20f,12f);line(4f,18f,20f,18f)}
            "▦"->{for(x in listOf(4f,13f))for(y in listOf(4f,13f))canvas.drawRoundRect(x,y,x+7,y+7,1.2f,1.2f,paint)}
            "☷"->{for(y in listOf(5f,12f,19f)){line(9f,y,20f,y);paint.style=Paint.Style.FILL;canvas.drawCircle(4f,y,1.3f,paint);paint.style=Paint.Style.STROKE}}
            "⋮"->{paint.style=Paint.Style.FILL;for(y in listOf(5f,12f,19f))canvas.drawCircle(12f,y,1.6f,paint)}
            "‹"->{canvas.drawPath(chevron,paint)}
            "↻"->{canvas.drawArc(4f,4f,20f,20f,-70f,305f,false,paint);line(20f,3f,20f,9f);line(20f,9f,14f,9f)}
            "×"->{line(6f,6f,18f,18f);line(18f,6f,6f,18f)}
            "⌕"->{canvas.drawCircle(10.5f,10.5f,6f,paint);line(15f,15f,20f,20f)}
            "+"->{line(12f,5f,12f,19f);line(5f,12f,19f,12f)}
        }
        canvas.restore()
    }
}
