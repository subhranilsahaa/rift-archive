package dev.rift.testcaller;
import android.app.Activity;
import android.content.Intent;
import android.content.ClipData;
import android.net.Uri;
import android.os.Bundle;
import android.widget.*;
import android.util.Log;
import java.util.LinkedHashSet;
public final class CallerActivity extends Activity {
    TextView status; Uri lastUri;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(24,24,24,24);
        status=new TextView(this);box.addView(status);setContentView(box);
        add(box,"Choose one PDF","application/pdf",false,false);
        add(box,"Choose multiple images","image/*",true,false);
        add(box,"Choose local-only files","*/*",true,true);
        add(box,"Choose any files (Drive allowed)","*/*",true,false);
        Button saf=new Button(this);saf.setText("Choose via system Files");box.addView(saf);
        saf.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);startActivityForResult(i,11);});
        Button reopen=new Button(this);reopen.setText("Reopen selected document");box.addView(reopen);
        reopen.setOnClickListener(v->{try(var in=getContentResolver().openInputStream(lastUri)){if(in==null)throw new Exception("no stream");in.read();status.setText("SELECTED READ ALLOWED");}catch(Exception x){status.setText("SELECTED READ DENIED");}});
        Button probe=new Button(this);probe.setText("Test ungranted URI");box.addView(probe);
        probe.setOnClickListener(v->{try(var in=getContentResolver().openInputStream(android.provider.DocumentsContract.buildDocumentUri("dev.rift.archive.documents","primary:Download/RiftSafSecret.txt"))){status.setText("UNGRANTED READ ALLOWED");}catch(Exception x){status.setText("UNGRANTED READ DENIED");Log.i("RiftCaller","UNGRANTED READ DENIED");}});
    }
    void add(LinearLayout parent,String name,String mime,boolean multi,boolean local){
        Button b=new Button(this);b.setText(name);parent.addView(b);
        b.setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.setClassName("dev.rift.archive","dev.rift.archive.PickerActivity");i.setType(mime);
            i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multi);i.putExtra(Intent.EXTRA_LOCAL_ONLY,local);
            startActivityForResult(i,10);
        });
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(result!=RESULT_OK||data==null){status.setText("CANCELLED");Log.i("RiftCaller","CANCELLED");return;}
        LinkedHashSet<Uri> uris=new LinkedHashSet<>();if(data.getData()!=null)uris.add(data.getData());
        ClipData clip=data.getClipData();if(clip!=null)for(int n=0;n<clip.getItemCount();n++)if(clip.getItemAt(n).getUri()!=null)uris.add(clip.getItemAt(n).getUri());
        if(req==11&&!uris.isEmpty())lastUri=uris.iterator().next();
        int readable=0,readOnly=0;
        for(Uri u:uris){
            try(var in=getContentResolver().openInputStream(u)){if(in!=null){in.read();readable++;}}catch(Exception e){Log.e("RiftCaller","READ FAILED",e);}
            if("dev.rift.archive.files".equals(u.getAuthority())||"dev.rift.archive.documents".equals(u.getAuthority())){
                // Never request a write descriptor for external providers:
                // an incorrectly granted cloud URI could otherwise truncate data.
                try(var out=getContentResolver().openFileDescriptor(u,"w")){Log.e("RiftCaller","Unexpected write access");}catch(Exception e){readOnly++;}
            }
        }
        String message="Selected="+uris.size()+" readable="+readable+" Rift read-only="+readOnly;
        if(req==11)message+=" authority="+(uris.isEmpty()?"none":uris.iterator().next().getAuthority());
        status.setText(message);Log.i("RiftCaller",message);
    }
}
