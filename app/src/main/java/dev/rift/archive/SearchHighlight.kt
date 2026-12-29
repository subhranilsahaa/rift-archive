package dev.rift.archive

import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan

internal fun highlightFilename(name:String,query:String,accent:Int):CharSequence {
    if(query.isBlank())return name
    var at=name.indexOf(query,ignoreCase=true)
    if(at<0)return name
    val span=SpannableString(name)
    while(at>=0){
        val end=at+query.length
        span.setSpan(ForegroundColorSpan(accent),at,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        at=name.indexOf(query,end,ignoreCase=true)
    }
    return span
}
