package android.net;

public class NetworkRequest {

	// static as in Android: apps construct it with a no-argument constructor
	public static class Builder {

		public NetworkRequest build() {
			return new NetworkRequest();
		}

		public Builder addCapability(int capability) {
			return this;
		}

		public Builder removeCapability(int capability) {
			return this;
		}

		public Builder addTransportType(int transportType) {
			return this;
		}

		public Builder removeTransportType(int transportType) {
			return this;
		}
	}
}
