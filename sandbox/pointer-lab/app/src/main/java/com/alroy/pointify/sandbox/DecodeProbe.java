package com.alroy.pointify.sandbox;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Parcel;
import android.util.TypedValue;
import android.view.PointerIcon;

/** Fresh app process only; never injects into system_server. */
public final class DecodeProbe extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        StringBuilder out = new StringBuilder();
        try {
            Context app = getTargetContext();
            inspect("app", app.getResources(), app.getTheme(), out);
            try {
                Context framework = app.createPackageContext("android", 0);
                inspect("framework-context", framework.getResources(), framework.getTheme(), out);
            } catch (Exception e) { out.append("framework-context unavailable: ").append(e).append('\n'); }
            inspect("global-system", Resources.getSystem(), null, out);
            out.append("DECODE_PROBE_COMPLETE=true\n");
            result.putString("stream", out.toString());
            finish(Activity.RESULT_OK, result);
        } catch (Exception e) {
            out.append("PROBE_FAILURE=").append(e).append('\n');
            result.putString("stream", out.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
    private static void inspect(String label, Resources res, Resources.Theme theme, StringBuilder out) {
        out.append("CONTEXT=").append(label).append(" density=").append(res.getDisplayMetrics().densityDpi)
            .append(" config=").append(res.getConfiguration()).append('\n');
        int id = res.getIdentifier("pointer_arrow_vector", "drawable", "android");
        int iconId = res.getIdentifier("pointer_arrow_vector_icon", "drawable", "android");
        try {
            TypedValue value = new TypedValue();
            res.getValue(id, value, true);
            out.append(label).append(" VALUE=").append(value.string).append(" density=").append(value.density)
                .append(" cookie=").append(value.assetCookie).append('\n');
            Drawable dr = res.getDrawable(id, theme);
            int w=dr.getIntrinsicWidth(), h=dr.getIntrinsicHeight();
            if(w<=0 || h<=0 || w>512 || h>512) throw new IllegalStateException("Unexpected drawable extent");
            Bitmap bm=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            dr.setBounds(0,0,w,h);
            dr.draw(new Canvas(bm));
            report(label+" DRAWABLE "+dr.getClass().getSimpleName(),bm,out);
            bm.recycle();
        } catch (Exception | LinkageError e) { out.append(label).append(" DRAWABLE_ERROR=").append(e).append('\n'); }
        try {
            PointerIcon pointer=(PointerIcon)PointerIcon.class.getMethod("load",Resources.class,int.class)
                .invoke(null,res,iconId);
            Parcel parcel=Parcel.obtain();
            try {
                pointer.writeToParcel(parcel,0);
                parcel.setDataPosition(0);
                int type=parcel.readInt();
                if(type!=-1) throw new IllegalStateException("Expected TYPE_CUSTOM, got "+type);
                Bitmap bm=Bitmap.CREATOR.createFromParcel(parcel);
                report(label+" POINTER_BITMAP",bm,out);
                out.append(label).append(" HOTSPOT=").append(parcel.readFloat()).append(',').append(parcel.readFloat()).append('\n');
                bm.recycle();
            } finally { parcel.recycle(); }
        } catch (Exception | LinkageError e) { out.append(label).append(" POINTER_BITMAP_UNAVAILABLE=").append(e).append('\n'); }
    }
    private static void report(String label, Bitmap bm, StringBuilder out) {
        int w=bm.getWidth(),h=bm.getHeight();
        if(w<=0||h<=0||w>512||h>512) throw new IllegalStateException("Unexpected bitmap extent");
        int pink=0,cyan=0,opaque=0;
        int[] pixels=new int[w*h]; bm.getPixels(pixels,0,w,0,0,w,h);
        for(int c:pixels) {
            if((c>>>24)<128) continue;
            opaque++;
            int r=(c>>>16)&255,g=(c>>>8)&255,b=c&255;
            if(r>=180&&g<=90&&b>=110)pink++;
            if(r<=90&&g>=145&&b>=180)cyan++;
        }
        out.append(label).append(" pixels=").append(w).append('x').append(h)
            .append(" opaque=").append(opaque).append(" pink=").append(pink)
            .append(" cyan=").append(cyan).append('\n');
    }
}
