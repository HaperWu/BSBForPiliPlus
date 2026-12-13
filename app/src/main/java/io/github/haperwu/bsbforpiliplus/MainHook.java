package io.github.haperwu.bsbforpiliplus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Entry point.
 *
 * <p>PiliPlus is a Flutter app: playback, networking and its own SponsorBlock logic all live
 * in Dart/AOT code and are unreachable from Java. What <em>is</em> reachable is the media
 * session that PiliPlus publishes through its {@code audio_service} fork
 * ({@code com.ryanheise.audioservice.AudioService}).
 *
 * <h2>Why the framework classes and not the support library</h2>
 *
 * <p>The obvious target would be {@code android.support.v4.media.session.MediaSessionCompat},
 * which is the class {@code AudioService} names in its source. In the shipped APK, however,
 * R8 renamed it: the dex defines
 * {@code Landroid/support/v4/media/session/{a,b,c,d};} while
 * {@code Landroid/support/v4/media/session/MediaSessionCompat} does not exist at all
 * (only its {@code $Token} / {@code $QueueItem} / {@code $ResultReceiverWrapper} children
 * survive, because Parcelable naming rules pin them). A name-based hook therefore silently
 * finds nothing.
 *
 * <p>Every compat object is a thin wrapper that <em>always</em> ends up in the platform API on
 * API 21+, so the module hooks the platform class instead:
 *
 * <ul>
 *   <li>{@code MediaSession#setMetadata(MediaMetadata)} — carries
 *       {@code METADATA_KEY_MEDIA_ID} (the media id, which encodes the cid), the title, the
 *       artist and the duration;</li>
 *   <li>{@code MediaSession#setPlaybackState(PlaybackState)} — carries the playback state,
 *       the position and the speed, and hands us the session object needed for seeking.</li>
 * </ul>
 *
 * <p>Both are stable public framework API and cannot be obfuscated, which makes the hook
 * survive app updates.
 */
public class MainHook implements IXposedHookLoadPackage {

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        if (Prefs.MODULE_PKG.equals(lpparam.packageName)) {
            return;
        }
        try {
            install();
            installForegroundHooks();
            registerManualSkipReceiver(lpparam);
            registerSettingsReceiver();
            XLog.i("hooks installed in " + lpparam.packageName + " (" + lpparam.processName + ")");
        } catch (Throwable t) {
            XLog.e("hook install failed in " + lpparam.packageName, t);
        }
    }

    /**
     * The notification action cannot touch this process directly: it is a {@link android.app.PendingIntent}
     * fired by the system, and the module UI is a different app. So the module sends a package-scoped
     * broadcast, and this dynamically registered receiver (declared from inside the hooked process, hence
     * no manifest entry) hands it to the engine.
     */
    private void registerManualSkipReceiver(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Context context = SkipEngine.currentContext();
            if (context == null) {
                XLog.w("no application context yet, manual skip receiver skipped");
                return;
            }
            IntentFilter filter = new IntentFilter(Prefs.MODULE_PKG + ".SKIP_NOW_NATIVE");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    XLog.i("manual skip requested from notification");
                    SkipEngine.get().requestManualSkip();
                }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            XLog.e("manual skip receiver failed", t);
        }
    }

    /** Settings arrive as a broadcast because SELinux blocks cross-app shared_prefs reads. */
    private void registerSettingsReceiver() {
        try {
            Context context = SkipEngine.currentContext();
            if (context == null) {
                XLog.w("no application context yet, settings receiver skipped");
                return;
            }
            IntentFilter filter = new IntentFilter(Prefs.MODULE_PKG + ".SETTINGS_NATIVE");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    String kv = intent.getStringExtra("kv");
                    if (kv != null) {
                        Prefs.get().applyKv(kv);
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            XLog.i("settings receiver registered");
        } catch (Throwable t) {
            XLog.e("settings receiver failed", t);
        }
    }

    private void installForegroundHooks() {
        try {
            Class<?> activity = XposedHelpers.findClassIfExists("android.app.Activity",
                    null);
            if (activity == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(activity, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    SkipEngine.get().setForeground(true);
                    if (param.thisObject instanceof android.app.Activity) {
                        DecorOverlay.attach((android.app.Activity) param.thisObject);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(activity, "onPause", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    SkipEngine.get().setForeground(false);
                    if (param.thisObject instanceof android.app.Activity) {
                        DecorOverlay.detach((android.app.Activity) param.thisObject);
                    }
                }
            });
        } catch (Throwable t) {
            XLog.e("foreground hooks failed", t);
        }
    }

    private void install() throws Throwable {
        XposedHelpers.findAndHookMethod(MediaSession.class, "setMetadata", MediaMetadata.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Prefs.get().enable()) {
                            return;
                        }
                        SkipEngine.get().onSession((MediaSession) param.thisObject);
                        SkipEngine.get().onMetadata((MediaMetadata) param.args[0]);
                    }
                });

        XposedHelpers.findAndHookMethod(MediaSession.class, "setPlaybackState",
                PlaybackState.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!Prefs.get().enable()) {
                            return;
                        }
                        SkipEngine.get().onPlaybackState((MediaSession) param.thisObject,
                                (PlaybackState) param.args[0]);
                    }
                });
    }
}
