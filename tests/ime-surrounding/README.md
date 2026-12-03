# GTK IME surrounding-text regression

Build the ATL base and topic revisions with the same dependencies in the
declared GitHub build environment. Package this directory's manifest and Java
source as a synthetic APK using the Android SDK on that infrastructure. Launch
`org/atltest/surrounding/SurroundingActivity` with ATL in a disposable Wayland
session whose compositor advertises `zwp_text_input_manager_v3`. Set
`GDK_BACKEND=wayland` and `GTK_IM_MODULE=wayland`.

Enable Wayland client protocol logging with `WAYLAND_DEBUG=client` and click
the fixture button. The button registers an explicit input connection with
ATL's GTK bridge. The editor reports `A🙂` before the cursor and `éZ` after it.
Check the first published state carrying this text, or repeat after a compositor
input-method state update if GTK requests surrounding text later.

- The outgoing `zwp_text_input_v3.set_surrounding_text` must carry bytes
  `41 f0 9f 99 82 c3 a9 5a` with cursor and anchor both equal to **5**.
- A missing update or six modified UTF-8 bytes for U+1F642 fails the check.
- For an ASCII control, build the fixture with `AB` before the cursor and
  `CD` after it. Expect `ABCD` with both offsets equal to **2**.

Capture only this synthetic session's protocol trace. This check exercises
surrounding-text retrieval through GTK. It requires a runtime Wayland session
in addition to a successful build.
