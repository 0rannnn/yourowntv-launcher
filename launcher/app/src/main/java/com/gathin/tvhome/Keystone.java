package com.gathin.tvhome;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Point;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.Log;

/**
 * The projector's keystone corners, read and written through Fengmi's own keystone service (Formovie / Fengmi
 * projectors): the system hands that service out from its binder provider (com.fengmi.binder.service), the way its
 * own apps reach it. Lets the quick panel keep keystone presets (a wall, a ceiling, the other room) and put one back
 * in a press. Elsewhere available() is false and the panel shows no presets.
 */
final class Keystone {
    private static final String TAG = "tvhome-keystone";
    private static final Uri BINDERS = Uri.parse("content://com.fengmi.binder.service/binder");
    private static final String DESCRIPTOR = "fengmi.hardware.IKeystoneService";
    private static final int GET_SETS = 3, SET_SETS = 2;
    private static final String[] NAMES = {"keystone", "KeystoneService", "fengmi.keystone", "FMKeystoneService"};

    private Keystone() {
    }

    private static IBinder service;

    /** The keystone service, or null on a TV without one. */
    static synchronized IBinder service(Context context) {
        if (service != null && service.isBinderAlive()) return service;
        service = null;
        for (String name : NAMES) {
            IBinder b = fetch(context, name);
            if (b == null) continue;
            try {
                String d = b.getInterfaceDescriptor();
                Log.i(TAG, "binder for \"" + name + "\": " + d);
                if (DESCRIPTOR.equals(d)) {
                    service = b;
                    return b;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static IBinder fetch(Context context, String name) {
        try (Cursor c = context.getContentResolver().query(BINDERS, null, null, new String[]{name}, null)) {
            if (c == null) return null;
            Bundle extras = c.getExtras();
            if (extras == null) return null;
            extras.setClassLoader(Keystone.class.getClassLoader());
            Parcelable p = extras.getParcelable("binder");
            return p instanceof fengmi.hardware.BinderCursor.BinderParcelable
                    ? ((fengmi.hardware.BinderCursor.BinderParcelable) p).mBinder : null;
        } catch (Exception e) {
            Log.i(TAG, "no binder for \"" + name + "\": " + e);
            return null;
        }
    }

    /**
     * Whether this is a projector: the setup app writes the answer to "What are we installing on?" to
     * Settings.Global tvhome_device_type ("projector" or "tv"); before that, {@code fallback} (a keystone screen
     * found).
     */
    static boolean projectorMode(Context context, boolean fallback) {
        String kind = android.provider.Settings.Global.getString(context.getContentResolver(), "tvhome_device_type");
        if ("projector".equals(kind)) return true;
        if ("tv".equals(kind)) return false;
        return fallback;
    }

    static boolean available(Context context) {
        return read(context) != null;
    }

    /** The corners now (4 or 8 points), or null. */
    static Point[] read(Context context) {
        IBinder b = service(context);
        if (b == null) return null;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            b.transact(GET_SETS, data, reply, 0);
            reply.readException();
            Point[] points = reply.createTypedArray(Point.CREATOR);
            return points != null && points.length > 0 ? points : null;
        } catch (Exception e) {
            Log.w(TAG, "read failed", e);
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** The picture the corners are measured on (the keystone engine's 1080p plane, seen in its logs). */
    private static final int W = 1920, H = 1080;

    /**
     * Saved corners in the form setKeystoneSets wants. getKeystoneSets reports how far each corner has moved in
     * (top-left, top-right, bottom-left, bottom-right; no signs), but setKeystoneSets takes where each corner sits on
     * the 1920 x 1080 plane: sending the read values back unchanged put three corners off the screen and the engine
     * refused them ("updateTrapezoid CheckLimit error", 2026-12-05), so presets did nothing.
     */
    static Point[] toPositions(Point[] inset) {
        // Always 8 points: the service drops any other count without a word ("points size: 4", answers -1).
        Point[] out = new Point[Math.max(8, inset.length)];
        for (int i = 0; i < out.length; i++) {
            Point p = i < inset.length ? inset[i] : new Point(0, 0);
            int x = Math.abs(p.x), y = Math.abs(p.y);
            switch (i) {
                case 0: out[i] = new Point(x, y); break;               // top left
                case 1: out[i] = new Point(W - x, y); break;           // top right
                case 2: out[i] = new Point(x, H - y); break;           // bottom left
                case 3: out[i] = new Point(W - x, H - y); break;       // bottom right
                default: out[i] = new Point(p.x, p.y);
            }
        }
        return out;
    }

    /** Puts saved corners back (as read by {@link #read}); true when the service took them. */
    static boolean write(Context context, Point[] points) {
        IBinder b = service(context);
        if (b == null || points == null || points.length < 4) return false;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeTypedArray(toPositions(points), 0);
            b.transact(SET_SETS, data, reply, 0);
            reply.readException();
            int result = reply.readInt();
            // The service answers 0 even when the engine refuses the corners: check they are there now.
            Point[] now = read(context);
            boolean took = now != null && now.length >= 4;
            for (int i = 0; took && i < 4; i++) {
                took = Math.abs(now[i].x) == Math.abs(points[i].x) && Math.abs(now[i].y) == Math.abs(points[i].y);
            }
            Log.i(TAG, "corners set, result " + result + (took ? ", in place" : ", NOT taken: " + (now == null ? "?" : encode(now))));
            return took;
        } catch (Exception e) {
            Log.w(TAG, "write failed", e);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    static String encode(Point[] points) {
        StringBuilder s = new StringBuilder();
        for (Point p : points) {
            if (s.length() > 0) s.append(';');
            s.append(p.x).append(',').append(p.y);
        }
        return s.toString();
    }

    static Point[] decode(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] parts = s.split(";");
        Point[] out = new Point[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                String[] xy = parts[i].split(",");
                out[i] = new Point(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
            }
        } catch (Exception e) {
            return null;
        }
        return out;
    }
}
