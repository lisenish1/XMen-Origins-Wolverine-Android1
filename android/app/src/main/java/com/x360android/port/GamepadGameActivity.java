package com.x360android.port;

import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Runtime wrapper for the stock GameActivity. It forwards physical Android
 * gamepad events into the same JNI input methods used by the touch overlay.
 * The touch HUD is hidden so the game is controller-only on screen.
 */
public class GamepadGameActivity extends GameActivity {
    private static final int UP = TouchControllerView.UP;
    private static final int DOWN = TouchControllerView.DOWN;
    private static final int LEFT = TouchControllerView.LEFT;
    private static final int RIGHT = TouchControllerView.RIGHT;
    private static final int START = TouchControllerView.START;
    private static final int BACK = TouchControllerView.BACK;
    private static final int L3 = TouchControllerView.L3;
    private static final int R3 = TouchControllerView.R3;
    private static final int LB = TouchControllerView.LB;
    private static final int RB = TouchControllerView.RB;
    private static final int A = TouchControllerView.A;
    private static final int B = TouchControllerView.B;
    private static final int X = TouchControllerView.X;
    private static final int Y = TouchControllerView.Y;

    private static Method nativeButton;
    private static Method nativeStick;
    private static Method nativeTrigger;

    static {
        try {
            nativeButton = GameActivity.class.getDeclaredMethod(
                    "nativeButton", int.class, boolean.class);
            nativeStick = GameActivity.class.getDeclaredMethod(
                    "nativeStick", int.class, float.class, float.class);
            nativeTrigger = GameActivity.class.getDeclaredMethod(
                    "nativeTrigger", int.class, float.class);
            nativeButton.setAccessible(true);
            nativeStick.setAccessible(true);
            nativeTrigger.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class PadState {
        int keyMask;
        int hatMask;
        float lx, ly, rx, ry;
        float lt, rt;
        boolean ltKey, rtKey;
    }

    private final Map<Integer, PadState> pads = new HashMap<>();
    private final Handler inputHandler = new Handler(Looper.getMainLooper());
    private InputManager inputManager;
    private boolean listenerRegistered;
    private int lastButtonMask;

    // The stock activity reveals its touch controls after shader preparation.
    // Keep those views GONE while this controller-only activity is running.
    private final Runnable hideTouchHud = new Runnable() {
        @Override public void run() {
            hideViewField("overlay");
            hideViewField("controlsPill");
            hideEditorToolbar();
            inputHandler.postDelayed(this, 200);
        }
    };

    private final InputManager.InputDeviceListener deviceListener =
            new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { }
        @Override public void onInputDeviceChanged(int id) { }
        @Override public void onInputDeviceRemoved(int id) {
            pads.remove(id);
            syncButtons();
            syncAnalog();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        inputManager = (InputManager) getSystemService(INPUT_SERVICE);
        startHidingTouchHud();
        registerPadListener();
    }

    @Override
    protected void onResume() {
        super.onResume();
        startHidingTouchHud();
        registerPadListener();
    }

    @Override
    protected void onPause() {
        inputHandler.removeCallbacks(hideTouchHud);
        clearPadState();
        unregisterPadListener();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        inputHandler.removeCallbacks(hideTouchHud);
        unregisterPadListener();
        super.onDestroy();
    }

    private void startHidingTouchHud() {
        inputHandler.removeCallbacks(hideTouchHud);
        inputHandler.post(hideTouchHud);
    }

    private void hideViewField(String name) {
        try {
            Field field = GameActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(this);
            if (value instanceof View) {
                View view = (View) value;
                if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    private void hideEditorToolbar() {
        try {
            Field field = GameActivity.class.getDeclaredField("editorHelper");
            field.setAccessible(true);
            Object helper = field.get(this);
            if (helper == null) return;
            Method getToolbar = helper.getClass().getMethod("getToolbarView");
            Object value = getToolbar.invoke(helper);
            if (value instanceof View) {
                View view = (View) value;
                if (view.getVisibility() != View.GONE) view.setVisibility(View.GONE);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
    }

    private void registerPadListener() {
        if (inputManager != null && !listenerRegistered) {
            inputManager.registerInputDeviceListener(deviceListener, inputHandler);
            listenerRegistered = true;
        }
    }

    private void unregisterPadListener() {
        if (inputManager != null && listenerRegistered) {
            inputManager.unregisterInputDeviceListener(deviceListener);
            listenerRegistered = false;
        }
    }

    private boolean isPhysicalGamepad(int deviceId, int source) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (device == null || device.isVirtual()) return false;
        int sources = device.getSources() | source;
        if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (sources & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD) {
            return true;
        }
        if ((sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                && device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            boolean[] hasA = device.hasKeys(new int[]{KeyEvent.KEYCODE_BUTTON_A});
            return hasA.length > 0 && hasA[0];
        }
        return false;
    }

    private PadState stateFor(int deviceId) {
        PadState s = pads.get(deviceId);
        if (s == null) {
            s = new PadState();
            pads.put(deviceId, s);
        }
        return s;
    }

    private int buttonMask(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_1: return A;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_2: return B;
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_3: return X;
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_4: return Y;
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_5: return LB;
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_6: return RB;
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_10:
            case KeyEvent.KEYCODE_MENU: return START;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BUTTON_9:
            case KeyEvent.KEYCODE_BACK: return BACK;
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
            case KeyEvent.KEYCODE_BUTTON_11: return L3;
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
            case KeyEvent.KEYCODE_BUTTON_12: return R3;
            default: return 0;
        }
    }

    private boolean isGamepadKey(int code) {
        return buttonMask(code) != 0
                || code == KeyEvent.KEYCODE_BUTTON_L2
                || code == KeyEvent.KEYCODE_BUTTON_R2
                || code == KeyEvent.KEYCODE_BUTTON_MODE;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (isPhysicalGamepad(event.getDeviceId(), event.getSource())
                && isGamepadKey(event.getKeyCode())) {
            PadState s = stateFor(event.getDeviceId());
            int mask = buttonMask(event.getKeyCode());
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (mask != 0) {
                if (down) s.keyMask |= mask;
                else if (event.getAction() == KeyEvent.ACTION_UP) s.keyMask &= ~mask;
                syncButtons();
            } else if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_L2) {
                s.ltKey = down;
                syncTriggers();
            } else if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_R2) {
                s.rtKey = down;
                syncTriggers();
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    || event.getAction() == KeyEvent.ACTION_UP) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (isPhysicalGamepad(event.getDeviceId(), event.getSource())
                && event.getAction() == MotionEvent.ACTION_MOVE) {
            PadState s = stateFor(event.getDeviceId());
            InputDevice device = InputDevice.getDevice(event.getDeviceId());

            s.lx = stickAxis(device, event, MotionEvent.AXIS_X, 0f);
            s.ly = -stickAxis(device, event, MotionEvent.AXIS_Y, 0f);

            int rightX = hasAxis(device, MotionEvent.AXIS_RX, event.getSource())
                    ? MotionEvent.AXIS_RX : MotionEvent.AXIS_Z;
            int rightY = hasAxis(device, MotionEvent.AXIS_RY, event.getSource())
                    ? MotionEvent.AXIS_RY : MotionEvent.AXIS_RZ;
            s.rx = stickAxis(device, event, rightX, 0f);
            s.ry = -stickAxis(device, event, rightY, 0f);

            s.lt = triggerAxis(device, event, MotionEvent.AXIS_LTRIGGER,
                    MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_Z);
            s.rt = triggerAxis(device, event, MotionEvent.AXIS_RTRIGGER,
                    MotionEvent.AXIS_GAS, MotionEvent.AXIS_RZ);

            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            int hat = 0;
            if (hy < -0.5f) hat |= UP;
            if (hy > 0.5f) hat |= DOWN;
            if (hx < -0.5f) hat |= LEFT;
            if (hx > 0.5f) hat |= RIGHT;
            s.hatMask = hat;

            syncButtons();
            syncAnalog();
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private boolean hasAxis(InputDevice device, int axis, int source) {
        return device != null && device.getMotionRange(axis, source) != null;
    }

    private float stickAxis(InputDevice device, MotionEvent event, int axis, float fallback) {
        if (!hasAxis(device, axis, event.getSource())) return fallback;
        float value = event.getAxisValue(axis);
        InputDevice.MotionRange range = device.getMotionRange(axis, event.getSource());
        float flat = range == null ? 0.08f : Math.max(0f, range.getFlat());
        if (Math.abs(value) <= flat) return 0f;
        return clamp(value);
    }

    private float triggerAxis(InputDevice device, MotionEvent event,
                              int primary, int secondary, int tertiary) {
        int axis = primary;
        if (!hasAxis(device, axis, event.getSource())) {
            axis = hasAxis(device, secondary, event.getSource()) ? secondary : tertiary;
        }
        if (!hasAxis(device, axis, event.getSource())) return 0f;
        InputDevice.MotionRange range = device.getMotionRange(axis, event.getSource());
        float value = event.getAxisValue(axis);
        float min = range == null ? 0f : range.getMin();
        float max = range == null ? 1f : range.getMax();
        if (max <= min) return 0f;
        float normalized = (value - min) / (max - min);
        return clamp01(normalized);
    }

    private float clamp(float v) { return Math.max(-1f, Math.min(1f, v)); }
    private float clamp01(float v) { return Math.max(0f, Math.min(1f, v)); }

    private void syncButtons() {
        int combined = 0;
        for (PadState s : pads.values()) combined |= s.keyMask | s.hatMask;
        int changed = combined ^ lastButtonMask;
        for (int bit = 0; bit < 16; bit++) {
            int mask = 1 << bit;
            if ((changed & mask) != 0) invoke(nativeButton, mask, (combined & mask) != 0);
        }
        lastButtonMask = combined;
    }

    private void syncAnalog() {
        PadState active = null;
        for (PadState s : pads.values()) active = s;
        if (active == null) {
            invoke(nativeStick, 0, 0f, 0f);
            invoke(nativeStick, 1, 0f, 0f);
        } else {
            invoke(nativeStick, 0, active.lx, active.ly);
            invoke(nativeStick, 1, active.rx, active.ry);
        }
        syncTriggers();
    }

    private void syncTriggers() {
        float lt = 0f, rt = 0f;
        for (PadState s : pads.values()) {
            lt = Math.max(lt, s.ltKey ? 1f : s.lt);
            rt = Math.max(rt, s.rtKey ? 1f : s.rt);
        }
        invoke(nativeTrigger, 0, lt);
        invoke(nativeTrigger, 1, rt);
    }

    private void clearPadState() {
        pads.clear();
        syncButtons();
        syncAnalog();
    }

    private void invoke(Method method, Object... args) {
        if (method == null) return;
        try {
            method.invoke(null, args);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Keep the game running if a device exposes an unexpected event.
        }
    }
}
