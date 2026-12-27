package com.headunit.blechecker;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Displays a system-wide TPMS modal overlay alert matching the dashboard design language
 * whenever pressure or temperature exceeds configured limits, even over CarPlay or other apps.
 */
public final class TpmsAlertOverlayManager {

    private static final long RE_ALERT_INTERVAL_MS = 60 * 1000L;
    private static TpmsAlertOverlayManager instance;

    public static synchronized TpmsAlertOverlayManager getInstance() {
        if (instance == null) {
            instance = new TpmsAlertOverlayManager();
        }
        return instance;
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private View overlayView;
    private LinearLayout listContainer;
    private Typeface cachedFont;
    private int foregroundActivityCount = 0;
    private boolean shownInForegroundSession = false;

    private final boolean[] slotAlertActive = new boolean[TpmsStore.SLOT_COUNT];
    private final long[] lastAlertShownMs = new long[TpmsStore.SLOT_COUNT];

    private TpmsAlertOverlayManager() {
    }

    public static boolean canShowOverlay(Context context) {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context);
    }

    public void onAppStarted() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (foregroundActivityCount == 0) {
                shownInForegroundSession = false;
            }
            foregroundActivityCount++;
        } else {
            mainHandler.post(this::onAppStarted);
        }
    }

    public void onAppStopped() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (foregroundActivityCount > 0) {
                foregroundActivityCount--;
            }
            if (foregroundActivityCount == 0) {
                shownInForegroundSession = false;
            }
        } else {
            mainHandler.post(this::onAppStopped);
        }
    }

    private boolean isAppInForeground() {
        return foregroundActivityCount > 0;
    }

    public void evaluateAndMaybeShow(Context context, TpmsStore store) {
        final Context appCtx = context.getApplicationContext();
        mainHandler.post(() -> evaluateOnMain(appCtx, store));
    }

    public void dismiss(Context context) {
        mainHandler.post(this::removeOverlayView);
    }

    public void resetCooldowns() {
        mainHandler.post(() -> {
            shownInForegroundSession = false;
            for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
                slotAlertActive[i] = false;
                lastAlertShownMs[i] = 0L;
            }
        });
    }

    private void evaluateOnMain(Context ctx, TpmsStore store) {
        if (store == null || !store.isAlertPopupAllowedNow()) {
            removeOverlayView();
            return;
        }

        long now = System.currentTimeMillis();
        List<TpmsStore.TyreSlot> activeAlerts = new ArrayList<>();
        boolean shouldTriggerPopup = false;

        for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
            TpmsStore.TyreSlot slot = store.getSlot(i);
            if (slot == null || !slot.isPaired() || !slot.hasReading() || !slot.isAlert()) {
                slotAlertActive[i] = false;
                continue;
            }

            activeAlerts.add(slot);

            boolean newBreach = !slotAlertActive[i];
            boolean intervalElapsed = lastAlertShownMs[i] == 0L || (now - lastAlertShownMs[i]) >= RE_ALERT_INTERVAL_MS;
            if (newBreach || intervalElapsed) {
                shouldTriggerPopup = true;
            }
        }

        if (activeAlerts.isEmpty()) {
            removeOverlayView();
            return;
        }

        if (!canShowOverlay(ctx)) {
            return;
        }

        if (overlayView != null) {
            populateAlertRows(ctx, store, activeAlerts);
            markShown(activeAlerts, now);
        } else if (shouldTriggerPopup) {
            // While TPMS app is open on screen, show modal alert at most once per visit.
            // Once user leaves TPMS app (e.g., to CarPlay/Maps), alerts trigger every 1 min again.
            if (isAppInForeground() && shownInForegroundSession) {
                return;
            }
            showOverlay(ctx, store, activeAlerts);
            markShown(activeAlerts, now);
        }
    }

    private void markShown(List<TpmsStore.TyreSlot> activeAlerts, long now) {
        if (isAppInForeground()) {
            shownInForegroundSession = true;
        }
        for (TpmsStore.TyreSlot slot : activeAlerts) {
            slotAlertActive[slot.index] = true;
            lastAlertShownMs[slot.index] = now;
        }
    }

    private void markDismissed(TpmsStore store) {
        if (isAppInForeground()) {
            shownInForegroundSession = true;
        }
        long now = System.currentTimeMillis();
        for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
            TpmsStore.TyreSlot s = store.getSlot(i);
            if (s != null && s.isPaired() && s.hasReading() && s.isAlert()) {
                slotAlertActive[i] = true;
                lastAlertShownMs[i] = now;
            }
        }
    }

    private void showOverlay(Context ctx, TpmsStore store, List<TpmsStore.TyreSlot> activeAlerts) {
        removeOverlayView();

        float d = ctx.getResources().getDisplayMetrics().density;
        Typeface font = getRoundedFont(ctx);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20, d), dp(14, d), dp(20, d), dp(16, d));

        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.parseColor("#3B4752"), Color.parseColor("#1E272E"), Color.parseColor("#141A20")}
        );
        cardBg.setCornerRadius(18f * d);
        cardBg.setStroke(dp(2, d), Color.parseColor("#F76B1C"));
        card.setBackground(cardBg);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            card.setElevation(16f * d);
        }

        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int modalW = Math.min(dp(580, d), Math.round(screenW * 0.90f));
        float btnTextSp = modalW < dp(480, d) ? 10.5f : 12.5f;

        // Top Header Bar: centered TPMS ALERT pill + top-right cross Close button
        FrameLayout headerBar = new FrameLayout(ctx);
        headerBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView tvHeader = new TextView(ctx);
        tvHeader.setText("TPMS ALERT");
        tvHeader.setTypeface(font, Typeface.BOLD);
        tvHeader.setTextSize(17f);
        tvHeader.setLetterSpacing(0.06f);
        tvHeader.setTextColor(Color.parseColor("#FBDA61"));
        tvHeader.setGravity(Gravity.CENTER);
        tvHeader.setPadding(dp(22, d), dp(8, d), dp(22, d), dp(8, d));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Color.parseColor("#1A2228"));
        pillBg.setCornerRadius(14f * d);
        pillBg.setStroke(dp(1, d), Color.parseColor("#334155"));
        tvHeader.setBackground(pillBg);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        hLp.gravity = Gravity.CENTER;
        tvHeader.setLayoutParams(hLp);
        headerBar.addView(tvHeader);

        // Cross icon button (Close -> pops again in 1 min on next breach event)
        TextView btnCloseCross = new TextView(ctx);
        btnCloseCross.setText("\u2715");
        btnCloseCross.setTypeface(font, Typeface.BOLD);
        btnCloseCross.setTextSize(15f);
        btnCloseCross.setTextColor(Color.parseColor("#E2E8F0"));
        btnCloseCross.setGravity(Gravity.CENTER);
        btnCloseCross.setContentDescription("Close");
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(Color.parseColor("#1A2228"));
        closeBg.setStroke(dp(1, d), Color.parseColor("#475569"));
        btnCloseCross.setBackground(closeBg);
        int closeSize = dp(34, d);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(closeSize, closeSize);
        cLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        btnCloseCross.setLayoutParams(cLp);
        btnCloseCross.setOnClickListener(v -> {
            markDismissed(store);
            removeOverlayView();
        });
        headerBar.addView(btnCloseCross);
        card.addView(headerBar);

        // Container for out-of-range tyre rows
        listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lLp.topMargin = dp(12, d);
        listContainer.setLayoutParams(lLp);
        card.addView(listContainer);

        populateAlertRows(ctx, store, activeAlerts);

        // Single adaptive row: Mute for 1 hr | Ignore until next boot | Turn off alerts
        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rLp.topMargin = dp(14, d);
        btnRow.setLayoutParams(rLp);

        Button btnSuppress = createActionButton(
                ctx, "Mute for 1 hr", "#2DD4BF", "#112A2A", "#2DD4BF", d, font, 1.05f, btnTextSp, true);
        btnSuppress.setOnClickListener(v -> {
            store.alertsEnabled = true;
            store.setAlertsMutedUntilBoot(false);
            store.alertsSuppressedUntilMs = System.currentTimeMillis() + 3600_000L;
            store.saveSettings();
            store.notifyListeners();
            removeOverlayView();
            Toast.makeText(ctx, "TPMS alert popups muted for 1 hour", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnSuppress);

        Button btnUntilBoot = createActionButton(
                ctx, "Ignore until next boot", "#FBDA61", "#261E10", "#F59E0B", d, font, 1.55f, btnTextSp, true);
        btnUntilBoot.setOnClickListener(v -> {
            store.alertsEnabled = true;
            store.alertsSuppressedUntilMs = 0L;
            store.setAlertsMutedUntilBoot(true);
            store.saveSettings();
            store.notifyListeners();
            removeOverlayView();
            Toast.makeText(ctx, "Alerts ignored until next headunit boot", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnUntilBoot);

        Button btnOff = createActionButton(
                ctx, "Turn off alerts", "#FCA5A5", "#2A1418", "#EF4444", d, font, 1.15f, btnTextSp, false);
        btnOff.setOnClickListener(v -> {
            store.alertsEnabled = false;
            store.alertsSuppressedUntilMs = 0L;
            store.setAlertsMutedUntilBoot(false);
            store.saveSettings();
            store.notifyListeners();
            removeOverlayView();
            Toast.makeText(ctx, "TPMS alert popups turned off", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnOff);
        card.addView(btnRow);

        int winType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                modalW,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                winType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.CENTER;

        try {
            windowManager = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (windowManager != null) {
                windowManager.addView(card, params);
                overlayView = card;
            }
        } catch (Throwable ignored) {
            overlayView = null;
        }
    }

    private void populateAlertRows(Context ctx, TpmsStore store, List<TpmsStore.TyreSlot> activeAlerts) {
        if (listContainer == null) {
            return;
        }
        listContainer.removeAllViews();
        float d = ctx.getResources().getDisplayMetrics().density;
        Typeface font = getRoundedFont(ctx);

        for (int idx = 0; idx < activeAlerts.size(); idx++) {
            TpmsStore.TyreSlot slot = activeAlerts.get(idx);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12, d), dp(10, d), dp(12, d), dp(10, d));
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setColor(Color.parseColor("#1A2228"));
            rowBg.setCornerRadius(12f * d);
            rowBg.setStroke(dp(1, d), Color.parseColor("#2B3744"));
            row.setBackground(rowBg);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (idx > 0) {
                rLp.topMargin = dp(8, d);
            }
            row.setLayoutParams(rLp);

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(slot.name);
            tvTitle.setTypeface(font, Typeface.BOLD);
            tvTitle.setTextColor(Color.parseColor("#E2E8F0"));
            tvTitle.setTextSize(15f);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            topRow.addView(tvTitle);

            TextView tvReason = new TextView(ctx);
            tvReason.setText(buildLimitReason(store, slot));
            tvReason.setTypeface(font, Typeface.BOLD);
            tvReason.setTextColor(Color.parseColor("#F76B1C"));
            tvReason.setTextSize(12f);
            topRow.addView(tvReason);
            row.addView(topRow);

            LinearLayout valRow = new LinearLayout(ctx);
            valRow.setOrientation(LinearLayout.HORIZONTAL);
            valRow.setBaselineAligned(true);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            vLp.topMargin = dp(4, d);
            valRow.setLayoutParams(vLp);

            boolean pressAlert = slot.lastPressurePsi < slot.lowPsi || slot.lastPressurePsi > slot.highPsi;
            boolean tempAlert = slot.lastTempC != Integer.MIN_VALUE && slot.lastTempC > slot.highTempC;

            ValueStatusView tvPress = new ValueStatusView(ctx);
            tvPress.setTypeface(font, Typeface.BOLD);
            tvPress.setSizesSp(30f, 16f);
            tvPress.setStatus(pressAlert ? ValueStatusView.STATUS_WARN : ValueStatusView.STATUS_NORMAL);
            tvPress.setValueAndUnit(store.formatPressure(slot.lastPressurePsi), " " + store.pressureUnitLabel());
            valRow.addView(tvPress);

            TextView tvSep = new TextView(ctx);
            tvSep.setTypeface(font);
            tvSep.setText("|");
            tvSep.setTextSize(22f);
            tvSep.setTextColor(Color.parseColor("#64748B"));
            tvSep.setPadding(dp(10, d), 0, dp(10, d), 0);
            valRow.addView(tvSep);

            ValueStatusView tvTemp = new ValueStatusView(ctx);
            tvTemp.setTypeface(font, Typeface.BOLD);
            tvTemp.setSizesSp(22f, 14f);
            tvTemp.setStatus(tempAlert ? ValueStatusView.STATUS_WARN : ValueStatusView.STATUS_NORMAL);
            String tVal = slot.lastTempC == Integer.MIN_VALUE ? "--" : store.formatTempValueOnly(slot.lastTempC);
            tvTemp.setValueAndUnit(tVal, " °" + store.tempUnit);
            valRow.addView(tvTemp);

            row.addView(valRow);
            listContainer.addView(row);
        }
    }

    private static String buildLimitReason(TpmsStore store, TpmsStore.TyreSlot slot) {
        String pUnit = store.pressureUnitLabel();
        if (slot.lastPressurePsi < slot.lowPsi) {
            return "Low Pressure (Min " + store.formatPressure(slot.lowPsi) + " " + pUnit + ")";
        }
        if (slot.lastPressurePsi > slot.highPsi) {
            return "High Pressure (Max " + store.formatPressure(slot.highPsi) + " " + pUnit + ")";
        }
        if (slot.lastTempC != Integer.MIN_VALUE && slot.lastTempC > slot.highTempC) {
            return "High Temp (Max " + store.formatTemp(slot.highTempC) + ")";
        }
        return slot.statusLabel();
    }

    private static Button createActionButton(
            Context ctx,
            String text,
            String textColorHex,
            String fillHex,
            String strokeHex,
            float d,
            Typeface font,
            float weight,
            float textSizeSp,
            boolean addEndMargin
    ) {
        Button b = new Button(ctx);
        b.setAllCaps(false);
        b.setText(text);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTypeface(font, Typeface.BOLD);
        b.setTextSize(textSizeSp);
        b.setTextColor(Color.parseColor(textColorHex));
        b.setPadding(dp(8, d), dp(8, d), dp(8, d), dp(8, d));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(38, d));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(fillHex));
        bg.setCornerRadius(10f * d);
        bg.setStroke(dp(1, d), Color.parseColor(strokeHex));
        b.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMarginEnd(addEndMargin ? dp(6, d) : 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void removeOverlayView() {
        if (overlayView != null && windowManager != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Throwable ignored) {
            }
        }
        overlayView = null;
        listContainer = null;
    }

    private Typeface getRoundedFont(Context ctx) {
        if (cachedFont != null) {
            return cachedFont;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                cachedFont = ctx.getResources().getFont(R.font.rounded_font);
                return cachedFont;
            } catch (Throwable ignored) {
            }
        }
        cachedFont = Typeface.DEFAULT_BOLD;
        return cachedFont;
    }

    private static int dp(int val, float d) {
        return Math.round(val * d);
    }
}
