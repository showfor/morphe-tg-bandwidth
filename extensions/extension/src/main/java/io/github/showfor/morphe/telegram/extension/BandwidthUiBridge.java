package io.github.showfor.morphe.telegram.extension;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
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
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public final class BandwidthUiBridge {
    private static final String TAG_SETTINGS_FAB = "morphe_bw_settings_fab";
    private static final String TAG_PLAYER_HUD = "morphe_bw_player_hud";
    private static final long HUD_AUTO_FADE_MS = 4000L;

    private static final int[] SPEED_STEPS_KBPS = new int[] {
            128, 192, 256, 384, 512, 768, 1024, 1536, 2048, 3072, 4096
    };
    private static final int[] BUFFER_STEPS_SEC = new int[] {
            5, 8, 10, 12, 15, 20, 30, 45, 60, 0 // 0 = unlimited
    };
    private static final int[] BURST_STEPS_SEC = new int[] {
            0, 3, 5, 6, 8, 10
    };

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private static volatile long lastHudRevealMs = 0L;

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
                ? (formatCompactKbps(BandwidthPrefs.getCellSpeedKbps()) + "/" + BandwidthPrefs.getCellBufferSec() + "s")
                : BandwidthPrefs.modeLabel(BandwidthPrefs.getCellMode());
        String wifiStr = BandwidthPrefs.getWifiMode() == BandwidthPrefs.MODE_SAVER
                ? formatCompactKbps(BandwidthPrefs.getWifiSpeedKbps())
                : BandwidthPrefs.modeLabel(BandwidthPrefs.getWifiMode());
        fab.setText("⚡ 控速 · 蜂窝:" + cellStr + " | Wi-Fi:" + wifiStr);
    }

    /**
     * Hooked from PhotoViewer's player state update method.
     * Tracks playback play/pause state AND attaches a draggable, auto-fade live speed/buffer HUD pill.
     */
    public static void onVideoPlayerState(final View playerView, final boolean playWhenReady, final int playbackState) {
        // ExoPlayer states: 1=IDLE, 2=BUFFERING, 3=READY, 4=ENDED
        boolean activePlaying = playWhenReady && playbackState != 1 && playbackState != 4;
        BandwidthController.setPlaybackPlaying(activePlaying);
        if (playbackState == 1 || playbackState == 4) {
            TrafficMeter.clearBufferOnly();
        }
        lastHudRevealMs = android.os.SystemClock.elapsedRealtime();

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
        final FrameLayout container = findSuitableFrameLayout(playerView);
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
            int padV = dp(ctx, 6);
            hud.setPadding(padH, padV, padH, padV);
            hud.setElevation(dp(ctx, 10));

            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0xC2141920);
            pill.setCornerRadius(dp(ctx, 16));
            pill.setStroke(dp(ctx, 1), 0x4DFFFFFF);
            hud.setBackground(pill);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(ctx, 50);
            container.addView(hud, lp);

            // Restore persisted dragged position if user moved it previously
            hud.post(new Runnable() {
                @Override
                public void run() {
                    applySavedHudPosition(hud, container);
                }
            });

            // Draggable + tap-to-open-menu touch handler
            hud.setOnTouchListener(new View.OnTouchListener() {
                private float downRawX, downRawY, startX, startY;
                private boolean dragging = false;
                private final float dragSlop = dp(ctx, 8);

                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    lastHudRevealMs = android.os.SystemClock.elapsedRealtime();
                    v.setAlpha(1f);
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downRawX = event.getRawX();
                            downRawY = event.getRawY();
                            startX = v.getX();
                            startY = v.getY();
                            dragging = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dx = event.getRawX() - downRawX;
                            float dy = event.getRawY() - downRawY;
                            if (!dragging && (Math.abs(dx) > dragSlop || Math.abs(dy) > dragSlop)) {
                                dragging = true;
                            }
                            if (dragging) {
                                float maxX = Math.max(0f, container.getWidth() - v.getWidth());
                                float maxY = Math.max(0f, container.getHeight() - v.getHeight());
                                float nx = Math.max(0f, Math.min(maxX, startX + dx));
                                float ny = Math.max(dp(ctx, 28), Math.min(maxY, startY + dy));
                                v.setX(nx);
                                v.setY(ny);
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (dragging) {
                                BandwidthPrefs.saveHudPosition(v.getX(), v.getY());
                            } else {
                                showQuickHudMenu(ctx, hud, container);
                            }
                            return true;
                        default:
                            return false;
                    }
                }
            });

            // Passive touch peek on playerView so tapping screen to show TG controls also reveals auto-faded HUD
            playerView.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                        lastHudRevealMs = android.os.SystemClock.elapsedRealtime();
                        if (hud.isAttachedToWindow() && BandwidthPrefs.isShowHud()) {
                            hud.animate().cancel();
                            hud.setVisibility(View.VISIBLE);
                            hud.animate().alpha(1f).setDuration(150L).start();
                        }
                    }
                    return false; // Never consume Telegram's own video tap/swipe events!
                }
            });

            final Runnable ticker = new Runnable() {
                @Override
                public void run() {
                    if (!hud.isAttachedToWindow()) return;
                    TrafficMeter.sampleKernelStats();
                    refreshHudText(hud);
                    applyAutoFadeVisibility(hud);
                    mainHandler.postDelayed(this, 500L);
                }
            };
            hud.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    lastHudRevealMs = android.os.SystemClock.elapsedRealtime();
                    mainHandler.removeCallbacks(ticker);
                    mainHandler.post(ticker);
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    mainHandler.removeCallbacks(ticker);
                    BandwidthController.setPlaybackPlaying(false);
                    TrafficMeter.clearBufferOnly();
                }
            });
            mainHandler.post(ticker);
        } else {
            hud = existing;
            hud.animate().cancel();
            hud.setAlpha(1f);
            hud.setVisibility(View.VISIBLE);
        }

        refreshHudText(hud);
    }

    private static void applySavedHudPosition(TextView hud, FrameLayout container) {
        float sx = BandwidthPrefs.getHudPosX();
        float sy = BandwidthPrefs.getHudPosY();
        if (sx >= 0f && sy >= 0f && container.getWidth() > 0 && container.getHeight() > 0) {
            float maxX = Math.max(0f, container.getWidth() - hud.getWidth());
            float maxY = Math.max(0f, container.getHeight() - hud.getHeight());
            hud.setX(Math.min(sx, maxX));
            hud.setY(Math.min(sy, maxY));
        }
    }

    private static void applyAutoFadeVisibility(TextView hud) {
        if (!BandwidthPrefs.isShowHud()) {
            hud.setVisibility(View.GONE);
            return;
        }
        int mode = BandwidthPrefs.getHudMode();
        if (mode == BandwidthPrefs.HUD_ALWAYS_ON) {
            if (hud.getVisibility() != View.VISIBLE || hud.getAlpha() < 0.99f) {
                hud.setVisibility(View.VISIBLE);
                hud.setAlpha(1f);
            }
            return;
        }
        // HUD_AUTO_FADE: keep visible while paused, frozen, or within 4s of video open / state change / tap
        boolean keepVisible = !BandwidthController.isPlaybackPlaying()
                || BandwidthPrefs.isPreloadFrozen()
                || (android.os.SystemClock.elapsedRealtime() - lastHudRevealMs) < HUD_AUTO_FADE_MS;
        if (keepVisible) {
            if (hud.getVisibility() != View.VISIBLE || hud.getAlpha() < 0.99f) {
                hud.setVisibility(View.VISIBLE);
                hud.animate().alpha(1f).setDuration(150L).start();
            }
        } else if (hud.getVisibility() == View.VISIBLE && hud.getAlpha() > 0.05f) {
            hud.animate().alpha(0f).setDuration(300L).withEndAction(new Runnable() {
                @Override
                public void run() {
                    if ((android.os.SystemClock.elapsedRealtime() - lastHudRevealMs) >= HUD_AUTO_FADE_MS
                            && BandwidthController.isPlaybackPlaying()
                            && !BandwidthPrefs.isPreloadFrozen()) {
                        hud.setVisibility(View.INVISIBLE);
                    }
                }
            }).start();
        }
    }

    private static void refreshHudText(TextView hud) {
        long speedBps = TrafficMeter.getCurrentSpeedBps();
        String speed = TrafficMeter.formatSpeed(speedBps);
        double bufSec = TrafficMeter.getBufferedSeconds();
        String bufStr = String.format(Locale.US, "%.1fs", bufSec);
        String vol = TrafficMeter.formatBytes(TrafficMeter.getActiveVideoBytes());

        if (BandwidthPrefs.isPreloadFrozen()) {
            hud.setText("❄ 已冻结 · " + speed + " · 已下 " + vol);
            return;
        }

        boolean playing = BandwidthController.isPlaybackPlaying();
        if (TrafficMeter.isLikelyCachedVideo(playing)) {
            hud.setText("📦 已缓存 · 0 流量 · 缓冲 " + bufStr);
            return;
        }

        if (!playing && BandwidthPrefs.isStopOnPause() && speedBps < 8192L) {
            hud.setText("⏸ 已止流 · 0 KB/s · 存量缓冲 " + bufStr);
            return;
        }

        if (BandwidthController.isAnyVideoInStartupBurst()) {
            hud.setText("⚡ 秒开中 · " + speed + " · 缓冲 " + bufStr);
            return;
        }

        int mode = BandwidthController.getEffectiveMode();
        if (mode == BandwidthPrefs.MODE_SAVER) {
            String cap = formatCompactKbps(BandwidthController.getActiveSpeedLimitKbps());
            hud.setText("🍃 " + speed + " (限" + cap + ") · 缓冲 " + bufStr + " · " + vol);
        } else if (mode == BandwidthPrefs.MODE_BOOST) {
            hud.setText("🚀 满速 " + speed + " · 缓冲 " + bufStr + " · " + vol);
        } else {
            hud.setText("⚖ " + speed + " · 缓冲 " + bufStr + " · " + vol);
        }
    }

    private static void showQuickHudMenu(final Context context, final TextView hud, final FrameLayout container) {
        final boolean frozen = BandwidthPrefs.isPreloadFrozen();
        final boolean autoFade = BandwidthPrefs.getHudMode() == BandwidthPrefs.HUD_AUTO_FADE;
        String[] items = new String[] {
                "🍃 本片省流限速（总限 " + formatCompactKbps(BandwidthController.getActiveSpeedLimitKbps()) + " · " + BandwidthController.getActiveMaxBufferSec() + "s 缓冲）",
                frozen ? "▶ 恢复视频预加载" : "❄ 立即冻结预加载（停拉新分片）",
                "⚖ 本片恢复官方原速",
                "🚀 本片临时高速拉满",
                autoFade ? "📌 切换胶囊为：常驻显示" : "👁 切换胶囊为：4秒自动淡出（不挡画面）",
                "📍 重置胶囊回默认居中位置",
                "⚙ 打开完整网速与省流设置中心"
        };

        new AlertDialog.Builder(context)
                .setTitle("⚡ 实时网速与预加载（长按胶囊可拖动）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        lastHudRevealMs = android.os.SystemClock.elapsedRealtime();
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
                                int newHudMode = autoFade ? BandwidthPrefs.HUD_ALWAYS_ON : BandwidthPrefs.HUD_AUTO_FADE;
                                BandwidthPrefs.saveAll(
                                        BandwidthPrefs.isMasterEnabled(),
                                        BandwidthPrefs.isApplyToAllFiles(),
                                        BandwidthPrefs.isStopOnPause(),
                                        BandwidthPrefs.getStartupBurstSec(),
                                        newHudMode,
                                        BandwidthPrefs.getMaxPreloadAheadMb(),
                                        BandwidthPrefs.getCellMode(),
                                        BandwidthPrefs.getCellSpeedKbps(),
                                        BandwidthPrefs.getCellBufferSec(),
                                        BandwidthPrefs.getWifiMode(),
                                        BandwidthPrefs.getWifiSpeedKbps(),
                                        BandwidthPrefs.getWifiBufferSec()
                                );
                                break;
                            case 5:
                                BandwidthPrefs.resetHudPosition();
                                hud.setTranslationX(0f);
                                hud.setTranslationY(0f);
                                hud.requestLayout();
                                break;
                            case 6:
                                showSettingsDialog(context, new Runnable() {
                                    @Override
                                    public void run() {
                                        refreshHudText(hud);
                                        applyAutoFadeVisibility(hud);
                                    }
                                });
                                return;
                        }
                        refreshHudText(hud);
                        applyAutoFadeVisibility(hud);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    public static void showSettingsDialog(final Context context, final Runnable onSaved) {
        BandwidthController.init(context);
        final boolean dark = isDarkTheme(context);
        final int bgColor = dark ? 0xFF14181F : 0xFFF7F9FC;
        final int cardColor = dark ? 0xFF1E242E : 0xFFFFFFFF;
        final int textPrimary = dark ? 0xFFF0F4F8 : 0xFF1A1D21;
        final int textSecondary = dark ? 0xFF9AA7B8 : 0xFF5A6577;
        final int accentColor = dark ? 0xFF64B5F6 : 0xFF1565C0;

        ScrollView scroll = new ScrollView(context);
        scroll.setBackgroundColor(bgColor);

        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 14);
        box.setPadding(pad, dp(context, 12), pad, dp(context, 12));
        scroll.addView(box);

        // Info + Live Stats Card
        LinearLayout infoCard = makeCard(context, cardColor);
        TextView statsTv = new TextView(context);
        statsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        statsTv.setTextColor(accentColor);
        statsTv.setTypeface(Typeface.DEFAULT_BOLD);
        statsTv.setText("当前网络：" + NetworkWatcher.networkLabel()
                + " ｜ 生效模式：" + BandwidthPrefs.modeLabel(BandwidthController.getEffectiveMode())
                + "\n实时网卡速率：" + TrafficMeter.formatSpeed(TrafficMeter.getCurrentSpeedBps())
                + " ｜ 本次会话已下载：" + TrafficMeter.formatBytes(TrafficMeter.getSessionTotalBytes()));
        infoCard.addView(statsTv);

        TextView explainTv = new TextView(context);
        explainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        explainTv.setTextColor(textSecondary);
        explainTv.setPadding(0, dp(context, 6), 0, 0);
        explainTv.setText("说明：下方速度均为「总下载网速上限」（非单个分片大小）。省流模式下底层自动采用 64KB 单分片 × 1 并发，暂停/划走即刻止流。");
        infoCard.addView(explainTv);
        box.addView(infoCard);

        // Core toggles card
        LinearLayout coreCard = makeCard(context, cardColor);
        final Switch swMaster = addSwitch(context, coreCard, "启用双控网速与省流引擎", BandwidthPrefs.isMasterEnabled(), textPrimary);
        final Switch swPause = addSwitch(context, coreCard, "暂停或划走视频时立即停止后台拉片", BandwidthPrefs.isStopOnPause(), textPrimary);
        final Switch swAllFiles = addSwitch(context, coreCard, "同时限制普通文件/图片下载（关 = 仅视频流）", BandwidthPrefs.isApplyToAllFiles(), textPrimary);

        final int[] burstHolder = new int[] { BandwidthPrefs.getStartupBurstSec() };
        final TextView tvBurst = addSliderLabel(context, coreCard, textPrimary);
        addBurstSlider(context, coreCard, burstHolder, tvBurst);

        addSubLabel(context, coreCard, "视频播放器 HUD 胶囊显示方式（长按胶囊可拖动位置）", textSecondary);
        final RadioGroup rgHud = addThreeOptionRadio(context, coreCard,
                new String[] {"关闭", "自动淡出(推荐)", "常驻显示"},
                200, BandwidthPrefs.getHudMode(), textPrimary);
        box.addView(coreCard);

        // Cellular card with sliders
        LinearLayout cellCard = makeCard(context, cardColor);
        addSectionHeader(context, cellCard, "📶 蜂窝流量 (4G / 5G) 规则", textPrimary);
        final RadioGroup rgCell = addThreeOptionRadio(context, cellCard,
                new String[] {"省流限速", "官方默认", "高速并发"},
                100, BandwidthPrefs.getCellMode(), textPrimary);

        final int[] cellSpeedHolder = new int[] { BandwidthPrefs.getCellSpeedKbps() };
        final int[] cellBufHolder = new int[] { BandwidthPrefs.getCellBufferSec() };
        final TextView tvCellSpeed = addSliderLabel(context, cellCard, textPrimary);
        final SeekBar sbCellSpeed = addSpeedSlider(context, cellCard, cellSpeedHolder, tvCellSpeed, "蜂窝总网速上限：");
        final TextView tvCellBuf = addSliderLabel(context, cellCard, textPrimary);
        final SeekBar sbCellBuf = addBufferSlider(context, cellCard, cellBufHolder, tvCellBuf, "蜂窝最大预缓冲：");

        // Quick preset buttons inside Cellular card
        LinearLayout presets = new LinearLayout(context);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        presets.setPadding(0, dp(context, 8), 0, 0);
        addPresetBtn(context, presets, "极限 256K/8s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                setSpeedSliderValue(sbCellSpeed, cellSpeedHolder, tvCellSpeed, "蜂窝总网速上限：", 256);
                setBufferSliderValue(sbCellBuf, cellBufHolder, tvCellBuf, "蜂窝最大预缓冲：", 8);
            }
        });
        addPresetBtn(context, presets, "推荐 512K/10s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                setSpeedSliderValue(sbCellSpeed, cellSpeedHolder, tvCellSpeed, "蜂窝总网速上限：", 512);
                setBufferSliderValue(sbCellBuf, cellBufHolder, tvCellBuf, "蜂窝最大预缓冲：", 10);
            }
        });
        addPresetBtn(context, presets, "高清 1M/15s", new View.OnClickListener() {
            @Override public void onClick(View v) {
                rgCell.check(100 + BandwidthPrefs.MODE_SAVER);
                setSpeedSliderValue(sbCellSpeed, cellSpeedHolder, tvCellSpeed, "蜂窝总网速上限：", 1024);
                setBufferSliderValue(sbCellBuf, cellBufHolder, tvCellBuf, "蜂窝最大预缓冲：", 15);
            }
        });
        cellCard.addView(presets);
        box.addView(cellCard);

        // Wi-Fi card with sliders
        LinearLayout wifiCard = makeCard(context, cardColor);
        addSectionHeader(context, wifiCard, "📡 Wi-Fi 网络规则", textPrimary);
        final RadioGroup rgWifi = addThreeOptionRadio(context, wifiCard,
                new String[] {"省流限速", "官方默认", "高速并发"},
                300, BandwidthPrefs.getWifiMode(), textPrimary);

        final int[] wifiSpeedHolder = new int[] { BandwidthPrefs.getWifiSpeedKbps() };
        final int[] wifiBufHolder = new int[] { BandwidthPrefs.getWifiBufferSec() };
        final TextView tvWifiSpeed = addSliderLabel(context, wifiCard, textPrimary);
        addSpeedSlider(context, wifiCard, wifiSpeedHolder, tvWifiSpeed, "Wi-Fi 省流上限：");
        final TextView tvWifiBuf = addSliderLabel(context, wifiCard, textPrimary);
        addBufferSlider(context, wifiCard, wifiBufHolder, tvWifiBuf, "Wi-Fi 最大预缓冲：");
        box.addView(wifiCard);

        // Advanced preload MB cap card
        LinearLayout advCard = makeCard(context, cardColor);
        addSubLabel(context, advCard, "省流模式下最多超前预下载体积上限 (MB，防止大视频起播过载)", textSecondary);
        final EditText etPreloadMb = new EditText(context);
        etPreloadMb.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPreloadMb.setText(String.valueOf(BandwidthPrefs.getMaxPreloadAheadMb()));
        etPreloadMb.setTextColor(textPrimary);
        advCard.addView(etPreloadMb);
        box.addView(advCard);

        int themeRes = dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        new AlertDialog.Builder(context, themeRes)
                .setTitle("⚡ 网速与省流控制中心 v1.2")
                .setView(scroll)
                .setPositiveButton("保存并立即生效", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int cMode = Math.max(0, rgCell.getCheckedRadioButtonId() - 100);
                        int hMode = Math.max(0, rgHud.getCheckedRadioButtonId() - 200);
                        int wMode = Math.max(0, rgWifi.getCheckedRadioButtonId() - 300);
                        BandwidthPrefs.saveAll(
                                swMaster.isChecked(),
                                swAllFiles.isChecked(),
                                swPause.isChecked(),
                                burstHolder[0],
                                hMode,
                                parseIntSafe(etPreloadMb, 3),
                                cMode,
                                cellSpeedHolder[0],
                                cellBufHolder[0],
                                wMode,
                                wifiSpeedHolder[0],
                                wifiBufHolder[0]
                        );
                        BandwidthPrefs.clearSessionOverrides();
                        BandwidthController.wakeAllDeferredOperations();
                        Toast.makeText(context, "网速控制配置已立即生效", Toast.LENGTH_SHORT).show();
                        if (onSaved != null) onSaved.run();
                    }
                })
                .setNeutralButton("清零统计", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        TrafficMeter.resetSessionStats();
                        Toast.makeText(context, "已重置本次会话流量统计", Toast.LENGTH_SHORT).show();
                        if (onSaved != null) onSaved.run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static LinearLayout makeCard(Context ctx, int bgColor) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 12);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(ctx, 12));
        card.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        card.setLayoutParams(lp);
        return card;
    }

    private static Switch addSwitch(Context ctx, LinearLayout parent, String label, boolean checked, int textColor) {
        Switch sw = new Switch(ctx);
        sw.setText(label);
        sw.setTextColor(textColor);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sw.setChecked(checked);
        sw.setPadding(0, dp(ctx, 5), 0, dp(ctx, 5));
        parent.addView(sw);
        return sw;
    }

    private static void addSectionHeader(Context ctx, LinearLayout parent, String title, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(textColor);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setPadding(0, 0, 0, dp(ctx, 4));
        parent.addView(tv);
    }

    private static void addSubLabel(Context ctx, LinearLayout parent, String text, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(0, dp(ctx, 8), 0, dp(ctx, 2));
        parent.addView(tv);
    }

    private static TextView addSliderLabel(Context ctx, LinearLayout parent, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setPadding(0, dp(ctx, 8), 0, dp(ctx, 2));
        parent.addView(tv);
        return tv;
    }

    private static RadioGroup addThreeOptionRadio(
            Context ctx, LinearLayout parent, String[] labels, int idBase, int selected, int textColor) {
        RadioGroup rg = new RadioGroup(ctx);
        rg.setOrientation(RadioGroup.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(ctx);
            rb.setId(idBase + i);
            rb.setText(labels[i]);
            rb.setTextColor(textColor);
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            rb.setPadding(0, 0, dp(ctx, 8), 0);
            rg.addView(rb);
        }
        rg.check(idBase + selected);
        parent.addView(rg);
        return rg;
    }

    private static SeekBar addSpeedSlider(
            Context ctx, LinearLayout parent, final int[] holder, final TextView labelTv, final String prefix) {
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(SPEED_STEPS_KBPS.length - 1);
        int idx = nearestIndex(SPEED_STEPS_KBPS, holder[0]);
        sb.setProgress(idx);
        labelTv.setText(prefix + BandwidthPrefs.speedHint(holder[0]));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                holder[0] = SPEED_STEPS_KBPS[progress];
                labelTv.setText(prefix + BandwidthPrefs.speedHint(holder[0]));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(sb);
        return sb;
    }

    private static void setSpeedSliderValue(
            SeekBar sb, int[] holder, TextView labelTv, String prefix, int kbps) {
        holder[0] = kbps;
        sb.setProgress(nearestIndex(SPEED_STEPS_KBPS, kbps));
        labelTv.setText(prefix + BandwidthPrefs.speedHint(kbps));
    }

    private static SeekBar addBufferSlider(
            Context ctx, LinearLayout parent, final int[] holder, final TextView labelTv, final String prefix) {
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(BUFFER_STEPS_SEC.length - 1);
        int idx = nearestBufferIndex(holder[0]);
        sb.setProgress(idx);
        labelTv.setText(prefix + formatBufferHint(holder[0]));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                holder[0] = BUFFER_STEPS_SEC[progress];
                labelTv.setText(prefix + formatBufferHint(holder[0]));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(sb);
        return sb;
    }

    private static void setBufferSliderValue(
            SeekBar sb, int[] holder, TextView labelTv, String prefix, int sec) {
        holder[0] = sec;
        sb.setProgress(nearestBufferIndex(sec));
        labelTv.setText(prefix + formatBufferHint(sec));
    }

    private static void addBurstSlider(
            Context ctx, LinearLayout parent, final int[] holder, final TextView labelTv) {
        SeekBar sb = new SeekBar(ctx);
        sb.setMax(BURST_STEPS_SEC.length - 1);
        sb.setProgress(nearestIndex(BURST_STEPS_SEC, holder[0]));
        labelTv.setText(formatBurstHint(holder[0]));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                holder[0] = BURST_STEPS_SEC[progress];
                labelTv.setText(formatBurstHint(holder[0]));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        parent.addView(sb);
    }

    private static String formatBurstHint(int sec) {
        if (sec <= 0) {
            return "起播秒开加速：已关闭（从第 1 秒起直接限速）";
        }
        double approxMb = (sec * 800.0) / 1024.0;
        return String.format(Locale.US, "起播秒开加速：前 %d 秒（约 %.1f MB）全速抢播，随后立刻限速", sec, approxMb);
    }

    private static String formatBufferHint(int sec) {
        return sec <= 0 ? "不限（由播放器自行缓冲）" : ("最多超前缓冲 " + sec + " 秒（暂停即止流）");
    }

    private static String formatCompactKbps(int kbps) {
        return (kbps >= 1024 && kbps % 1024 == 0) ? ((kbps / 1024) + "M") : (kbps + "K");
    }

    private static int nearestIndex(int[] arr, int val) {
        int best = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < arr.length; i++) {
            int d = Math.abs(arr[i] - val);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private static int nearestBufferIndex(int sec) {
        if (sec <= 0) return BUFFER_STEPS_SEC.length - 1;
        int best = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < BUFFER_STEPS_SEC.length - 1; i++) {
            int d = Math.abs(BUFFER_STEPS_SEC[i] - sec);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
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

    private static boolean isDarkTheme(Context ctx) {
        int uiMode = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return uiMode == Configuration.UI_MODE_NIGHT_YES;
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
