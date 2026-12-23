package android.os;

import java.util.Arrays;

/**
 * The set of apps (uid, and optionally package name) that a piece of work is done for.
 * ATL keeps the list so that code which builds, compares and parcels a WorkSource works
 * (for example microG's location manager, tracker #1019 P20a); nothing is accounted against it.
 */
public class WorkSource implements Parcelable {
	private int mNum;
	private int[] mUids = new int[0];
	private String[] mNames;

	public WorkSource() {}

	public WorkSource(WorkSource orig) {
		if (orig != null)
			set(orig);
	}

	/** @hide */
	public WorkSource(int uid) {
		add(uid);
	}

	/** @hide */
	public WorkSource(int uid, String packageName) {
		add(uid, packageName);
	}

	WorkSource(Parcel in) {
		mNum = in.readInt();
		mUids = in.createIntArray();
		mNames = in.createStringArray();
		if (mUids == null)
			mUids = new int[0];
		if (mNum > mUids.length)
			mNum = mUids.length;
	}

	public int size() {
		return mNum;
	}

	/** @hide */
	public int get(int index) {
		return getUid(index);
	}

	/** @hide */
	public int getUid(int index) {
		return mUids[index];
	}

	/** @hide */
	public String getName(int index) {
		return mNames != null ? mNames[index] : null;
	}

	/** @hide */
	public String getPackageName(int index) {
		return getName(index);
	}

	public boolean isEmpty() {
		return mNum == 0;
	}

	public void clear() {
		mNum = 0;
	}

	/** @hide */
	public boolean add(int uid) {
		return add(uid, null);
	}

	/** @hide */
	public boolean add(int uid, String name) {
		for (int i = 0; i < mNum; i++)
			if (mUids[i] == uid && equal(getName(i), name))
				return false;
		if (name != null && mNames == null)
			mNames = new String[mUids.length];
		if (mNum == mUids.length) {
			int n = Math.max(4, mNum * 2);
			mUids = Arrays.copyOf(mUids, n);
			if (mNames != null)
				mNames = Arrays.copyOf(mNames, n);
		}
		mUids[mNum] = uid;
		if (mNames != null)
			mNames[mNum] = name;
		mNum++;
		return true;
	}

	public boolean add(WorkSource other) {
		boolean changed = false;
		if (other != null)
			for (int i = 0; i < other.mNum; i++)
				changed |= add(other.mUids[i], other.getName(i));
		return changed;
	}

	public void set(WorkSource other) {
		if (other == null) {
			mNum = 0;
			return;
		}
		mNum = other.mNum;
		mUids = Arrays.copyOf(other.mUids, Math.max(other.mUids.length, 1));
		mNames = other.mNames != null ? Arrays.copyOf(other.mNames, mUids.length) : null;
	}

	/** @hide */
	public void set(int uid) {
		mNum = 0;
		add(uid);
	}

	public boolean remove(WorkSource other) {
		if (other == null)
			return false;
		boolean changed = false;
		for (int i = mNum - 1; i >= 0; i--) {
			for (int j = 0; j < other.mNum; j++) {
				if (mUids[i] == other.mUids[j] && equal(getName(i), other.getName(j))) {
					System.arraycopy(mUids, i + 1, mUids, i, mNum - i - 1);
					if (mNames != null)
						System.arraycopy(mNames, i + 1, mNames, i, mNum - i - 1);
					mNum--;
					changed = true;
					break;
				}
			}
		}
		return changed;
	}

	public boolean diff(WorkSource other) {
		return !equals(other);
	}

	private static boolean equal(String a, String b) {
		return a == null ? b == null : a.equals(b);
	}

	@Override
	public boolean equals(Object o) {
		if (!(o instanceof WorkSource))
			return false;
		WorkSource other = (WorkSource)o;
		if (other.mNum != mNum)
			return false;
		for (int i = 0; i < mNum; i++)
			if (mUids[i] != other.mUids[i] || !equal(getName(i), other.getName(i)))
				return false;
		return true;
	}

	@Override
	public int hashCode() {
		int h = 0;
		for (int i = 0; i < mNum; i++) {
			h = 31 * h + mUids[i];
			String n = getName(i);
			h = 31 * h + (n == null ? 0 : n.hashCode());
		}
		return h;
	}

	@Override
	public String toString() {
		StringBuilder b = new StringBuilder("WorkSource{");
		for (int i = 0; i < mNum; i++) {
			if (i > 0)
				b.append(", ");
			b.append(mUids[i]);
			if (getName(i) != null)
				b.append(' ').append(getName(i));
		}
		return b.append('}').toString();
	}

	@Override
	public int describeContents() {
		return 0;
	}

	@Override
	public void writeToParcel(Parcel dest, int flags) {
		dest.writeInt(mNum);
		dest.writeIntArray(Arrays.copyOf(mUids, mNum));
		dest.writeStringArray(mNames != null ? Arrays.copyOf(mNames, mNum) : null);
	}

	public static final Parcelable.Creator<WorkSource> CREATOR = new Parcelable.Creator<WorkSource>() {
		@Override
		public WorkSource createFromParcel(Parcel in) {
			return new WorkSource(in);
		}

		@Override
		public WorkSource[] newArray(int size) {
			return new WorkSource[size];
		}
	};
}
