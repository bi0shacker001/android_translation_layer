# ATL sensors and the VirtualSensors D-Bus interface

Spec for tracker #1019, piece P10. Code: `sensor_backend.{c,h}`, `sensor_proxy.{c,h}`,
`virtual_sensors_dbus.c`, `../location/mock.c`, `src/api-impl/android/hardware/Sensor*.java`.
Introspection XML: `com.oniimediaworks.rainbow.Android1.VirtualSensors.xml`. Version 1.

## What Android apps see

Four base sensors feed every Android sensor type ATL lists:

| Base | Unit | Sources, best first |
|---|---|---|
| accelerometer | m/s², device frame, +9.81 on Y held upright | raw IIO accelerometer in sysfs; iio-sensor-proxy orientation (one of six vectors); virtual |
| light | lux (iio-sensor-proxy's "vendor" unit is passed through) | iio-sensor-proxy; virtual |
| proximity | cm, 0 near, 5 far | iio-sensor-proxy; virtual |
| compass | degrees clockwise from north | iio-sensor-proxy (`/net/hadess/SensorProxy/Compass`); virtual |

Android types listed, and what they come from:

| Android type | Needs | How |
|---|---|---|
| `TYPE_ACCELEROMETER` | accelerometer | as read |
| `TYPE_GRAVITY`, `TYPE_LINEAR_ACCELERATION` | accelerometer | low-pass filter (α 0.8) and the remainder |
| `TYPE_GAME_ROTATION_VECTOR` | accelerometer | tilt only; north is wherever the device faces |
| `TYPE_ORIENTATION` (deprecated) | accelerometer, compass if present | azimuth, pitch, roll in degrees |
| `TYPE_ROTATION_VECTOR`, `TYPE_GEOMAGNETIC_ROTATION_VECTOR` | accelerometer and compass | tilt plus heading; values[4] = 10° heading accuracy |
| `TYPE_MAGNETIC_FIELD`, `_UNCALIBRATED` | accelerometer and compass | a 20 µT horizontal, 40 µT down field turned into device coordinates, so `getRotationMatrix()` gives the right heading |
| `TYPE_LIGHT`, `TYPE_PROXIMITY` | light, proximity | as read, reported on change |

Not listed (`getDefaultSensor()` returns null, as on a phone without them): gyroscope,
pressure, temperature, humidity, step detector and counter, significant motion, heart rate
and the other newer types. Linux has no source for them that ATL can read today.

All sensors are non-wake-up. Events go to the listener on ATL's UI thread, or through the
`Handler` given to `registerListener`. Timestamps use `SystemClock.elapsedRealtimeNanos()`.

## When virtual sensors are on

- Auto (default): only on a machine with no real sensor at all (no IIO accelerometer and
  iio-sensor-proxy offering nothing), which means a desktop. Then all four are virtual. A
  laptop with a real accelerometer but no compass gets no virtual compass.
- `ATL_VIRTUAL_SENSORS=1`: all four virtual, even where real ones exist (testing).
- `ATL_VIRTUAL_SENSORS=0`: never.

Virtual defaults: upright ("normal", like a monitor), 300 lux, far, heading 0.

Other environment: `ATL_SENSOR_PROXY_BUS=system|session|none` (default system),
`ATL_IIO_SYSFS_DIR` (default `/sys/bus/iio/devices`).

## The D-Bus interface

Every ATL app process exports, on the **session bus**, through the name it already owns
(its app id, which P1 makes `<package>` in personal and `<package>.p_<id>` elsewhere):

- object `/com/oniimediaworks/rainbow/Android1/VirtualSensors`
- interface `com.oniimediaworks.rainbow.Android1.VirtualSensors`

The controls overlay (P14) and test scripts drive it. Methods change only base sensors whose
source is virtual; the mock location methods work whatever the sources are.

| Member | Arguments | Effect |
|---|---|---|
| `SetOrientation` | `s` | `normal`, `bottom-up`, `left-up`, `right-up`, `face-up`, `face-down`. Anything else: `InvalidArgs`. |
| `SetTilt` | `d pitch, d roll` (degrees, clamped to ±180) | Tilts from the orientation: positive pitch raises the top edge (about the device X axis), positive roll raises the right edge (about Y). |
| `Shake` | `d seconds` (0 to 10) | Adds a 7 Hz / 5 Hz shake of about 12 and 6 m/s² on X and Y for that long. |
| `SetLight` | `d lux` | Light level (negative becomes 0). |
| `SetProximity` | `b near` | Near reads 0 cm, far 5 cm. |
| `SetHeading` | `d degrees` | Compass heading, wrapped to 0–360. |
| `SetMockLocation` | `d lat, d lon, d alt, d accuracy` | Location requests get this once a second instead of the real location (accuracy ≤ 0 means 5 m). |
| `ClearMockLocation` | | Back to the real location. |
| `Reset` | | Virtual sensors back to their defaults (the mock location stays). |
| `Version` | property `u` | 1 |
| `Sources` | property `a{ss}` | `accelerometer`, `light`, `proximity`, `compass` → `iio`, `iio-sensor-proxy`, `virtual` or `none` |
| `Orientation` | property `s` | The virtual orientation |

Example: `gdbus call --session --dest org.example.game --object-path /com/oniimediaworks/rainbow/Android1/VirtualSensors --method com.oniimediaworks.rainbow.Android1.VirtualSensors.Shake 1.5`

## Mock location

Per process, so per Android profile. First match wins:
1. `ATL_MOCK_LOCATION="lat,lon[,alt[,accuracy]]"` for one run;
2. the file `<profile base>/_sensors_/mock_location` holding the same text (the profile base
   is `$ANDROID_APP_DATA_DIR`, which P1 points at the profile; see `doc/Profiles.md`);
3. `SetMockLocation` over D-Bus, at any time.

Delivery to apps goes through `atl_mock_location_start()` in `location/mock.c`, hooked from
`LocationManager`'s request path (see #1019 for where that hook lives).

## In-process control

`android.hardware.SensorManager.AtlVirtualSensors` (hidden, ATL only) has the same calls as
static methods plus `source(int base)`; the probe app uses it through reflection.
