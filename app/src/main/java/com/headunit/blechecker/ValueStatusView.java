package com.headunit.blechecker;

import android.content.Context;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.text.SpannableString;
import android.text.TextPaint;
import android.text.style.AbsoluteSizeSpan;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * Displays a numeric reading with a smaller inline unit and supports normal white,
 * muted grey, or amber-to-orange gradient alert styling (matching TPMS V5.9 design language).
 */
public class ValueStatusView extends TextView implements Runnable {

    public static final int STATUS_NORMAL = 1;
    public static final int STATUS_WARN = 2;
    public static final int STATUS_DIM = 3;

    private static final int WARN_TOP = Color.parseColor("#FBDA61");
    private static final int WARN_BOTTOM = Color.parseColor("#F76B1C");
    private static final int COLOR_DIM = Color.parseColor("#94A3B8");

    private int valueSizePx;
    private int unitSizePx;
    private int status = STATUS_NORMAL;
    private LinearGradient warnGradient;
    private int lastGradHeight = -1;

    public ValueStatusView(Context context) {
        this(context, null);
    }

    public ValueStatusView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setIncludeFontPadding(false);
        setTextColor(Color.WHITE);
        valueSizePx = spToPx(34f);
        unitSizePx = spToPx(18f);
    }

    public void setSizesSp(float valueSp, float unitSp) {
        this.valueSizePx = spToPx(valueSp);
        this.unitSizePx = spToPx(unitSp);
    }

    public void setSizesPx(int valuePx, int unitPx) {
        this.valueSizePx = valuePx;
        this.unitSizePx = unitPx;
    }

    public void setValueAndUnit(String value, String unit) {
        String v = value != null ? value : "--";
        String u = unit != null ? unit : "";
        String full = v + u;
        SpannableString ss = new SpannableString(full);
        ss.setSpan(new AbsoluteSizeSpan(valueSizePx, false), 0, v.length(), SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!u.isEmpty()) {
            ss.setSpan(new AbsoluteSizeSpan(unitSizePx, false), v.length(), full.length(), SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        setText(ss, BufferType.SPANNABLE);
    }

    public void setStatus(int newStatus) {
        if (this.status != newStatus) {
            this.status = newStatus;
            refreshShader();
        }
    }

    private void refreshShader() {
        if (getMeasuredHeight() == 0) {
            post(this);
        } else {
            run();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (status == STATUS_WARN && h > 0 && h != lastGradHeight) {
            run();
        }
    }

    @Override
    public void run() {
        TextPaint paint = getPaint();
        if (status == STATUS_WARN) {
            int h = Math.max(1, getMeasuredHeight());
            if (warnGradient == null || lastGradHeight != h) {
                lastGradHeight = h;
                warnGradient = new LinearGradient(
                        0f, 0f, 0f, h,
                        new int[]{WARN_TOP, WARN_BOTTOM},
                        new float[]{0f, 0.85f},
                        Shader.TileMode.CLAMP
                );
            }
            paint.setShader(warnGradient);
            setTextColor(WARN_BOTTOM);
        } else if (status == STATUS_DIM) {
            paint.setShader(null);
            setTextColor(COLOR_DIM);
        } else {
            paint.setShader(null);
            setTextColor(Color.WHITE);
        }
        invalidate();
    }

    private int spToPx(float sp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics()));
    }
}
