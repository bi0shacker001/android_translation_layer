package android.view.animation;

public class AnticipateInterpolator extends BaseInterpolator {

	private final float tension;

	public AnticipateInterpolator() {
		this(2.0f);
	}

	public AnticipateInterpolator(float tension) {
		this.tension = tension;
	}

	@Override
	public float getInterpolation(float t) {
		return t * t * ((tension + 1) * t - tension);
	}
}
