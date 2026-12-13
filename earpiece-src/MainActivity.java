package com.saif.earpiece;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.media.projection.MediaProjectionManager;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

public final class MainActivity extends Activity {

    private TextView status;
    private Button btnMain;
    private Button btnAlt;
    private Button btnMic;
    private TextView volLabel;
    private SeekBar vol;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            ui();
            handler.postDelayed(ticker, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            requestPermissions(new String[]{"android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS"}, 1);
        } catch (Throwable t) {
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(17);
        root.setPadding(48, 48, 48, 48);

        TextView ver = new TextView(this);
        ver.setTextSize(13f);
        ver.setGravity(17);
        ver.setTextColor(Color.GRAY);
        ver.setText("الإصدار 1.8");

        status = new TextView(this);
        status.setTextSize(18f);
        status.setGravity(17);
        status.setPadding(0, 12, 0, 12);
        status.setText("الصوت مش شغال في السماعة دلوقتي");

        btnMain = new Button(this);
        btnMain.setText("شغّل الصوت في السماعة");
        btnMain.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleCapture();
            }
        });

        btnAlt = new Button(this);
        btnAlt.setText("طريقة 1: سماعة المكالمات (من غير إذن)");
        btnAlt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleAlt();
            }
        });

        btnMic = new Button(this);
        btnMic.setText("سيب الميكروفون دقيقتين");
        btnMic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (RouteService.running) {
                        startForegroundService(new Intent(MainActivity.this, RouteService.class)
                                .setAction(RouteService.ACTION_PAUSE)
                                .putExtra(RouteService.EXTRA_PAUSE_MS, 120000L));
                    }
                } catch (Throwable t) {
                }
                ui();
            }
        });

        volLabel = new TextView(this);
        volLabel.setTextSize(17f);
        volLabel.setGravity(17);
        volLabel.setPadding(0, 28, 0, 0);

        vol = new SeekBar(this);
        vol.setMax(200);
        int g = RouteService.DEFAULT_GAIN;
        try {
            g = getSharedPreferences(RouteService.PREFS, 0).getInt(RouteService.KEY_GAIN, RouteService.DEFAULT_GAIN);
        } catch (Throwable t) {
        }
        vol.setProgress(Math.max(0, Math.min(200, g - 100)));
        volLabel.setText("قوة الصوت: " + g + "%");
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                volLabel.setText("قوة الصوت: " + ((Math.round(p / 10f) * 10) + 100) + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                try {
                    getSharedPreferences(RouteService.PREFS, 0).edit()
                            .putInt(RouteService.KEY_GAIN, (Math.round(s.getProgress() / 10f) * 10) + 100).apply();
                } catch (Throwable t) {
                }
            }
        });

        TextView hint1 = new TextView(this);
        hint1.setTextSize(13f);
        hint1.setGravity(17);
        hint1.setText("الزرار الأول بياخد صوت التطبيقات التانية ويكبّره ويشغله في سماعة المكالمات (هيطلب إذن تسجيل الشاشة كل مرة).");

        TextView hint2 = new TextView(this);
        hint2.setTextSize(13f);
        hint2.setGravity(17);
        hint2.setPadding(0, 16, 0, 0);
        hint2.setTextColor(Color.DKGRAY);
        hint2.setText("في 1.8 التطبيق بيقف على جنب تمامًا لو في مكالمة أو جلسة صوت شغالة (زي جيميناي صوت) وبيرجّع وضع الصوت زي ما كان. وفي 1.6 التطبيق مبقاش يخلّي الموبايل في وضع مكالمة على طول: بيبقى في وضع مكالمة بس وقت ما في صوت شغال. يعني واتساب يقدر يسجّل عادي وقت ما مفيش صوت شغال. ولو حصل العكس، اضغط «سيب الميكروفون دقيقتين».");

        root.addView(ver);
        root.addView(status);
        root.addView(btnMain);
        root.addView(btnAlt);
        root.addView(btnMic);
        root.addView(volLabel);
        root.addView(vol);
        root.addView(hint1);
        root.addView(hint2);

        ScrollView sc = new ScrollView(this);
        sc.addView(root);
        setContentView(sc);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
    }

    private void toggleCapture() {
        if (RouteService.running) {
            stopService(new Intent(this, RouteService.class));
            ui();
            return;
        }
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            if (mpm != null) {
                startActivityForResult(mpm.createScreenCaptureIntent(), 7);
            }
        } catch (Throwable t) {
        }
    }

    private void toggleAlt() {
        if (RouteService.running) {
            stopService(new Intent(this, RouteService.class));
        } else {
            startForegroundService(new Intent(this, RouteService.class));
        }
        btnMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                ui();
            }
        }, 300L);
        ui();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == 7 && res == RESULT_OK && data != null) {
            startForegroundService(new Intent(this, RouteService.class)
                    .putExtra("code", res)
                    .putExtra("data", data));
            btnMain.postDelayed(new Runnable() {
                @Override
                public void run() {
                    ui();
                }
            }, 300L);
        }
    }

    private void ui() {
        boolean on = RouteService.running;
        int s = RouteService.state;
        if (!on) {
            status.setText("الصوت مش شغال في السماعة دلوقتي");
        } else if (s == 1) {
            status.setText("شغّال: الصوت في سماعة المكالمات");
        } else if (s == 4) {
            status.setText("مكالمة أو جلسة صوت شغالة — التطبيق واقف على جنب");
        } else if (s == 3) {
            status.setText("شغّال — الميكروفون سايب دلوقتي");
        } else {
            status.setText("شغّال — مستني صوت، والميكروفون سايب");
        }
        btnMain.setText(on ? "وقّف" : "شغّل الصوت في السماعة");
        btnAlt.setText(on ? "وقّف" : "طريقة 1: سماعة المكالمات (من غير إذن)");
    }
}
