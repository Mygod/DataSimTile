package be.mygod.datasimtile;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.service.quicksettings.TileService;
import android.telephony.SubscriptionInfo;
import android.telephony.TelephonyManager;
import android.telephony.euicc.EuiccManager;
import android.util.Log;

import androidx.annotation.RequiresApi;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;
import rikka.shizuku.SystemServiceHelper;

final class PrivilegedTelephony {
    private static final String TAG = "DataSimTile";
    private static final String SHELL_PACKAGE = "com.android.shell";
    private static final String SUBSCRIPTION_SERVICE = "isub";
    private static final String SUBSCRIPTION_INTERFACE = "com.android.internal.telephony.ISub";
    private static final String TELEPHONY_SERVICE = "phone";
    private static final String TELEPHONY_INTERFACE = "com.android.internal.telephony.ITelephony";
    /**
     * The public {@code EuiccManager} always calls as this app, so look up its service to call through Shizuku.
     * <p>
     * <a href="https://android.googlesource.com/platform/frameworks/opt/telephony/+/android-10.0.0_r1/src/java/com/android/internal/telephony/euicc/EuiccController.java#111">AOSP service name</a>
     */
    private static final String EUICC_SERVICE = "econtroller";
    private static final String EUICC_INTERFACE = "com.android.internal.telephony.euicc.IEuiccController";
    /**
     * {@code Manifest.permission.WRITE_EMBEDDED_SUBSCRIPTIONS}. Shell only holds this since API 31:
     * <a href="https://android.googlesource.com/platform/frameworks/base/+/android-12.0.0_r1/packages/Shell/AndroidManifest.xml#58">AOSP Shell</a>
     */
    private static final String WRITE_EMBEDDED_SUBSCRIPTIONS = "android.permission.WRITE_EMBEDDED_SUBSCRIPTIONS";
    /**
     * {@code SubscriptionManager.PROFILE_CLASS_PROVISIONING}:
     * <a href="https://android.googlesource.com/platform/frameworks/base/+/android-10.0.0_r1/telephony/java/android/telephony/SubscriptionManager.java#766">AOSP</a>
     */
    private static final int PROFILE_CLASS_PROVISIONING = 1;
    private static final long PROFILE_SWITCH_TIMEOUT_SECONDS = 60;
    private static final long PROFILE_ACTIVE_TIMEOUT_MILLIS = 30_000;
    private static final long PROFILE_ACTIVE_POLL_MILLIS = 500;
    private static final int ROOT_UID = 0;
    private static final int SHELL_UID = 2000;
    private static boolean hiddenApisExempted;
    private static int privilegedUid = -1;
    private static String callingPackage = SHELL_PACKAGE;

    private PrivilegedTelephony() {
    }

    private static void configure(Context context) {
        privilegedUid = Shizuku.getUid();
        callingPackage = privilegedUid == SHELL_UID || context == null ? SHELL_PACKAGE
                : context.getPackageName();
    }

    static TelephonySnapshot load(Context context) throws Exception {
        configure(context);
        return snapshot(getSubscriptionService());
    }

    /**
     * Matches Settings' data-SIM picker: change the default data subscription, then enable user
     * mobile data on the selected subscription.
     * <p>
     * <a href="https://android.googlesource.com/platform/packages/apps/Settings/+/7c598253ff60f06f8e6fe046f18fd88e9daa72d3/src/com/android/settings/sim/SimDialogActivity.java#357">AOSP Settings</a>
     */
    static TelephonySnapshot toggle(Context context) throws Exception {
        configure(context);
        Object service = getSubscriptionService();
        TelephonySnapshot before = snapshot(service);
        if (!before.canSwitch()) return before;
        if (Build.VERSION.SDK_INT >= 29 && before.targetSlotIndex() < 0) {
            // This takes the current SIM offline, which would drop the call, including a VoIP one. Ringing,
            // screened and redirected calls have modes of their own, so only proceed in the normal one.
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio != null && audio.getMode() != AudioManager.MODE_NORMAL) return before;
            // The audio mode does not tell about emergency callback mode, during which emergency services may
            // call back, and may miss a call on hold. Settings also refuses to turn off a SIM for these:
            // https://android.googlesource.com/platform/packages/apps/Settings/+/android-15.0.0_r1/src/com/android/settings/network/telephony/SubscriptionActivationRepository.kt#38
            Object telephony = getService(TELEPHONY_SERVICE, TELEPHONY_INTERFACE);
            try {
                if ((Boolean) invoke(telephony, TELEPHONY_INTERFACE, "getEmergencyCallbackMode",
                        new Class<?>[] { int.class }, before.currentSubId())) return before;
                Object callState = Build.VERSION.SDK_INT >= 31 ?
                        invoke(telephony, TELEPHONY_INTERFACE, "getCallStateForSubscription",
                                new Class<?>[] { int.class, String.class, String.class },
                                before.currentSubId(), callingPackage, null) :
                        invoke(telephony, TELEPHONY_INTERFACE, "getCallStateForSlot",
                                new Class<?>[] { int.class }, before.currentSlotIndex());
                if ((Integer) callState != TelephonyManager.CALL_STATE_IDLE) return before;
            } catch (UnsupportedOperationException ignored) {
                // Thrown by devices without FEATURE_TELEPHONY_CALLING, which have no phone calls to drop.
            }
            // Emergency services may also reply to a text, which neither of the above tells about:
            // https://android.googlesource.com/platform/packages/services/Telephony/+/android-10.0.0_r1/src/com/android/phone/PhoneInterfaceManager.java#2818
            try {
                if ((Boolean) invoke(telephony, TELEPHONY_INTERFACE, "isInEmergencySmsMode",
                        new Class<?>[0])) return before;
            } catch (UnsupportedOperationException ignored) {
                // Thrown by devices without FEATURE_TELEPHONY_MESSAGING, which have no texts to miss.
            }
            switchProfile(context, service, before.currentSubId(), before.targetSubId());
            // The tile service may be gone by now, and Android 14+ freezes a cached process after 10 seconds.
            // Get the tile bound again to finish waiting below. This is best effort because the system may
            // silently drop the request: https://issuetracker.google.com/issues/517079981
            TileService.requestListeningState(context, new ComponentName(context, DataSimTileService.class));
            // The switch may be reported before the new SIM is loaded, and only then does the phone process
            // make the only active SIM the default data SIM. Nothing refreshes an active tile later, so
            // wait until the new SIM is in use and can be switched from. The switch itself has succeeded,
            // so neither running out of time nor losing Shizuku from here on is a failure to switch.
            // https://android.googlesource.com/platform/frameworks/opt/telephony/+/android-10.0.0_r1/src/java/com/android/internal/telephony/MultiSimSettingController.java#380
            long deadline = SystemClock.elapsedRealtime() + PROFILE_ACTIVE_TIMEOUT_MILLIS;
            try {
                TelephonySnapshot after;
                do {
                    Thread.sleep(PROFILE_ACTIVE_POLL_MILLIS);
                    after = snapshot(service);
                    if (after.currentSubId() == before.targetSubId() && after.canSwitch()) return after;
                } while (SystemClock.elapsedRealtime() < deadline);
                if (after.currentSlotIndex() >= 0) return after;
                Log.w(TAG, "Timed out waiting for the new eSIM profile to be in use");
            } catch (RuntimeException e) {
                if (!DataSimTileService.isExpectedShizukuAuthorizationFailure(e)) throw e;
                Log.w(TAG, "Lost Shizuku after switching eSIM profiles", e);
            }
            // The tile keeps showing this until the next click, so name the new SIM instead of an unknown one.
            return new TelephonySnapshot(before.targetSubId(), before.targetSlotIndex(),
                    before.targetName(), -1, -1, null, before.simCount());
        }
        invoke(service, SUBSCRIPTION_INTERFACE, "setDefaultDataSubId",
                new Class<?>[] { int.class }, before.targetSubId());
        setDataEnabled(before.targetSubId());
        return snapshot(service);
    }

    private static TelephonySnapshot snapshot(Object service) throws Exception {
        int currentSubId = (Integer) invoke(service, SUBSCRIPTION_INTERFACE, "getDefaultDataSubId",
                new Class<?>[0]);
        List<SimRecord> sims = SimSelector.sortedActive(getActiveSubscriptions(service));
        SimRecord current = SimSelector.findCurrent(sims, currentSubId);
        SimRecord target = SimSelector.nextAfter(sims, currentSubId);
        if (target == null && current != null && Build.VERSION.SDK_INT >= 29) {
            target = SimSelector.nextAfter(getSwitchableProfiles(service, currentSubId), currentSubId);
        }
        return new TelephonySnapshot(currentSubId, current == null ? -1 : current.slotIndex(),
                current == null ? null : current.name(), target == null ? -1 : target.subId(),
                target == null ? -1 : target.slotIndex(), target == null ? null : target.name(),
                sims.size());
    }

    private static Object getSubscriptionService() throws Exception {
        return getService(SUBSCRIPTION_SERVICE, SUBSCRIPTION_INTERFACE);
    }

    private static Object getService(String serviceName, String interfaceName) throws Exception {
        ensureHiddenApisAccessible();
        IBinder binder = SystemServiceHelper.getSystemService(serviceName);
        if (binder == null) throw new IllegalStateException(serviceName + " service unavailable");
        Class<?> stub = Class.forName(interfaceName + "$Stub");
        return stub.getMethod("asInterface", IBinder.class)
                .invoke(null, new ShizukuBinderWrapper(binder));
    }

    private static void ensureHiddenApisAccessible() {
        if (Build.VERSION.SDK_INT < 28 || hiddenApisExempted) return;
        if (!HiddenApiBypass.setHiddenApiExemptions("")) {
            throw new IllegalStateException("hidden API exemptions unavailable");
        }
        hiddenApisExempted = true;
    }

    private static List<SimRecord> getActiveSubscriptions(Object service) throws Exception {
        Object value;
        try {
            value = invoke(service, SUBSCRIPTION_INTERFACE, "getActiveSubscriptionInfoList",
                    new Class<?>[] { String.class, String.class, boolean.class },
                    callingPackage, null, true);
        } catch (NoSuchMethodException ignored) {
            try {
                value = invoke(service, SUBSCRIPTION_INTERFACE, "getActiveSubscriptionInfoList",
                        new Class<?>[] { String.class, String.class }, callingPackage, null);
            } catch (NoSuchMethodException ignoredAgain) {
                value = invoke(service, SUBSCRIPTION_INTERFACE, "getActiveSubscriptionInfoList",
                        new Class<?>[] { String.class }, callingPackage);
            }
        }
        ArrayList<SimRecord> result = new ArrayList<>();
        if (!(value instanceof List<?>)) return result;
        for (Object item : (List<?>) value) {
            if (!(item instanceof SubscriptionInfo info)) continue;
            result.add(new SimRecord(info.getSubscriptionId(), info.getSimSlotIndex(),
                    SimRecord.chooseName(info.getDisplayName(), info.getCarrierName())));
        }
        return result;
    }

    /**
     * Returns the eSIM profiles which the user can pick. Like Settings, this leaves out the ones which are
     * only for provisioning or satellites, since switching to them would take the user offline.
     * <p>
     * <a href="https://android.googlesource.com/platform/packages/apps/Settings/+/android-17.0.0_r1/src/com/android/settings/network/SubscriptionUtil.java#837">AOSP Settings</a>
     */
    @RequiresApi(29)
    private static List<SubscriptionInfo> getEmbeddedSubscriptions(Object service) throws Exception {
        Object value;
        try {
            value = invoke(service, SUBSCRIPTION_INTERFACE, "getAvailableSubscriptionInfoList",
                    new Class<?>[] { String.class, String.class }, callingPackage, null);
        } catch (NoSuchMethodException ignored) {
            value = invoke(service, SUBSCRIPTION_INTERFACE, "getAvailableSubscriptionInfoList",
                    new Class<?>[] { String.class }, callingPackage);
        }
        ArrayList<SubscriptionInfo> result = new ArrayList<>();
        if (!(value instanceof List<?>)) return result;
        for (Object item : (List<?>) value) {
            if (item instanceof SubscriptionInfo info && info.isEmbedded() && !info.isOpportunistic() &&
                    (Integer) invoke(info, "android.telephony.SubscriptionInfo", "getProfileClass",
                            new Class<?>[0]) != PROFILE_CLASS_PROVISIONING &&
                    !(Build.VERSION.SDK_INT >= 35 && info.isOnlyNonTerrestrialNetwork())) {
                result.add(info);
            }
        }
        return result;
    }

    /**
     * Returns the profiles on the eUICC of the current SIM, including the current one, or an empty
     * list if the current SIM is not an eSIM, its port is not known yet, or Shizuku may not switch it.
     * <p>
     * Since API 33, {@link #switchProfile} needs the port of the current profile, but Android 13 only
     * fills it in some time after activating the profile.
     * <p>
     * <a href="https://android.googlesource.com/platform/frameworks/opt/telephony/+/android-13.0.0_r1/src/java/com/android/internal/telephony/SubscriptionInfoUpdater.java#1050">AOSP port update</a>
     */
    @RequiresApi(29)
    private static List<SimRecord> getSwitchableProfiles(Object service, int currentSubId)
            throws Exception {
        List<SubscriptionInfo> embedded = getEmbeddedSubscriptions(service);
        SubscriptionInfo current = findSubscription(embedded, currentSubId);
        ArrayList<SimRecord> result = new ArrayList<>();
        // Negative card IDs are placeholders which do not identify an eUICC.
        if (current == null || current.getCardId() < 0) return result;
        if (Build.VERSION.SDK_INT >= 33 && current.getPortIndex() < 0) return result;
        if (Shizuku.checkRemotePermission(WRITE_EMBEDDED_SUBSCRIPTIONS) !=
                PackageManager.PERMISSION_GRANTED) return result;
        for (SubscriptionInfo info : embedded) {
            if (info.getCardId() != current.getCardId()) continue;
            // The carrier name of a disabled profile is a "No service" placeholder.
            result.add(new SimRecord(info.getSubscriptionId(), -1,
                    SimRecord.chooseName(info.getDisplayName(), null)));
        }
        result.sort(SimSelector.SIM_ORDER);
        return result;
    }

    private static SubscriptionInfo findSubscription(List<SubscriptionInfo> subscriptions, int subId) {
        for (SubscriptionInfo info : subscriptions) {
            if (info.getSubscriptionId() == subId) return info;
        }
        return null;
    }

    /**
     * Enables another profile on the same eUICC, which disables the current one, and waits for the
     * result. The callback must not be null because the phone process sends it unconditionally.
     * <p>
     * Since API 33, an eUICC may have multiple enabled profiles on different ports, and without a port
     * the phone process may pick a free one, which leaves the current profile enabled. Pass the port of
     * the current profile to replace it.
     * <p>
     * <a href="https://android.googlesource.com/platform/frameworks/opt/telephony/+/android-13.0.0_r1/src/java/com/android/internal/telephony/euicc/EuiccController.java#1178">AOSP port selection</a>
     */
    @RequiresApi(29)
    private static void switchProfile(Context context, Object subscriptionService, int currentSubId,
            int targetSubId) throws Exception {
        List<SubscriptionInfo> embedded = getEmbeddedSubscriptions(subscriptionService);
        SubscriptionInfo current = findSubscription(embedded, currentSubId);
        // A profile disabled in the meantime may still have the port which another one is using now.
        if (current == null || current.getSimSlotIndex() < 0) {
            throw new IllegalStateException("eSIM profile is no longer active: " + currentSubId);
        }
        SubscriptionInfo target = findSubscription(embedded, targetSubId);
        if (target == null) throw new IllegalStateException("eSIM profile is gone: " + targetSubId);
        ArrayBlockingQueue<Integer> result = new ArrayBlockingQueue<>(1);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                result.offer(getResultCode());
            }
        };
        // The receiver has to outlive the tile service, which may be unbound during the switch.
        Context app = context.getApplicationContext();
        // A random action keeps other apps from faking the result before API 33, and keeps the late
        // result of a timed out switch from being taken for this one.
        String action = "be.mygod.datasimtile.PROFILE_SWITCHED." + UUID.randomUUID();
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(receiver, filter);
        }
        try {
            // Android 14+ may otherwise hold back the result for 2 minutes if this process is cached by then:
            // https://android.googlesource.com/platform/frameworks/base/+/android-14.0.0_r1/services/core/java/com/android/server/am/BroadcastConstants.java#238
            PendingIntent callback = PendingIntent.getBroadcast(app, 0,
                    new Intent(action).setPackage(app.getPackageName())
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                    PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
            Object service = getService(EUICC_SERVICE, EUICC_INTERFACE);
            if (Build.VERSION.SDK_INT >= 33) {
                invoke(service, EUICC_INTERFACE, "switchToSubscriptionWithPort",
                        new Class<?>[] { int.class, int.class, int.class, String.class, PendingIntent.class },
                        target.getCardId(), targetSubId, current.getPortIndex(), callingPackage, callback);
            } else {
                invoke(service, EUICC_INTERFACE, "switchToSubscription",
                        new Class<?>[] { int.class, int.class, String.class, PendingIntent.class },
                        target.getCardId(), targetSubId, callingPackage, callback);
            }
            Integer code = result.poll(PROFILE_SWITCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (code == null) throw new TimeoutException("eSIM profile switch timed out");
            if (code != EuiccManager.EMBEDDED_SUBSCRIPTION_RESULT_OK) {
                throw new IllegalStateException("eSIM profile switch failed with result " + code);
            }
        } finally {
            app.unregisterReceiver(receiver);
        }
    }

    private static void setDataEnabled(int subId) throws Exception {
        Object service = getService(TELEPHONY_SERVICE, TELEPHONY_INTERFACE);
        try {
            invoke(service, TELEPHONY_INTERFACE, "setDataEnabledForReason",
                    new Class<?>[] { int.class, int.class, boolean.class, String.class },
                    subId, TelephonyManager.DATA_ENABLED_REASON_USER, true, dataCallingPackage());
        } catch (NoSuchMethodException ignored) {
            try {
                invoke(service, TELEPHONY_INTERFACE, "setDataEnabledForReason",
                        new Class<?>[] { int.class, int.class, boolean.class },
                        subId, TelephonyManager.DATA_ENABLED_REASON_USER, true);
            } catch (NoSuchMethodException ignoredAgain) {
                try {
                    invoke(service, TELEPHONY_INTERFACE, "setUserDataEnabled",
                            new Class<?>[] { int.class, boolean.class }, subId, true);
                } catch (NoSuchMethodException ignoredToo) {
                    invoke(service, TELEPHONY_INTERFACE, "setDataEnabled",
                            new Class<?>[] { int.class, boolean.class }, subId, true);
                }
            }
        }
    }

    private static String dataCallingPackage() {
        return privilegedUid == ROOT_UID ? null : callingPackage;
    }

    private static Object invoke(Object service, String interfaceName, String name,
            Class<?>[] parameterTypes, Object... args) throws Exception {
        Method method = Class.forName(interfaceName).getMethod(name, parameterTypes);
        try {
            return method.invoke(service, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw e;
        }
    }
}
