package fengmi.hardware;

import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;

/**
 * Same name and wire format as the class Fengmi's system (com.fengmi.platform) puts in the extras of its binder
 * cursor, so the bundle can be read here: it carries one IBinder. Used by Keystone for the keystone presets.
 */
public final class BinderCursor {
    private BinderCursor() {
    }

    public static final class BinderParcelable implements Parcelable {
        public final IBinder mBinder;

        BinderParcelable(Parcel in) {
            mBinder = in.readStrongBinder();
        }

        @Override
        public int describeContents() {
            return 0;
        }

        @Override
        public void writeToParcel(Parcel out, int flags) {
            out.writeStrongBinder(mBinder);
        }

        public static final Creator<BinderParcelable> CREATOR = new Creator<BinderParcelable>() {
            @Override
            public BinderParcelable createFromParcel(Parcel in) {
                return new BinderParcelable(in);
            }

            @Override
            public BinderParcelable[] newArray(int n) {
                return new BinderParcelable[n];
            }
        };
    }
}
