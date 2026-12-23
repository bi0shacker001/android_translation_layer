package android.os;

import java.io.FileDescriptor;

public interface IBinder {
	int FIRST_CALL_TRANSACTION = 0x00000001;
	int LAST_CALL_TRANSACTION = 0x00ffffff;
	int PING_TRANSACTION = ('_' << 24) | ('P' << 16) | ('N' << 8) | 'G';
	int DUMP_TRANSACTION = ('_' << 24) | ('D' << 16) | ('M' << 8) | 'P';
	int INTERFACE_TRANSACTION = ('_' << 24) | ('N' << 16) | ('T' << 8) | 'F';
	int FLAG_ONEWAY = 0x00000001;

	public interface DeathRecipient {
		public void binderDied();
	}

	public IInterface queryLocalInterface(String descriptor);

	public boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException;

	public String getInterfaceDescriptor();

	// Every binder in ATL lives in the app's own process, so it is alive as long as the caller is
	// and never delivers binderDied. Google's client libraries call these on service binders
	// (tracker #1019 P20a).
	default boolean pingBinder() {
		return true;
	}

	default boolean isBinderAlive() {
		return true;
	}

	default void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException {}

	default boolean unlinkToDeath(DeathRecipient recipient, int flags) {
		return true;
	}

	default void dump(FileDescriptor fd, String[] args) throws RemoteException {}

	default void dumpAsync(FileDescriptor fd, String[] args) throws RemoteException {}
}
