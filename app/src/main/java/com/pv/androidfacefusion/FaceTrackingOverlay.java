package com.pv.androidfacefusion;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

public class FaceTrackingOverlay extends View {
    static class FaceMark {
        final Rect bounds; final Float smile, leftEye, rightEye; final float yaw;
        FaceMark(Rect b, Float s, Float l, Float r, float y) { bounds=new Rect(b); smile=s; leftEye=l; rightEye=r; yaw=y; }
    }
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<FaceMark> faces = new ArrayList<>();
    private int frameWidth=1, frameHeight=1;
    public FaceTrackingOverlay(Context c, AttributeSet a) { super(c,a); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(4f); }
    void setFaces(List<FaceMark> f, int w, int h) { faces=f; frameWidth=Math.max(1,w); frameHeight=Math.max(1,h); invalidate(); }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // A visible tracking guide only; no identity replacement is composited.
        float sx=getWidth()/(float)frameWidth, sy=getHeight()/(float)frameHeight;
        paint.setStyle(Paint.Style.STROKE);
        for (FaceMark f:faces) {
            float left=getWidth()-f.bounds.right*sx, right=getWidth()-f.bounds.left*sx;
            float top=f.bounds.top*sy, bottom=f.bounds.bottom*sy;
            paint.setARGB(235,0,220,190);
            canvas.drawRoundRect(left,top,right,bottom,28,28,paint);
            paint.setStyle(Paint.Style.FILL);
            float cx=(left+right)/2f, cy=top+(bottom-top)*0.43f;
            float eyeY=top+(bottom-top)*0.38f;
            float eyeOffset=(right-left)*0.19f;
            canvas.drawCircle(cx-eyeOffset,eyeY,7,paint);
            canvas.drawCircle(cx+eyeOffset,eyeY,7,paint);
            float mouthY=top+(bottom-top)*0.70f;
            float mouthWidth=(right-left)*0.13f*(1f+(f.smile==null?0f:f.smile));
            canvas.drawOval(cx-mouthWidth,mouthY-5,cx+mouthWidth,mouthY+5,paint);
            paint.setStyle(Paint.Style.STROKE);
        }
    }
}