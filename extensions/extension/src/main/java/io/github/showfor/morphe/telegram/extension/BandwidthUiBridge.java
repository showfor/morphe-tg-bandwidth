package io.github.showfor.morphe.telegram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public final class BandwidthUiBridge {
    private static final String TAG_SETTINGS_FAB = "morphe_bw_settings_fab";
    private static final String TAG_PLAYER_HUD = "morphe_bw_player_hud";
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    private BandwidthUiBridge() {}

    /**
     * Additive, collision-free entry injected onto DataSettingsActivity's root FrameLayout.
     */
    public static void attachDataSettingsEntry(View fragmentView) {
        if (!(fragmentView instanceof FrameLayout)) return;
        final Context context = fragmentView.getContext();
        if (context == null) return;
        BandwidthController.init(context);
        FrameLayout root = (FrameLayout) fragmentView;
        if (root.findViewWithTag(TAG_SETTINGS_FAB) != null) return;

        final TextView fab = new TextView(context);
        fab.setTag(TAG_SETTINGS_FAB);
        fab.setTextColor(Color.WHITE);
        fab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        fab.setTypeface(Typeface.DEFAULT_BOLD);
        int padH = dp(context, 16);
        int padV = dp(context, 11);
        fab.setPadding(padH, padV, padH, padV);
        fab.setElevation(dp(context, 6));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE1E88E5);
        bg.setCornerRadius(dp(context, 24));
        bg.setStroke(dp(context, 1), 0x55FFFFFF);
        fab.setBackground(bg);

        refreshFabText(fab);

        fab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog(context, new Runnable() {
                    @Override
                    public void run() {
                        refreshFabText(fab);
                    }
                });
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.rightMargin = dp(context, 16);
        lp.bottomMargin = dp(context, 24);
        root.addView(fab, lp);
    }

    private static void refreshFabText(TextView fab) {
        if (!BandwidthPrefs.isMasterEnabled()) {
            fab.setText("⚡ 网速与省流 · 已关闭");
            return;
        }
        String cellStr = BandwidthPrefs.getCellMode() == BandwidthPrefs.MODE_SAVER
                ? BandwidthPrefs.getCellSpeedKbps() + "K/" + BandwidthPrefs.getCellBufferSec() + "s"
                : BandwidthPrefs.modeLabel(BandwidthPrefs.getCellMode());
        String wifiStr = BandwidthPrefs.getWifiMode() == BandwidthPrefs.MODE_SAVER
                ? BandwidthPrefs.getWifiSpeedKbps() + "K"
                : BandwidthPrefs.modeLabel(BandwidthPrefs.getWifiMode());
        fab.setText("⚡ 控速 · 蜂窝:" + cellStr + " | Wi-Fi:" + wifiStr);
    }

    /**
     * Hooked from PhotoViewer's player state update method.
     * Tracks playback play/pause state AND attaches a live speed/buffer HUD pill.
     */
    public static void onVideoPlayerState(final View playerView, final boolean playWhenReady, final int playbackState) {
        // ExoPlayer states: 1=IDLE, 2=BUFFERING, 3=READY, 4=ENDED
        boolean activePlaying = playWhenReady && playbackState != 1 && playbackState != 4;
        BandwidthController.setPlaybackPlaying(activePlaying);

        if (playerView == null) return;
        final Context ctx = playerView.getContext();
        if (ctx != null) {
            BandwidthController.init(ctx);
        }

        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    updateOrAttachHud(playerView, playbackState);
                } catch (Throwable t) {
                    Log.w(BandwidthController.TAG, "HUD update failed: " + t.getMessage());
                }
            }
        });
    }

    private static void updateOrAttachHud(View playerView, int playbackState) {
        FrameLayout container = findSuitableFrameLayout(playerView);
        if (container == null) return;

        TextView existing = (TextView) container.findViewWithTag(TAG_PLAYER_HUD);
        boolean shouldShow = BandwidthPrefs.isMasterEnabled()
                && BandwidthPrefs.isShowHud()
                && playbackState != 1;

        if (!shouldShow) {
            if (existing != null) {
                existing.setVisibility(View.GONE);
            }
            return;
        }

        final Context ctx = container.getContext();
        final TextView hud;
        if (existing == null) {
            hud = new TextView(ctx);
            hud.setTag(TAG_PLAYER_HUD);
            hud.setTextColor(Color.WHITE);
            hud.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            hud.setTypeface(Typeface.DEFAULT_BOLD);
            int padH = dp(ctx, 11);
            int padV = dp(ctx, 5);
            hud.setPadding(padH, padV, padH, padV);
            hud.setElevation(dp(ctx, 8));

            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0xB8141920);
            pill.setCornerRadius(dp(ctx, 16));
            pill.setStroke(dp(ctx, 1), 0x44FFFFFF);
            hud.setBackground(pill);

            hud.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showQuickHudMenu(ctx, hud);
                }
            });

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(ctx, 48);
            container.addView(hud, lp);

            final Runnable ticker = new Runnable() {
                @Override
                public void run() {
                    if (!hud.isAttachedToWindow()) return;
                    if (hud.getVisibility() == View.VISIBLE) {
                        refreshHudText(hud);
                    }
                    mainHandler.postDelayed(this, 500L);
                }
            };
            hud.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    mainHandler.removeCallbacks(ticker);
                    mainHandler.post(ticker);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    mainHandler.removeCallbacks(ticker);
                    BandwidthController.setPlaybackPlaying(false);
                }
            });
            mainHandler.post(ticker);
        } else {
            hud = existing;
        }

        hud.setVisibility(View.VISIBLE);
        refreshHudText(hud);
    }

    private static void refreshHudText(TextView hud) {
        String speed = TrafficMeter.formatSpeed(TrafficMeter.getCurrentSpeedBps());
        String buf = String.format(Locale.US, "%.1fs", TrafficMeter.getBufferedSeconds());
        String vol = TrafficMeter.formatBytes(TrafficMeter.getActiveVideoBytes());
        if (BandwidthPrefs.isPreloadFrozen()) {
            hud.setText("❄ 已冻结预加载 · " + speed + " · 已下 " + vol);
            return;
        }
        int mode = BandwidthController.getEffectiveMode();
        String icon = mode == BandwidthPrefs.MODE_SAVER ? "🍃" : (mode == BandwidthPrefs.MODE_BOOST ? "🚀" : "⚖");
        String tag = mode == BandwidthPrefs.MODE_SAVER
                ? ("省流" + BandwidthController.getActiveSpeedLimitKbps() + "K")
                : BandwidthPrefs.modeLabel(mode);
        hud.setText(icon + " " + tag + " · " + speed + " · 缓冲 " + buf + " (" + vol + ")");
    }

    private static void showQuickHudMenu(final Context context, final TextView hud) {
        final boolean frozen = BandwidthPrefs.isPreloadFrozen();
        String[] items = new String[] {
                "🍃 本视频省流限速 (" + BandwidthController.getActiveSpeedLimitKbps() + " KB/s · " + BandwidthController.getActiveMaxBufferSec() + "s 缓冲)",
                frozen ? "▶ 恢复视频预加载" : "❄ 立即冻结预加载 (停止下载新分片)",
                "⚖ 本视频官方原速",
                "🚀 本视频临时高速拉满",
                "🔄 恢复按网络自动策略 (" + NetworkWatcher.networkLabel() + ")",
                "⚙ 打开完整网速与省流设置中心"
        };

        new AlertDialog.Builder(context)
                .setTitle("⚡ 实时网速与预加载控制")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (which) {
                            case 0:
                                BandwidthPrefs.setPreloadFrozen(false);
                                BandwidthPrefs.setSessionOverrideMode(BandwidthPrefs.MODE_SAVER);
                                BandwidthController.wakeAllDeferredOperations();
                                break;
                            case 1:
                                BandwidthPrefs.setPreloadFrozen(!frozen);
                                if (frozen) BandwidthController.wakeAllDeferredOperations();
                                break;
                            case 2:
                                BandwidthPrefs.setPreloadFrozen(false);
                                BandwidthPrefs.setSessionOverrideMode(BandwidthPrefs.MODE_DEFAULT);
                                BandwidthController.wakeAllDeferredOperations();
                                break;
                            case 3:
                                BandwidthPrefs.setPreloadFrozen(false);
                                BandwidthPrefs.setSessionOverrideMode(BandwidthPrefs.MODE_BOOST);
                                BandwidthController.wakeAllDeferredOperations();
                                break;
                            case 4:
                                BandwidthPrefs.clearSessionOverrides();
                                BandwidthController.wakeAllDeferredOperations();
                                break;
                            case 5:
                                showSettingsDialog(context, new Runnable() {
                                    @Override
                                    public void run() {
                                        refreshHudText(hud);
                                    }
                                });
                                return;
                        }
                        refreshHudText(hud);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    public static void showSettingsDialog(final Context context, final Runnable onSaved) {
        BandwidthController.init(context);

        ScrollView scroll = new ScrollView(context);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 18);
        box.setPadding(pad, dp(context, 12), pad, dp(context, 12));
        scroll.addView(box);

        // Live stats banner
        final TextView statsTv = new TextView(context);
        statsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statsTv.setTextColor(0xFF1565C0);
        statsTv.setPadding(0, 0, 0, dp(context, 10));
        statsTv.setText("当前网络：" + NetworkWatcher.networkLabel()
                + " ｜ 生效模式：" + BandwidthPrefs.modeLabel(BandwidthController.getEffectiveMode())
                + "\n实时速率：" + TrafficMeter.formatSpeed(TrafficMeter.getCurrentSpeedBps())
                + " ｜ 本次会话已下载：" + TrafficMeter.formatBytes(TrafficMeter.getSessionTotalBytes()));
        box.addView(statsTv);

        final Switch swMaster = addSwitch(context, box, "启用网速与省流控制引擎", BandwidthPrefs.isMasterEnabled());
        final Switch swAllFiles = addSwitch(context, box, "同时控制普通文件/图片下载（关=仅视频流）", BandwidthPrefs.isApplyToAllFiles());
        final Switch swPause = addSwitch(context, box, "暂停或划走视频时立即停止后台拉片", BandwidthPrefs.isStopOnPause());
        final Switch swHud = addSwitch(context, box, "视频播放器显示实时网速/缓冲胶囊", BandwidthPrefs.isShowHud());

        final EditText etPreloadMb = addNumberField(context, box, "省流模式下最多超前预下载体积 (MB，默认 3)", BandwidthPrefs.getMaxPreloadAheadMb());

        // Cellular section
        addSectionHeader(context, box, "📶 蜂窝流量 (4G / 5G) 规则");
        final RadioGroup rgCell = addModeRadioGroup(context, box, BandwidthPrefs.getCellMode());
        final EditText etCellSpeed = addNumberField(context, box, "蜂窝限速上限 (KB/s，如 256 / 512 / 1024)", BandwidthPrefs.getCellSpeedKbps());
        final EditText etCellBuf = addNumberField(context, box, "蜂窝视频最大预缓冲时长 (秒，0=不限)", BandwidthPrefs.getCellBufferSec());

        // Wi-Fi section
        addSectionHeader(context, box, "📡 Wi-Fi 网络规则");
        final RadioGroup rgWifi = addModeRadioGroup(context, box, BandwidthPrefs.getWifiMode());
        final EditText etWifiSpeed = addNumberField(context, box, "Wi-Fi 省流限速上限 (KB/s，仅 Wi-Fi 选省流时生效)", BandwidthPrefs.getWifiSpeedKbps());
        final EditText etWifiBuf = addNumberField(context, box, "Wi-Fi 视频最大预缓冲时长 (秒，0=不限)", BandwidthPrefs.getWifiBufferSec());

        // Quick preset bar for cellular
        addSectionHeader(context, box, "⚡ 快捷预设（一键填充蜂窝参数）");
        LinearLayout presets = new LinearLayout(context);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        addPresetBtn(context, presets, "极限256K/8s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                etCellSpeed.setText("256");
                etCellBuf.setText("8");
                etPreloadMb.setText("2");
            }
        });
        addPresetBtn(context, presets, "推荐512K/10s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                etCellSpeed.setText("512");
                etCellBuf.setText("10");
                etPreloadMb.setText("3");
            }
        });
        addPresetBtn(context, presets, "均衡1M/15s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                etCellSpeed.setText("1024");
                etCellBuf.setText("15");
                etPreloadMb.setText("5");
            }
        });
        box.addView(presets);

        new AlertDialog.Builder(context)
                .setTitle("⚡ 网速与省流控制中心")
                .setView(scroll)
                .setPositiveButton("保存并立即生效", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int cMode = Math.max(0, rgCell.getCheckedRadioButtonId() - 100);
                        int wMode = Math.max(0, rgWifi.getCheckedRadioButtonId() - 100);
                        BandwidthPrefs.saveAll(
                                swMaster.isChecked(),
                                swAllFiles.isChecked(),
                                swPause.isChecked(),
                                swHud.isChecked(),
                                parseIntSafe(etPreloadMb, 3),
                                cMode,
                                parseIntSafe(etCellSpeed, 512),
                                parseIntSafe(etCellBuf, 10),
                                wMode,
                                parseIntSafe(etWifiSpeed, 2048),
                                parseIntSafe(etWifiBuf, 20)
                        );
                        BandwidthPrefs.clearSessionOverrides();
                        BandwidthController.wakeAllDeferredOperations();
                        Toast.makeText(context, "网速控制配置已生效", Toast.LENGTH_SHORT).show();
                        if (onSaved != null) onSaved.run();
                    }
                })
                .setNeutralButton("清零统计", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        TrafficMeter.resetSessionStats();
                        Toast.makeText(context, "已重置会话流量统计", Toast.LENGTH_SHORT).show();
                        if (onSaved != null) onSaved.run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static Switch addSwitch(Context ctx, LinearLayout parent, String label, boolean checked) {
        Switch sw = new Switch(ctx);
        sw.setText(label);
        sw.setChecked(checked);
        sw.setPadding(0, dp(ctx, 6), 0, dp(ctx, 6));
        parent.addView(sw);
        return sw;
    }

    private static void addSectionHeader(Context ctx, LinearLayout parent, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setPadding(0, dp(ctx, 14), 0, dp(ctx, 4));
        parent.addView(tv);
    }

    private static RadioGroup addModeRadioGroup(Context ctx, LinearLayout parent, int selectedMode) {
        RadioGroup rg = new RadioGroup(ctx);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        String[] labels = new String[] {"省流限速", "官方默认", "高速并发"};
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(ctx);
            rb.setId(100 + i);
            rb.setText(labels[i]);
            rb.setPadding(0, 0, dp(ctx, 10), 0);
            rg.addView(rb);
        }
        rg.check(100 + selectedMode);
        parent.addView(rg);
        return rg;
    }

    private static EditText addNumberField(Context ctx, LinearLayout parent, String label, int value) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(0, dp(ctx, 6), 0, 0);
        parent.addView(tv);

        EditText et = new EditText(ctx);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(value));
        parent.addView(et);
        return et;
    }

    private static void addPresetBtn(Context ctx, LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(ctx, 4);
        b.setOnClickListener(l);
        parent.addView(b, lp);
    }

    private static int parseIntSafe(EditText et, int fallback) {
        try {
            return Integer.parseInt(et.getText().toString().trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static FrameLayout findSuitableFrameLayout(View view) {
        if (view instanceof FrameLayout && view.getWidth() > 200 && view.getHeight() > 200) {
            // Prefer the nearest spacious FrameLayout parent so HUD sits above video surface
            ViewParent p = view.getParent();
            if (p instanceof FrameLayout) {
                return (FrameLayout) p;
            }
            return (FrameLayout) view;
        }
        ViewParent cur = view.getParent();
        FrameLayout best = null;
        int depth = 0;
        while (cur != null && depth < 6) {
            if (cur instanceof FrameLayout) {
                best = (FrameLayout) cur;
                break;
            }
            cur = cur.getParent();
            depth++;
        }
        return best;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }
}
