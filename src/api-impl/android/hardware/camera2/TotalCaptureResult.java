// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class TotalCaptureResult extends CaptureResult {
	/** @hide */
	public TotalCaptureResult(CaptureRequest request, Map<String, Object> values, int sequenceId, long frameNumber) {
		super(request, values, sequenceId, frameNumber);
	}

	public List<CaptureResult> getPartialResults() {
		return Collections.emptyList();
	}

	public Map<String, CaptureResult> getPhysicalCameraResults() {
		return Collections.emptyMap();
	}
}
