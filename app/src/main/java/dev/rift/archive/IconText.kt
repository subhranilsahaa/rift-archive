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
    companion object {private val icons=setOf("☰","▦","☷","⋮","‹","↻","×","⌕","+","recent","storage","download","bookmark","folder","image","video","audio","document","archive","cloud","shield","theme","copy","cut","share","open","edit","info","select","delete","split")}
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
            "↻"->{canvas.drawArc(4.5f,4.5f,19.5f,19.5f,35f,280f,false,paint);val tip=17.3f;line(tip,6.7f,tip,2.4f);line(tip,6.7f,13f,6.7f)}
            "×"->{line(6f,6f,18f,18f);line(18f,6f,6f,18f)}
            "⌕"->{canvas.drawCircle(10.5f,10.5f,6f,paint);line(15f,15f,20f,20f)}
            "+"->{line(12f,5f,12f,19f);line(5f,12f,19f,12f)}
            "recent"->{canvas.drawCircle(12f,12f,8.2f,paint);line(12f,7f,12f,12f);line(12f,12f,16f,14.5f)}
            "storage"->{canvas.drawRoundRect(4f,4f,20f,20f,3f,3f,paint);line(4f,14f,20f,14f);canvas.drawCircle(16f,17f,.7f,paint)}
            "download"->{line(12f,3f,12f,14f);line(7f,10f,12f,15f);line(12f,15f,17f,10f);line(4f,17f,4f,20f);line(4f,20f,20f,20f);line(20f,20f,20f,17f)}
            "bookmark"->{canvas.drawPath(Path().apply{moveTo(6f,4f);lineTo(18f,4f);lineTo(18f,20f);lineTo(12f,15f);lineTo(6f,20f);close()},paint)}
            "folder"->{canvas.drawPath(Path().apply{moveTo(3f,7f);lineTo(3f,5f);lineTo(10f,5f);lineTo(12f,8f);lineTo(21f,8f);lineTo(21f,19f);lineTo(3f,19f);close()},paint)}
            "image"->{canvas.drawRoundRect(3f,4f,21f,20f,2f,2f,paint);canvas.drawCircle(8f,9f,1.7f,paint);line(4f,18f,11f,12f);line(11f,12f,15f,16f);line(15f,16f,18f,12f);line(18f,12f,21f,15f)}
            "video"->{canvas.drawRoundRect(3f,5f,21f,19f,2f,2f,paint);canvas.drawPath(Path().apply{moveTo(10f,8f);lineTo(16f,12f);lineTo(10f,16f);close()},paint)}
            "audio"->{line(9f,16f,9f,5f);line(9f,5f,19f,3f);line(19f,3f,19f,14f);canvas.drawOval(3f,14f,9f,19f,paint);canvas.drawOval(13f,12f,19f,17f,paint)}
            "document"->{canvas.drawRoundRect(5f,3f,19f,21f,2f,2f,paint);line(8f,8f,16f,8f);line(8f,12f,16f,12f);line(8f,16f,14f,16f)}
            "archive"->{canvas.drawRoundRect(4f,7f,20f,21f,1.5f,1.5f,paint);canvas.drawRoundRect(3f,3f,21f,7f,1f,1f,paint);line(9f,11f,15f,11f)}
            "cloud"->{canvas.drawPath(Path().apply{moveTo(6f,18f);cubicTo(0f,18f,1f,10f,7f,10f);cubicTo(7f,2f,19f,2f,19f,11f);cubicTo(25f,11f,23f,18f,18f,18f);close()},paint)}
            "shield"->{canvas.drawPath(Path().apply{moveTo(12f,3f);lineTo(20f,6f);lineTo(20f,12f);quadTo(20f,18f,12f,21f);quadTo(4f,18f,4f,12f);lineTo(4f,6f);close()},paint);line(8f,12f,11f,15f);line(11f,15f,16f,10f)}
            "copy"->{canvas.drawRoundRect(8f,8f,20f,21f,2f,2f,paint);canvas.drawPath(Path().apply{moveTo(5f,16f);lineTo(4f,16f);lineTo(4f,3f);lineTo(16f,3f);lineTo(16f,5f)},paint)}
            "cut"->{canvas.drawCircle(6f,6f,3f,paint);canvas.drawCircle(6f,18f,3f,paint);line(8f,8f,20f,20f);line(8f,16f,20f,4f)}
            "share"->{canvas.drawCircle(6f,12f,2.7f,paint);canvas.drawCircle(18f,5f,2.7f,paint);canvas.drawCircle(18f,19f,2.7f,paint);line(8.5f,10.5f,15.5f,6.5f);line(8.5f,13.5f,15.5f,17.5f)}
            "open"->{canvas.drawPath(Path().apply{moveTo(11f,4f);lineTo(4f,4f);lineTo(4f,20f);lineTo(20f,20f);lineTo(20f,13f)},paint);line(12f,12f,21f,3f);line(15f,3f,21f,3f);line(21f,3f,21f,9f)}
            "edit"->{canvas.drawPath(Path().apply{moveTo(4f,20f);lineTo(5f,14f);lineTo(16f,3f);lineTo(21f,8f);lineTo(10f,19f);close()},paint);line(13f,6f,18f,11f)}
            "info"->{canvas.drawCircle(12f,12f,9f,paint);line(12f,11f,12f,17f);paint.style=Paint.Style.FILL;canvas.drawCircle(12f,7.5f,1f,paint)}
            "select"->{canvas.drawRoundRect(3f,3f,21f,21f,3f,3f,paint);line(7f,12f,10f,15f);line(10f,15f,17f,8f)}
            "delete"->{line(3f,6f,21f,6f);line(9f,3f,15f,3f);canvas.drawPath(Path().apply{moveTo(6f,6f);lineTo(7f,21f);lineTo(17f,21f);lineTo(18f,6f)},paint);line(10f,10f,10f,17f);line(14f,10f,14f,17f)}
            "split"->{line(12f,3f,12f,9f);line(12f,9f,5f,16f);line(12f,9f,19f,16f);line(5f,16f,5f,11f);line(5f,16f,10f,16f);line(19f,16f,19f,11f);line(19f,16f,14f,16f)}
            "theme"->{canvas.drawCircle(12f,12f,8f,paint);paint.style=Paint.Style.FILL;canvas.drawArc(4f,4f,20f,20f,-90f,180f,true,paint)}

        }
        canvas.restore()
    }
}
