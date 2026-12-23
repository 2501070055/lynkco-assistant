package com.lynkco.npatch.cred;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * Tiny cross-process bridge used by the Xposed module (running inside
 * com.lynkco.customer) to read config and publish captured credentials to the
 * module's own UI.
 */
public class CredentialProvider extends ContentProvider {

    static final String AUTHORITY = "com.lynkco.npatch.cred.creds";
    static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        if (getContext() == null || method == null) {
            out.putBoolean("ok", false);
            return out;
        }
        switch (method) {
            case "get_config": {
                out.putBoolean("enabled", CredStore.isEnabled(getContext()));
                out.putBoolean("guard_enabled", CredStore.isGuardEnabled(getContext()));
                out.putString("guard_script", CredStore.getGuardScript(getContext()));
                out.putBoolean("capture_requests_enabled",
                        CredStore.isRequestCaptureEnabled(getContext()));
                out.putBoolean("ok", true);
                break;
            }
            case "set_guard_enabled": {
                boolean enabled = extras != null && extras.getBoolean("enabled", true);
                CredStore.setGuardEnabled(getContext(), enabled);
                out.putBoolean("ok", true);
                break;
            }
            case "set_guard_script": {
                String script = extras != null ? extras.getString("script") : arg;
                CredStore.setGuardScript(getContext(), script);
                out.putBoolean("ok", true);
                break;
            }
            case "put_session": {
                String json = extras != null ? extras.getString("json") : arg;
                boolean ok = CredStore.mergeSession(getContext(), json);
                out.putBoolean("ok", ok);
                break;
            }
            case "update_status": {
                String json = extras != null ? extras.getString("json") : arg;
                CredStore.setStatus(getContext(), json);
                out.putBoolean("ok", true);
                break;
            }
            case "put_capture": {
                String json = extras != null ? extras.getString("json") : arg;
                boolean ok = CredStore.appendCapture(getContext(), json);
                out.putBoolean("ok", ok);
                break;
            }
            case "clear_captures": {
                CredStore.clearCaptures(getContext());
                out.putBoolean("ok", true);
                break;
            }
            case "get_state": {
                out.putBoolean("enabled", CredStore.isEnabled(getContext()));
                out.putBoolean("guard_enabled", CredStore.isGuardEnabled(getContext()));
                out.putInt("guard_script_len", CredStore.getGuardScript(getContext()).length());
                out.putString("session_json", CredStore.getSessionJson(getContext()));
                out.putLong("updated_at", CredStore.getUpdatedAt(getContext()));
                out.putString("status_json", CredStore.getStatusJson(getContext()));
                out.putLong("status_at", CredStore.getStatusAt(getContext()));
                out.putBoolean("ok", true);
                break;
            }
            default:
                out.putBoolean("ok", false);
                break;
        }
        return out;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
