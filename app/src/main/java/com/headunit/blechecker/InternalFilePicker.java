package com.headunit.blechecker;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Built-in SAI-style internal file & folder browser dialog for headunits
 * (e.g. Topway T3L / myTVS) that lack Android's DocumentsUI file picker.
 */
public final class InternalFilePicker {

    public interface Callback {
        void onFileChosen(File file);
    }

    private static final class Entry {
        final File file;
        final String displayName;
        final String badge;
        final String meta;
        final boolean isParent;
        final boolean isEmptyHint;

        Entry(File file, String displayName, String badge, String meta, boolean isParent, boolean isEmptyHint) {
            this.file = file;
            this.displayName = displayName;
            this.badge = badge;
            this.meta = meta;
            this.isParent = isParent;
            this.isEmptyHint = isEmptyHint;
        }
    }

    private InternalFilePicker() {
    }

    public static void showImportPicker(Activity activity, Callback callback, Runnable systemPickerFallback) {
        showPicker(activity, false, null, callback, systemPickerFallback);
    }

    public static void showExportPicker(Activity activity, String defaultFileName, Callback callback, Runnable systemPickerFallback) {
        showPicker(activity, true, defaultFileName, callback, systemPickerFallback);
    }

    private static void showPicker(
            Activity activity,
            boolean exportMode,
            String defaultFileName,
            Callback callback,
            Runnable systemPickerFallback
    ) {
        float d = activity.getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0F172A"));
        root.setPadding(dp(14, d), dp(10, d), dp(14, d), dp(10, d));

        // Quick-location shortcuts + .json filter chip
        HorizontalScrollView hsv = new HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(chipRow);
        root.addView(hsv);

        File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File sdcardDir = Environment.getExternalStorageDirectory();
        File appDir = activity.getExternalFilesDir(null);
        if (appDir == null) {
            appDir = activity.getFilesDir();
        }

        File initialDir = chooseInitialDir(downloadsDir, sdcardDir, appDir);
        final File[] currentDirRef = new File[]{initialDir};
        final boolean[] jsonOnlyRef = new boolean[]{!exportMode};

        TextView tvPath = new TextView(activity);
        tvPath.setTextColor(Color.parseColor("#2DD4BF"));
        tvPath.setTextSize(12f);
        tvPath.setTypeface(Typeface.MONOSPACE);
        tvPath.setSingleLine(true);
        tvPath.setEllipsize(TextUtils.TruncateAt.START);
        tvPath.setPadding(dp(4, d), dp(8, d), dp(4, d), dp(6, d));
        root.addView(tvPath);

        ListView listView = new ListView(activity);
        listView.setDivider(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.parseColor("#1E293B"), Color.parseColor("#1E293B")}));
        listView.setDividerHeight(dp(1, d));
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(exportMode ? 210 : 260, d)
        );
        listView.setLayoutParams(listLp);
        root.addView(listView);

        final EditText etFileName;
        if (exportMode) {
            TextView tvSaveLbl = new TextView(activity);
            tvSaveLbl.setText("File name:");
            tvSaveLbl.setTextColor(Color.parseColor("#94A3B8"));
            tvSaveLbl.setTextSize(12f);
            tvSaveLbl.setPadding(dp(2, d), dp(8, d), dp(2, d), dp(4, d));
            root.addView(tvSaveLbl);

            etFileName = new EditText(activity);
            etFileName.setText(defaultFileName != null ? defaultFileName : "jk_tpms_mappings.json");
            etFileName.setTextColor(Color.WHITE);
            etFileName.setTextSize(14f);
            etFileName.setSingleLine(true);
            etFileName.setPadding(dp(10, d), dp(8, d), dp(10, d), dp(8, d));
            GradientDrawable etBg = new GradientDrawable();
            etBg.setColor(Color.parseColor("#1E293B"));
            etBg.setCornerRadius(8f * d);
            etBg.setStroke(dp(1, d), Color.parseColor("#334155"));
            etFileName.setBackground(etBg);
            root.addView(etFileName);
        } else {
            etFileName = null;
        }

        List<Entry> entries = new ArrayList<>();
        ArrayAdapter<Entry> adapter = new ArrayAdapter<Entry>(activity, 0, entries) {
            @Override
            public boolean isEnabled(int position) {
                return !getItem(position).isEmptyHint;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                TextView tvBadge;
                TextView tvName;
                TextView tvMeta;
                if (convertView instanceof LinearLayout) {
                    row = (LinearLayout) convertView;
                    tvBadge = (TextView) row.getChildAt(0);
                    LinearLayout textCol = (LinearLayout) row.getChildAt(1);
                    tvName = (TextView) textCol.getChildAt(0);
                    tvMeta = (TextView) textCol.getChildAt(1);
                } else {
                    row = new LinearLayout(activity);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setMinimumHeight(dp(46, d));
                    row.setPadding(dp(6, d), dp(6, d), dp(6, d), dp(6, d));

                    tvBadge = new TextView(activity);
                    tvBadge.setGravity(Gravity.CENTER);
                    tvBadge.setTextSize(10f);
                    tvBadge.setTypeface(Typeface.DEFAULT_BOLD);
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(44, d), dp(24, d));
                    bLp.setMarginEnd(dp(10, d));
                    tvBadge.setLayoutParams(bLp);
                    row.addView(tvBadge);

                    LinearLayout textCol = new LinearLayout(activity);
                    textCol.setOrientation(LinearLayout.VERTICAL);
                    textCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    tvName = new TextView(activity);
                    tvName.setTextSize(14f);
                    tvName.setSingleLine(true);
                    tvName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    textCol.addView(tvName);

                    tvMeta = new TextView(activity);
                    tvMeta.setTextSize(11f);
                    tvMeta.setTextColor(Color.parseColor("#94A3B8"));
                    textCol.addView(tvMeta);

                    row.addView(textCol);
                }

                Entry e = getItem(position);
                tvName.setText(e.displayName);
                tvMeta.setText(e.meta);
                tvMeta.setVisibility(TextUtils.isEmpty(e.meta) ? View.GONE : View.VISIBLE);

                if (e.isEmptyHint) {
                    tvBadge.setVisibility(View.GONE);
                    tvName.setTextColor(Color.parseColor("#94A3B8"));
                } else {
                    tvBadge.setVisibility(View.VISIBLE);
                    tvBadge.setText(e.badge);
                    GradientDrawable bg = new GradientDrawable();
                    bg.setCornerRadius(6f * d);
                    if (e.isParent) {
                        bg.setColor(Color.parseColor("#334155"));
                        tvBadge.setTextColor(Color.parseColor("#E2E8F0"));
                        tvName.setTextColor(Color.parseColor("#E2E8F0"));
                    } else if (e.file != null && e.file.isDirectory()) {
                        bg.setColor(Color.parseColor("#2A2212"));
                        bg.setStroke(dp(1, d), Color.parseColor("#F59E0B"));
                        tvBadge.setTextColor(Color.parseColor("#FBBF24"));
                        tvName.setTextColor(Color.WHITE);
                    } else if (e.file != null && e.file.getName().toLowerCase(Locale.US).endsWith(".json")) {
                        bg.setColor(Color.parseColor("#112A2A"));
                        bg.setStroke(dp(1, d), Color.parseColor("#2DD4BF"));
                        tvBadge.setTextColor(Color.parseColor("#2DD4BF"));
                        tvName.setTextColor(Color.WHITE);
                    } else {
                        bg.setColor(Color.parseColor("#1E293B"));
                        tvBadge.setTextColor(Color.parseColor("#94A3B8"));
                        tvName.setTextColor(Color.parseColor("#CBD5E1"));
                    }
                    tvBadge.setBackground(bg);
                }
                return row;
            }
        };
        listView.setAdapter(adapter);

        final Runnable refreshList = () -> {
            File dir = currentDirRef[0];
            tvPath.setText(dir.getAbsolutePath());
            entries.clear();

            File parent = dir.getParentFile();
            if (parent != null && parent.canRead()) {
                entries.add(new Entry(parent, ".. (Parent Folder)", "UP", parent.getAbsolutePath(), true, false));
            }

            File[] children = dir.listFiles();
            if (children == null) {
                entries.add(new Entry(null, "Cannot read this folder (permission or scoped storage)", "", "", false, true));
                adapter.notifyDataSetChanged();
                return;
            }

            List<File> dirs = new ArrayList<>();
            List<File> files = new ArrayList<>();
            for (File f : children) {
                String name = f.getName();
                if (name.startsWith(".")) {
                    continue;
                }
                if (f.isDirectory()) {
                    dirs.add(f);
                } else {
                    if (!jsonOnlyRef[0] || name.toLowerCase(Locale.US).endsWith(".json")) {
                        files.add(f);
                    }
                }
            }
            Collections.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            Collections.sort(files, (a, b) -> {
                boolean aj = a.getName().toLowerCase(Locale.US).endsWith(".json");
                boolean bj = b.getName().toLowerCase(Locale.US).endsWith(".json");
                if (aj != bj) {
                    return aj ? -1 : 1;
                }
                return a.getName().compareToIgnoreCase(b.getName());
            });

            for (File f : dirs) {
                entries.add(new Entry(f, f.getName(), "DIR", "Folder", false, false));
            }
            for (File f : files) {
                String badge = f.getName().toLowerCase(Locale.US).endsWith(".json") ? "JSON" : "FILE";
                entries.add(new Entry(f, f.getName(), badge, formatSize(f.length()), false, false));
            }
            if (dirs.isEmpty() && files.isEmpty()) {
                entries.add(new Entry(
                        null,
                        jsonOnlyRef[0] ? "No .json files here — tap \"All files\" or pick another folder" : "Folder is empty",
                        "",
                        "",
                        false,
                        true
                ));
            }
            adapter.notifyDataSetChanged();
        };

        // Add shortcut chips
        addShortcutChip(activity, chipRow, "Download", d, v -> {
            if (downloadsDir != null && downloadsDir.exists()) {
                currentDirRef[0] = downloadsDir;
                refreshList.run();
            } else {
                Toast.makeText(activity, "Download folder unavailable", Toast.LENGTH_SHORT).show();
            }
        });
        addShortcutChip(activity, chipRow, "Storage", d, v -> {
            if (sdcardDir != null && sdcardDir.exists()) {
                currentDirRef[0] = sdcardDir;
                refreshList.run();
            }
        });
        final File finalAppDir = appDir;
        addShortcutChip(activity, chipRow, "App Files", d, v -> {
            if (finalAppDir != null && finalAppDir.exists()) {
                currentDirRef[0] = finalAppDir;
                refreshList.run();
            }
        });
        Button btnFilterChip = addShortcutChip(activity, chipRow, jsonOnlyRef[0] ? "Filter: .json" : "Filter: All", d, null);
        btnFilterChip.setOnClickListener(v -> {
            jsonOnlyRef[0] = !jsonOnlyRef[0];
            btnFilterChip.setText(jsonOnlyRef[0] ? "Filter: .json" : "Filter: All");
            refreshList.run();
        });

        refreshList.run();

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(exportMode ? "Export JSON — Choose Folder" : "Import JSON — Choose File")
                .setView(root)
                .setNegativeButton("Cancel", null);

        if (exportMode) {
            builder.setPositiveButton("Save Here", null);
        }
        if (systemPickerFallback != null) {
            builder.setNeutralButton("System Picker", (dlg, which) -> systemPickerFallback.run());
        }

        AlertDialog dialog = builder.create();
        listView.setOnItemClickListener((parentView, itemView, pos, id) -> {
            Entry e = entries.get(pos);
            if (e.isEmptyHint || e.file == null) {
                return;
            }
            if (e.file.isDirectory()) {
                currentDirRef[0] = e.file;
                refreshList.run();
                listView.setSelection(0);
            } else if (exportMode) {
                if (etFileName != null) {
                    etFileName.setText(e.file.getName());
                }
            } else {
                dialog.dismiss();
                if (callback != null) {
                    callback.onFileChosen(e.file);
                }
            }
        });

        dialog.show();

        if (exportMode) {
            Button saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (saveBtn != null) {
                saveBtn.setOnClickListener(v -> {
                    String name = etFileName != null ? etFileName.getText().toString().trim() : "";
                    if (name.isEmpty()) {
                        Toast.makeText(activity, "Enter a file name", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (!name.toLowerCase(Locale.US).endsWith(".json")) {
                        name = name + ".json";
                    }
                    File outFile = new File(currentDirRef[0], name);
                    dialog.dismiss();
                    if (callback != null) {
                        callback.onFileChosen(outFile);
                    }
                });
            }
        }
    }

    private static File chooseInitialDir(File downloadsDir, File sdcardDir, File appDir) {
        for (File candidate : Arrays.asList(downloadsDir, sdcardDir, appDir)) {
            if (candidate != null && candidate.exists() && candidate.isDirectory() && candidate.canRead()) {
                return candidate;
            }
        }
        return appDir;
    }

    private static Button addShortcutChip(Activity activity, LinearLayout row, String label, float d, View.OnClickListener click) {
        Button btn = new Button(activity);
        btn.setAllCaps(false);
        btn.setText(label);
        btn.setTextSize(12f);
        btn.setTextColor(Color.parseColor("#E2E8F0"));
        btn.setPadding(dp(10, d), dp(4, d), dp(10, d), dp(4, d));
        btn.setMinHeight(0);
        btn.setMinimumHeight(dp(32, d));
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1E293B"));
        bg.setCornerRadius(14f * d);
        bg.setStroke(dp(1, d), Color.parseColor("#334155"));
        btn.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.setMarginEnd(dp(6, d));
        btn.setLayoutParams(lp);
        if (click != null) {
            btn.setOnClickListener(click);
        }
        row.addView(btn);
        return btn;
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    private static int dp(int val, float d) {
        return Math.round(val * d);
    }
}
