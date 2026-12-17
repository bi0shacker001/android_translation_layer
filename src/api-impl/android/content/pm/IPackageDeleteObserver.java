package android.content.pm;

/** @hide */
public interface IPackageDeleteObserver {
	void packageDeleted(String packageName, int returnCode);
}
