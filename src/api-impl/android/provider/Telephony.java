package android.provider;

public class Telephony {

	public static class Sms {
		/** There is no SMS stack: no app is the default SMS app. */
		public static String getDefaultSmsPackage(android.content.Context context) {
			return null;
		}
	}
}
