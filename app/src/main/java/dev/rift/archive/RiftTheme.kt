package dev.rift.archive

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup

data class RiftPalette(val dark:Boolean,val amoled:Boolean,val bg:Int,val surface:Int,val ink:Int,val muted:Int,val line:Int,val accent:Int,val accentSoft:Int,val onAccent:Int)
object RiftTheme {
    private fun prefs(context:Context)=context.getSharedPreferences("rift_settings",Context.MODE_PRIVATE)
    private fun c(s:String)=Color.parseColor(s)
    fun palette(context:Context):RiftPalette {
        val p=prefs(context);val mode=p.getString("theme_mode","system")?:"system"
        val dark=mode=="dark"||mode=="amoled"||(mode=="system"&&context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES)
        val black=mode=="amoled"
        val monet=p.getBoolean("monet",false)&&Build.VERSION.SDK_INT>=31
        fun tone(id:Int,fallback:Int)=if(monet)runCatching{context.getColor(id)}.getOrDefault(fallback) else fallback
        val accent=if(dark)tone(android.R.color.system_accent1_200,c("#A1B1FF")) else tone(android.R.color.system_accent1_700,c("#365CF5"))
        val soft=if(dark)tone(android.R.color.system_accent1_800,c("#273657")) else tone(android.R.color.system_accent1_100,c("#E8EDFF"))
        val bg=if(black)Color.BLACK else if(dark)tone(android.R.color.system_neutral1_900,c("#111723")) else tone(android.R.color.system_neutral1_50,c("#F5F7FC"))
        val surface=if(black)c("#101010") else if(dark)tone(android.R.color.system_neutral1_800,c("#192232")) else Color.WHITE
        return RiftPalette(dark,black,bg,surface,if(dark)c("#F1F3F9")else c("#172338"),if(dark)c("#AAB2BF")else c("#56647A"),if(black)c("#222222")else if(dark)c("#2C394E")else c("#E3E8F1"),accent,soft,if(dark)c("#111723")else Color.WHITE)
    }
    fun beforeCreate(activity:Activity){
        val p=palette(activity);val monet=Build.VERSION.SDK_INT>=31&&prefs(activity).getBoolean("monet",false)
        activity.setTheme(when{
            p.amoled&&monet->R.style.AppThemeMonetAmoled
            p.amoled->R.style.AppThemeAmoled
            p.dark&&monet->R.style.AppThemeMonetDark
            p.dark->R.style.AppThemeDark
            monet->R.style.AppThemeMonetLight
            else->R.style.AppTheme
        })
    }
    @Suppress("DEPRECATION")
    fun apply(activity:Activity,p:RiftPalette){
        activity.window.statusBarColor=p.surface;activity.window.navigationBarColor=p.bg
        activity.window.decorView.systemUiVisibility=if(p.dark)0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }
    fun dialog(activity:Activity,onChanged:()->Unit){
        val p=prefs(activity);val choices= arrayOf("System default","Light","Dark","AMOLED black")
        val values=arrayOf("system","light","dark","amoled")
        val box=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setPadding(24,8,24,12)}
        val radio=RadioGroup(activity).apply{orientation=RadioGroup.VERTICAL}
        choices.forEachIndexed{i,label->radio.addView(RadioButton(activity).apply{id=100+i;text=label;isChecked=values[i]==p.getString("theme_mode","system")})}
        val monet=CheckBox(activity).apply{text=if(Build.VERSION.SDK_INT>=31)"Monet · wallpaper colors" else "Monet requires Android 12+";isEnabled=Build.VERSION.SDK_INT>=31;isChecked=p.getBoolean("monet",false)}
        box.addView(radio);box.addView(monet)
        val motionValues=arrayOf("adaptive","reduced","off")
        val motionLabel=android.widget.TextView(activity).apply{text="Animation style";setPadding(0,12,0,0);setTypeface(typeface,android.graphics.Typeface.BOLD)}
        val motion=android.widget.Spinner(activity).apply{
            adapter=android.widget.ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Adaptive (recommended)","Reduced motion","Off"))
            setSelection(motionValues.indexOf(p.getString("motion_mode","adaptive")).coerceAtLeast(0))
            contentDescription="Animation style"
        }
        box.addView(motionLabel);box.addView(motion)
        val scroll=android.widget.ScrollView(activity).apply{addView(box)}
        AlertDialog.Builder(activity).setTitle("Appearance").setView(scroll).setPositiveButton("Apply"){_,_->
            val index=(radio.checkedRadioButtonId-100).coerceIn(0,3)
            p.edit().putString("theme_mode",values[index]).putBoolean("monet",monet.isChecked).putString("motion_mode",motionValues[motion.selectedItemPosition.coerceIn(0,2)]).apply();onChanged()
        }.setNegativeButton("Cancel",null).show()
    }
}
