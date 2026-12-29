package top.zainzh.rearscreen;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;

/** Receives the TaskService binder. Only the shell user with a fresh launch token is accepted. */
public final class AdbBinderProvider extends ContentProvider {
    @Override public Bundle call(String method, String token, Bundle extras) {
        if (Binder.getCallingUid() != Process.SHELL_UID) throw new SecurityException("shell only");
        if (!"binder".equals(method) || extras == null) return null;
        IBinder app = AdbBackend.deliver(getContext(), token, extras.getBinder("binder"));
        if (app == null) return null;
        Bundle reply = new Bundle();
        reply.putBinder("app", app);
        return reply;
    }
    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
