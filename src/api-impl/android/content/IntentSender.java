package android.content;

import android.app.PendingIntent;
import android.os.Bundle;
import android.os.Handler;

/**
 * A description of an Intent to be sent later, backed by a {@link PendingIntent}. Only
 * {@link PendingIntent#getIntentSender()} makes one, so every sender really delivers its intent.
 */
public class IntentSender {
	public static class SendIntentException extends Exception {
		public SendIntentException() {}

		public SendIntentException(String name) {
			super(name);
		}

		public SendIntentException(Exception cause) {
			super(cause);
		}
	}

	/** Callback when an {@link #sendIntent} call has been dispatched. */
	public interface OnFinished {
		void onSendFinished(IntentSender sender, Intent intent, int resultCode, String resultData, Bundle resultExtras);
	}

	private final PendingIntent pendingIntent;

	/** @hide */
	public IntentSender(PendingIntent pendingIntent) {
		this.pendingIntent = pendingIntent;
	}

	public void sendIntent(Context context, int code, Intent intent, OnFinished onFinished, Handler handler) throws SendIntentException {
		sendIntent(context, code, intent, onFinished, handler, null);
	}

	/**
	 * Sends the intent through its PendingIntent. {@code onFinished} runs after the intent was
	 * dispatched (ATL has no separate receiver result to wait for), on {@code handler} if given.
	 */
	public void sendIntent(Context context, int code, Intent intent, OnFinished onFinished, Handler handler, String requiredPermission)
	    throws SendIntentException {
		if (pendingIntent == null)
			throw new SendIntentException("No PendingIntent behind this IntentSender");
		try {
			pendingIntent.send(context, code, intent);
		} catch (RuntimeException e) {
			throw new SendIntentException(e);
		}
		if (onFinished != null) {
			Runnable done = new Runnable() {
				@Override
				public void run() {
					onFinished.onSendFinished(IntentSender.this, intent, code, null, null);
				}
			};
			if (handler != null)
				handler.post(done);
			else
				done.run();
		}
	}

	public String getCreatorPackage() {
		return pendingIntent == null ? null : pendingIntent.getCreatorPackage();
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof IntentSender && java.util.Objects.equals(pendingIntent, ((IntentSender)other).pendingIntent);
	}

	@Override
	public int hashCode() {
		return pendingIntent == null ? 0 : pendingIntent.hashCode();
	}
}
