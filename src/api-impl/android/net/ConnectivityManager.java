package android.net;

import android.atl.annotation.Export;
import android.os.Handler;

class ProxyInfo {}

public class ConnectivityManager {

	// static as in Android: apps construct it with a no-argument constructor
	public static class NetworkCallback {
		private volatile boolean registered;
		private long handlerId; // guarded by this

		public NetworkCallback() {}

		public NetworkCallback(int flags) {}

		@Export
		public void onAvailable(Network network) {}

		@Export
		public void onLost(Network network) {}

		// called from native code: apps dereference the Network (getClass, hashCode, ...), so never pass null
		@Export
		public void dispatchAvailable() {
			if (registered)
				onAvailable(new Network());
		}

		@Export
		public void dispatchLost() {
			if (registered)
				onLost(new Network());
		}
	}

	public NetworkInfo getNetworkInfo(int networkType) {
		return new NetworkInfo(nativeGetNetworkAvailable());
	}

	public NetworkInfo getNetworkInfo(Network network) {
		// as in getActiveNetworkInfo, a null network means there is none to report on
		return network == null ? null : getActiveNetworkInfo();
	}

	public NetworkInfo getActiveNetworkInfo() {
		return new NetworkInfo(nativeGetNetworkAvailable());
	}

	// returns the native signal handler id; the native side holds a reference to the callback until it is unregistered
	private native long nativeRegisterNetworkCallback(NetworkRequest request, NetworkCallback callback);

	private native void nativeUnregisterNetworkCallback(long handlerId);

	public void registerNetworkCallback(NetworkRequest request, NetworkCallback callback) {
		synchronized (callback) {
			if (callback.registered)
				throw new IllegalArgumentException("NetworkCallback was already registered");
			callback.handlerId = nativeRegisterNetworkCallback(request, callback);
			callback.registered = true;
		}
		// Android reports a network that is already up as soon as the callback is registered
		if (nativeGetNetworkAvailable())
			callback.dispatchAvailable();
	}

	public void registerNetworkCallback(NetworkRequest request, NetworkCallback callback, Handler handler) {
		registerNetworkCallback(request, callback);
	}

	public void unregisterNetworkCallback(NetworkCallback callback) {
		synchronized (callback) {
			if (!callback.registered)
				throw new IllegalArgumentException("NetworkCallback was not registered");
			callback.registered = false;
			nativeUnregisterNetworkCallback(callback.handlerId);
			callback.handlerId = 0;
		}
	}

	public native boolean isActiveNetworkMetered();

	protected native boolean nativeGetNetworkAvailable();

	public NetworkInfo[] getAllNetworkInfo() {
		return new NetworkInfo[] {getActiveNetworkInfo()};
	}

	public Network getActiveNetwork() {
		return new Network();
	}

	public Network[] getAllNetworks() {
		return new Network[] {getActiveNetwork()};
	}

	public NetworkCapabilities getNetworkCapabilities(Network network) {
		// as in getActiveNetworkInfo, a null network means there is none to report on
		if (network == null || !nativeGetNetworkAvailable())
			return null;

		NetworkCapabilities capabilities = new NetworkCapabilities();
		capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
		// store clients check these before they load anything
		capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
		capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
		capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING);
		capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED);

		if (!isActiveNetworkMetered())
			capabilities.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);

		capabilities.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);

		return capabilities;
	}

	public void registerDefaultNetworkCallback(NetworkCallback cb, Handler hdl) {
		registerNetworkCallback(null, cb);
	}

	public void registerDefaultNetworkCallback(NetworkCallback cb) {
		registerNetworkCallback(null, cb);
	}

	public ProxyInfo getDefaultProxy() { return null; }

	public LinkProperties getLinkProperties(Network network) { return null; }
}
