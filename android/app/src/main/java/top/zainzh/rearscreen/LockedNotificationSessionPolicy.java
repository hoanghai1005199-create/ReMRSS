package top.zainzh.rearscreen;

import android.content.Context;
import android.content.SharedPreferences;
import android.app.KeyguardManager;
import android.view.Display;
import org.json.JSONObject;

/** Owns approval and exit decisions for one locked-notification host session. */
final class LockedNotificationSessionPolicy {
    interface AdmissionState {
        boolean currentAuthorization();
        boolean powerAndLockUnchanged();
        RearNotificationExitMode exitMode();
        int primaryDisplayState();
        KeyguardState keyguardState();
    }

    static final class KeyguardState {
        final boolean keyguardLocked;
        final boolean deviceLocked;

        KeyguardState(boolean keyguardLocked, boolean deviceLocked) {
            this.keyguardLocked = keyguardLocked;
            this.deviceLocked = deviceLocked;
        }
    }

    static final class SessionRequest {
        final boolean locked;
        final boolean homeOnly;
        final String packageName;
        final int rearDisplay;

        SessionRequest(boolean locked, boolean homeOnly, String packageName, int rearDisplay) {
            this.locked = locked;
            this.homeOnly = homeOnly;
            this.packageName = packageName;
            this.rearDisplay = rearDisplay;
        }

        static SessionRequest from(RearNotificationCastRequest request) {
            return request == null ? null : new SessionRequest(
                    request.locked, request.homeOnly, request.packageName, request.rearDisplay);
        }
    }

    private String sessionId;
    private SessionRequest request;
    private boolean approvedHome;

    synchronized void beginSession(String id, RearNotificationCastRequest sessionRequest) {
        beginSession(id, SessionRequest.from(sessionRequest));
    }

    synchronized void beginSession(String id, SessionRequest sessionRequest) {
        if (id == null || id.isEmpty()) {
            sessionId = null;
            request = sessionRequest;
            approvedHome = false;
            return;
        }
        if (!id.equals(sessionId)) {
            sessionId = id;
            approvedHome = false;
        }
        request = sessionRequest;
    }

    synchronized boolean acceptRunningSession(String id, RearNotificationCastRequest notice,
            JSONObject receipt, Context context) {
        if (notice == null) return false;
        SessionRequest incoming = SessionRequest.from(notice);
        return acceptRunningSession(id, incoming, receipt, new AdmissionState() {
            @Override public boolean currentAuthorization() { return notice.currentAuthorization(context); }
            @Override public boolean powerAndLockUnchanged() { return notice.powerAndLockUnchanged(context); }
            @Override public RearNotificationExitMode exitMode() { return RearNotificationExitMode.read(context); }
            @Override public int primaryDisplayState() { return RearNotificationCastRequest.primaryDisplayState(context); }
            @Override public KeyguardState keyguardState() {
                KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
                return keyguard == null ? new KeyguardState(false, false)
                        : new KeyguardState(keyguard.isKeyguardLocked(), keyguard.isDeviceLocked());
            }
        });
    }

    synchronized boolean acceptRunningSession(String id, SessionRequest incoming, JSONObject receipt,
            AdmissionState state) {
        if (incoming == null || !isExactRunningReceipt(id, receipt)) return false;
        boolean authorizationCurrent = state.currentAuthorization();
        boolean powerAndLockUnchanged = authorizationCurrent && !incoming.locked
                && state.powerAndLockUnchanged();
        boolean approvedHomeReceipt = isApprovedHomeReceipt(id, incoming, receipt);
        RearNotificationExitMode exitMode = authorizationCurrent && approvedHomeReceipt
                ? state.exitMode() : RearNotificationExitMode.MANUAL;
        int primaryState = incoming.locked ? state.primaryDisplayState() : Display.STATE_UNKNOWN;
        KeyguardState keyguard = incoming.locked ? state.keyguardState() : new KeyguardState(false, false);
        boolean admissible = authorizationCurrent && (incoming.locked
                ? !shouldExitForInputs(true, approvedHomeReceipt, true, true, exitMode, primaryState,
                        keyguard.keyguardLocked, keyguard.deviceLocked, false)
                : powerAndLockUnchanged);
        if (!admissible) return false;
        sessionId = id;
        request = incoming;
        approvedHome = approvedHomeReceipt;
        return true;
    }

    synchronized void clear() {
        sessionId = null;
        request = null;
        approvedHome = false;
    }

    synchronized boolean isApprovedHome() {
        return sessionId != null && request != null && request.homeOnly && approvedHome;
    }

    synchronized boolean shouldExit(Context context, boolean userPresent) {
        SessionRequest active = request;
        if (active == null || !active.locked) return false;
        int primaryState = RearNotificationCastRequest.primaryDisplayState(context);
        boolean confirmedHome = isApprovedHome();
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        boolean rearTapEnabled = false;
        boolean homeAuthorizationCurrent = false;
        RearNotificationExitMode exitMode = RearNotificationExitMode.MANUAL;
        if (confirmedHome) {
            SharedPreferences settings = context.getSharedPreferences("mrss_settings", Context.MODE_PRIVATE);
            rearTapEnabled = NotificationTapAction.read(settings).usesRear();
            homeAuthorizationCurrent = RearNotificationCastRequest.isLockedHomeAuthorized(context, active.packageName);
            exitMode = RearNotificationExitMode.read(settings);
        }
        return shouldExitForState(primaryState, keyguard != null && keyguard.isKeyguardLocked(),
                keyguard != null && keyguard.isDeviceLocked(), rearTapEnabled,
                homeAuthorizationCurrent, exitMode, userPresent);
    }

    synchronized boolean shouldExitForState(int primaryState, boolean keyguardLocked, boolean deviceLocked,
            boolean rearTapEnabled, boolean homeAuthorizationCurrent,
            RearNotificationExitMode exitMode, boolean userPresent) {
        return shouldExitForInputs(request != null && request.locked, isApprovedHome(),
                rearTapEnabled, homeAuthorizationCurrent, exitMode, primaryState,
                keyguardLocked, deviceLocked, userPresent);
    }

    synchronized boolean mayRetainRearSession(Context context) {
        SessionRequest active = request;
        return active == null || !active.locked || (isApprovedHome() && !shouldExit(context, false));
    }

    synchronized boolean mayRecoverRearOutput(Context context, int hostDisplay) {
        SessionRequest active = request;
        if (active == null || !active.locked) return true;
        return isRearDisplayRecoverable(isApprovedHome(), active.rearDisplay, hostDisplay)
                && mayRetainRearSession(context);
    }

    static boolean shouldExitForInputs(boolean lockedNotification, boolean confirmedHome,
            boolean rearTapEnabled, boolean homeAuthorizationCurrent,
            RearNotificationExitMode exitMode, int primaryState,
            boolean keyguardLocked, boolean deviceLocked, boolean userPresent) {
        if (!lockedNotification) return false;

        if (!confirmedHome) {
            return userPresent || !RearNotificationCastRequest.mayPresentWhileLocked(
                    primaryState, keyguardLocked, deviceLocked);
        }
        if (!rearTapEnabled || !homeAuthorizationCurrent) return true;
        return !exitMode.keepsOutput(primaryState, keyguardLocked, deviceLocked, userPresent);
    }

    private static boolean isExactRunningReceipt(String expectedId, JSONObject receipt) {
        return expectedId != null && receipt != null
                && expectedId.equals(receipt.optString("id"))
                && "running".equals(receipt.optString("state"));
    }

    static boolean isApprovedHomeReceipt(String sessionId, SessionRequest request, JSONObject receipt) {
        return request != null && request.homeOnly && isExactRunningReceipt(sessionId, receipt)
                && "approved_source_home".equals(receipt.optString("notificationRoute"));
    }

    static boolean isRearDisplayRecoverable(boolean approvedHome, int expectedRear, int hostDisplay) {
        return approvedHome && expectedRear > Display.DEFAULT_DISPLAY && expectedRear == hostDisplay;
    }
}
