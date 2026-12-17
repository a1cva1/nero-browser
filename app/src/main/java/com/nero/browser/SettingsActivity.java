package com.nero.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Settings panel. Every change is written to SharedPreferences at once. */
public class SettingsActivity extends Activity {

    private SharedPreferences prefs;
    private EditText homepageField;
    private TextView filterStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Store.prefs(this);
        // Ad blocker defaults OFF; one-time migration for old installs.
        Store.adBlockEnabled(prefs);
        AdBlock.init(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("Settings");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(17, 17, 17));
        title.setPadding(dp(20), dp(18), dp(20), dp(6));
        root.addView(title);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(8), dp(20), dp(28));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        section(body, "GENERAL");

        label(body, "Search engine");
        Spinner engine = spinner(Store.SEARCH_ENGINES,
                prefs.getInt(Store.KEY_SEARCH_ENGINE, 0));
        engine.setOnItemSelectedListener(new SimpleItemSelected(position ->
                prefs.edit().putInt(Store.KEY_SEARCH_ENGINE, position).apply()));
        body.addView(engine);

        label(body, "Homepage (leave empty for the built-in home page)");
        homepageField = new EditText(this);
        homepageField.setHint("about:home");
        homepageField.setSingleLine(true);
        homepageField.setText(prefs.getString(Store.KEY_HOMEPAGE, ""));
        body.addView(homepageField);

        label(body, "User agent");
        String currentUa = prefs.getString(Store.KEY_USER_AGENT, Store.UA_MOBILE);
        int uaIndex = 0;
        for (int i = 0; i < Store.UA_PRESETS.length; i++) {
            if (Store.UA_PRESETS[i].equals(currentUa)) uaIndex = i;
        }
        Spinner ua = spinner(Store.UA_PRESETS, uaIndex);
        ua.setOnItemSelectedListener(new SimpleItemSelected(position -> {
            String preset = Store.UA_PRESETS[position];
            prefs.edit().putString(Store.KEY_USER_AGENT, preset).apply();
            if (Store.UA_CUSTOM.equals(preset)) askCustomUa();
        }));
        body.addView(ua);

        section(body, "PRIVACY AND CONTENT");
        body.addView(toggleRow("Ad blocker", Store.KEY_AD_BLOCK, false));
        body.addView(toggleRow("Desktop site by default", Store.KEY_DESKTOP_DEFAULT, false));
        body.addView(toggleRow("JavaScript", Store.KEY_JAVASCRIPT, true));
        body.addView(toggleRow("Load images", Store.KEY_LOAD_IMAGES, true));
        body.addView(toggleRow("Night mode", Store.KEY_NIGHT_MODE, false));
        body.addView(toggleRow("Third-party cookies", Store.KEY_THIRD_PARTY_COOKIES, false));
        body.addView(toggleRow("Clear browsing data on exit", Store.KEY_CLEAR_ON_EXIT, false));

        label(body, "Text size");
        final TextView sizeLabel = new TextView(this);
        int textSize = prefs.getInt(Store.KEY_TEXT_SIZE, 100);
        sizeLabel.setText(textSize + "%");
        sizeLabel.setTextColor(Color.DKGRAY);
        body.addView(sizeLabel);
        SeekBar seek = new SeekBar(this);
        seek.setMax(150);
        seek.setProgress(textSize - 50);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int value = progress + 50;
                sizeLabel.setText(value + "%");
                prefs.edit().putInt(Store.KEY_TEXT_SIZE, value).apply();
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        body.addView(seek);

        section(body, "AD BLOCK FILTERS");
        filterStatus = new TextView(this);
        filterStatus.setText("Active rules: " + AdBlock.ruleCount());
        filterStatus.setTextColor(Color.DKGRAY);
        body.addView(filterStatus);
        Button update = new Button(this);
        update.setText("Update filter list");
        update.setOnClickListener(v -> {
            update.setEnabled(false);
            filterStatus.setText("Downloading EasyList...");
            AdBlock.updateFilterList(this, (success, rules, error) ->
                    runOnUiThread(() -> {
                        update.setEnabled(true);
                        if (success) {
                            filterStatus.setText("Updated. Downloaded rules: " + rules
                                    + ". Active rules: " + AdBlock.ruleCount());
                        } else {
                            filterStatus.setText("Update failed"
                                    + (error == null ? "" : ": " + error));
                        }
                    }));
        });
        body.addView(update);

        TextView about = new TextView(this);
        about.setText("NERO Browser 1.0\nNo account, no sync, no tracking.");
        about.setTextColor(Color.GRAY);
        about.setPadding(0, dp(28), 0, 0);
        body.addView(about);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (homepageField != null) {
            prefs.edit().putString(Store.KEY_HOMEPAGE,
                    homepageField.getText().toString().trim()).apply();
        }
    }

    private void askCustomUa() {
        EditText input = new EditText(this);
        input.setHint("Custom user agent");
        input.setText(prefs.getString(Store.KEY_CUSTOM_UA, ""));
        new AlertDialog.Builder(this)
                .setTitle("Custom user agent")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    prefs.edit().putString(Store.KEY_CUSTOM_UA,
                            input.getText().toString().trim()).apply();
                    Toast.makeText(this, "User agent saved", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        return spinner;
    }

    private View toggleRow(String text, String key, boolean defaultValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(15);
        label.setTextColor(Color.rgb(17, 17, 17));
        row.addView(label, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Switch toggle = new Switch(this);
        toggle.setChecked(prefs.getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            if (Store.KEY_AD_BLOCK.equals(key)) {
                // The user's own choice; never auto-changed again.
                Store.setAdBlock(prefs, checked);
            } else {
                prefs.edit().putBoolean(key, checked).apply();
            }
        });
        row.addView(toggle);
        return row;
    }

    private void section(LinearLayout parent, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(11);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setTextColor(Color.GRAY);
        view.setPadding(0, dp(22), 0, dp(4));
        parent.addView(view);
    }

    private void label(LinearLayout parent, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(14);
        view.setTextColor(Color.rgb(17, 17, 17));
        view.setPadding(0, dp(14), 0, dp(2));
        parent.addView(view);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private interface PositionAction {
        void run(int position);
    }

    private static final class SimpleItemSelected
            implements android.widget.AdapterView.OnItemSelectedListener {
        private final PositionAction action;
        private boolean first = true;

        SimpleItemSelected(PositionAction action) {
            this.action = action;
        }

        @Override
        public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                   int position, long id) {
            if (first) {
                first = false;
                return;
            }
            action.run(position);
        }

        @Override
        public void onNothingSelected(android.widget.AdapterView<?> parent) {
        }
    }
}
