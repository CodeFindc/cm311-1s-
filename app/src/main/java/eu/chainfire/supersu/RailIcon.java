package eu.chainfire.supersu;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** Stroke icons on a shared 24-unit grid, ordered like the navigation rail. */
final class RailIcon extends Drawable {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ColorStateList colors;
    private final int kind, size;

    RailIcon(int kind, int size, int color) {
        this(kind, size, ColorStateList.valueOf(color));
    }

    RailIcon(int kind, int size, ColorStateList colors) {
        this.kind = kind;
        this.size = size;
        this.colors = colors;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.9f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(colors.getDefaultColor());
    }

    public boolean isStateful() { return colors.isStateful(); }
    protected boolean onStateChange(int[] state) {
        p.setColor(colors.getColorForState(state, colors.getDefaultColor()));
        invalidateSelf();
        return true;
    }
    public int getIntrinsicWidth() { return size; }
    public int getIntrinsicHeight() { return size; }
    public void setAlpha(int alpha) { p.setAlpha(alpha); }
    public void setColorFilter(android.graphics.ColorFilter f) { p.setColorFilter(f); }
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width()/24f, getBounds().height()/24f);
        switch (kind) {
            case 0:
                for (int x=3; x<=14; x+=11)
                    for (int y=3; y<=14; y+=11) c.drawRoundRect(x,y,x+7,y+7,2,2,p);
                break;
            case 1:
                c.drawRoundRect(4,10,20,21,3,3,p);
                c.drawArc(7,2,17,16,180,180,false,p);
                c.drawLine(12,14,12,17,p);
                break;
            case 2:
                c.drawRoundRect(4,2,20,22,3,3,p);
                for (int y=7; y<=17; y+=5) c.drawLine(8,y,16,y,p);
                break;
            case 3:
                for (int i=0;i<2;i++) {
                    c.drawLine(3,7,21,7,p);
                    c.drawLine(17,3,21,7,p);
                    c.drawLine(17,11,21,7,p);
                    c.rotate(180,12,12);
                }
                break;
            case 4:
                c.drawLine(3,9,3,4,p);
                c.drawLine(3,4,21,4,p);
                c.drawLine(21,4,21,20,p);
                c.drawLine(21,20,14,20,p);
                for (int r=1;r<=9;r+=4) c.drawArc(3-r,20-r,3+r,20+r,270,90,false,p);
                break;
            case 5:
                c.drawArc(2,4,22,24,155,230,false,p);
                c.drawLine(12,15,17,9,p);
                c.drawCircle(12,15,1.5f,p);
                break;
            default:
                c.drawCircle(12,12,7,p);
                c.drawCircle(12,12,2,p);
                for (int i=0;i<8;i++) {
                    c.drawLine(12,2,12,5,p);
                    c.rotate(45,12,12);
                }
        }
        c.restore();
    }
}
