// SPDX-License-Identifier: GPL-3.0-only
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

public final class NetworkCallbackApiTest {
	public static void main(String[] args) {
		// Apps compiled against Android use the static nested classes' no-argument constructors.
		NetworkRequest request = new NetworkRequest.Builder().addCapability(12).addTransportType(1).removeCapability(13).build();
		check(request != null, "NetworkRequest.Builder did not build");
		check(new NetworkCapabilities().addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
		              .hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
		      "validated capability is not usable");
		int[] seen = new int[1];
		ConnectivityManager.NetworkCallback counting = new ConnectivityManager.NetworkCallback() {
			@Override
			public void onAvailable(Network network) {
				seen[0]++;
			}
		};
		// A callback that is not registered must not be called.
		counting.dispatchAvailable();
		check(seen[0] == 0, "unregistered callback was called");
		System.out.println("ConnectivityManager callback API passed");
	}

	private static void check(boolean passed, String message) {
		if (!passed) {
			throw new AssertionError(message);
		}
	}
}
