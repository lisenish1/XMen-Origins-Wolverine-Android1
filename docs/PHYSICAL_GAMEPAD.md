# Physical gamepad input

The Android activity forwards physical Bluetooth/USB controller events to the
same native input entry points used by the on-screen controls:

- nativeButton(mask, down) for face buttons, shoulders, stick clicks, Start/Back
  and the D-pad.
- nativeStick(0, x, y) and nativeStick(1, x, y) for left and right sticks.
- nativeTrigger(0, value) and nativeTrigger(1, value) for LT and RT.

The bridge handles Android KeyEvent and joystick MotionEvent input at the
activity dispatch layer. It accepts gamepad, joystick and D-pad sources, plus
non-alphabetic HID keyboard-mode pads that advertise the standard A button.
Analog Y is inverted to match the existing touch-stick coordinate convention.
Trigger axes are normalized using their advertised Android motion ranges.

## Default mapping

| Android control | Game input |
|---|---|
| D-pad / hat | D-pad |
| A / B / X / Y | A / B / X / Y |
| L1 / R1 | LB / RB |
| L2 / R2 or trigger axes | LT / RT |
| Start / Select | Start / Back |
| L3 / R3 | L3 / R3 |
| Left stick | Left stick |
| Right stick (RX/RY, or Z/RZ fallback) | Right stick |

The gamepad-java-compile-check workflow checks that the Android Java layer
compiles. A complete APK build still requires the locally generated ReXGlue
guest sources and build dependencies described in the main README; those are
not included because they are generated from a user's own game dump.
