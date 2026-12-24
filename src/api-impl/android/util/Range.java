// SPDX-License-Identifier: GPL-3.0-only
package android.util;

/** An immutable range of comparable values, both ends included (as android.util.Range). */
public final class Range<T extends Comparable<? super T>> {
	private final T lower;
	private final T upper;

	public Range(T lower, T upper) {
		if (lower == null || upper == null)
			throw new NullPointerException("lower and upper must not be null");
		if (lower.compareTo(upper) > 0)
			throw new IllegalArgumentException("lower must be less than or equal to upper");
		this.lower = lower;
		this.upper = upper;
	}

	public static <T extends Comparable<? super T>> Range<T> create(T lower, T upper) {
		return new Range<T>(lower, upper);
	}

	public T getLower() {
		return lower;
	}

	public T getUpper() {
		return upper;
	}

	public boolean contains(T value) {
		if (value == null)
			throw new NullPointerException("value must not be null");
		return value.compareTo(lower) >= 0 && value.compareTo(upper) <= 0;
	}

	public boolean contains(Range<T> range) {
		if (range == null)
			throw new NullPointerException("range must not be null");
		return range.lower.compareTo(lower) >= 0 && range.upper.compareTo(upper) <= 0;
	}

	public T clamp(T value) {
		if (value == null)
			throw new NullPointerException("value must not be null");
		if (value.compareTo(lower) < 0)
			return lower;
		if (value.compareTo(upper) > 0)
			return upper;
		return value;
	}

	public Range<T> intersect(Range<T> range) {
		if (range == null)
			throw new NullPointerException("range must not be null");
		T l = range.lower.compareTo(lower) > 0 ? range.lower : lower;
		T u = range.upper.compareTo(upper) < 0 ? range.upper : upper;
		return new Range<T>(l, u); // throws when they do not overlap, as on Android
	}

	public Range<T> intersect(T lower, T upper) {
		return intersect(new Range<T>(lower, upper));
	}

	public Range<T> extend(Range<T> range) {
		if (range == null)
			throw new NullPointerException("range must not be null");
		T l = range.lower.compareTo(lower) < 0 ? range.lower : lower;
		T u = range.upper.compareTo(upper) > 0 ? range.upper : upper;
		return new Range<T>(l, u);
	}

	public Range<T> extend(T lower, T upper) {
		return extend(new Range<T>(lower, upper));
	}

	public Range<T> extend(T value) {
		return extend(new Range<T>(value, value));
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj)
			return true;
		if (!(obj instanceof Range))
			return false;
		Range<?> other = (Range<?>)obj;
		return lower.equals(other.lower) && upper.equals(other.upper);
	}

	@Override
	public int hashCode() {
		return lower.hashCode() * 31 + upper.hashCode();
	}

	@Override
	public String toString() {
		return "[" + lower + ", " + upper + "]";
	}
}
