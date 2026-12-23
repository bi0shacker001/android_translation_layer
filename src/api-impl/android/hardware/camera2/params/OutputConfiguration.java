// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.params;

import android.util.Size;
import android.view.Surface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OutputConfiguration {
	public static final int SURFACE_GROUP_ID_NONE = -1;

	private final ArrayList<Surface> surfaces = new ArrayList<Surface>();
	private final int surfaceGroupId;
	private final Size deferredSize;

	public OutputConfiguration(Surface surface) {
		this(SURFACE_GROUP_ID_NONE, surface);
	}

	public OutputConfiguration(int surfaceGroupId, Surface surface) {
		if (surface == null)
			throw new IllegalArgumentException("Surface must not be null");
		this.surfaceGroupId = surfaceGroupId;
		this.deferredSize = null;
		surfaces.add(surface);
	}

	public <T> OutputConfiguration(Size surfaceSize, Class<T> klass) {
		this.surfaceGroupId = SURFACE_GROUP_ID_NONE;
		this.deferredSize = surfaceSize;
	}

	public OutputConfiguration(OutputConfiguration other) {
		this.surfaceGroupId = other.surfaceGroupId;
		this.deferredSize = other.deferredSize;
		surfaces.addAll(other.surfaces);
	}

	public void enableSurfaceSharing() {}

	public void setPhysicalCameraId(String physicalCameraId) {}

	public void addSurface(Surface surface) {
		if (surface == null)
			throw new IllegalArgumentException("Surface must not be null");
		if (!surfaces.contains(surface))
			surfaces.add(surface);
	}

	public void removeSurface(Surface surface) {
		surfaces.remove(surface);
	}

	public int getMaxSharedSurfaceCount() {
		return 1;
	}

	public Surface getSurface() {
		return surfaces.isEmpty() ? null : surfaces.get(0);
	}

	public List<Surface> getSurfaces() {
		return Collections.unmodifiableList(surfaces);
	}

	public int getSurfaceGroupId() {
		return surfaceGroupId;
	}

	public void setDynamicRangeProfile(long profile) {}

	public void setStreamUseCase(long streamUseCase) {}

	public void setTimestampBase(int timestampBase) {}

	public void setMirrorMode(int mirrorMode) {}
}
