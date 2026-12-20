package android.view.animation;

import android.content.Context;
import android.content.res.XmlResourceParser;
import org.xmlpull.v1.XmlPullParser;

public class AnimationUtils {
	public static Animation loadAnimation(Context context, int dummy) { return new Animation(); }

	public static long currentAnimationTimeMillis() {
		return System.currentTimeMillis();
	}

	/**
	 * Reads an interpolator resource. Never returns null: apps call getInterpolation() on the
	 * result without checking, so an unknown or unreadable resource gives a linear interpolator.
	 */
	public static Interpolator loadInterpolator(Context context, int id) {
		try {
			XmlResourceParser parser = context.getResources().getXml(id);
			try {
				int type;
				do {
					type = parser.next();
				} while (type != XmlPullParser.START_TAG && type != XmlPullParser.END_DOCUMENT);
				if (type == XmlPullParser.START_TAG) {
					Interpolator interpolator = interpolatorFromTag(parser);
					if (interpolator != null)
						return interpolator;
				}
			} finally {
				parser.close();
			}
		} catch (Exception e) {
			// fall through to the linear default
		}
		return new LinearInterpolator();
	}

	private static float floatAttribute(XmlResourceParser parser, String name, float fallback) {
		for (int i = 0; i < parser.getAttributeCount(); i++) {
			if (name.equals(parser.getAttributeName(i))) {
				try {
					return Float.parseFloat(parser.getAttributeValue(i));
				} catch (NumberFormatException e) {
					return fallback;
				}
			}
		}
		return fallback;
	}

	private static Interpolator interpolatorFromTag(XmlResourceParser parser) {
		switch (parser.getName()) {
			case "linearInterpolator":
				return new LinearInterpolator();
			case "accelerateInterpolator":
				return new AccelerateInterpolator(floatAttribute(parser, "factor", 1.0f));
			case "decelerateInterpolator":
				return new DecelerateInterpolator(floatAttribute(parser, "factor", 1.0f));
			case "accelerateDecelerateInterpolator":
				return new AccelerateDecelerateInterpolator();
			case "anticipateInterpolator":
				return new AnticipateInterpolator(floatAttribute(parser, "tension", 2.0f));
			case "overshootInterpolator":
				return new OvershootInterpolator(floatAttribute(parser, "tension", 2.0f));
			case "cycleInterpolator":
				return new CycleInterpolator(floatAttribute(parser, "cycles", 1.0f));
			case "pathInterpolator":
				// Only the cubic form (controlX1, controlY1, controlX2, controlY2) is read; the
				// quadratic and pathData forms are answered with the common fast-out-slow-in curve.
				if (Float.isNaN(floatAttribute(parser, "controlX2", Float.NaN)))
					return new PathInterpolator(0.4f, 0f, 0.2f, 1f);
				return new PathInterpolator(floatAttribute(parser, "controlX1", 0f), floatAttribute(parser, "controlY1", 0f),
				                            floatAttribute(parser, "controlX2", 1f), floatAttribute(parser, "controlY2", 1f));
			default:
				return null;
		}
	}
}
