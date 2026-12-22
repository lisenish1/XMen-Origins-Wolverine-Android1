package com.x360android.gamepadtest;

import android.app.Activity;
import android.graphics.Color;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

public class GamepadTestActivity extends Activity {
    private static final int[] AXES = {
            MotionEvent.AXIS_X, MotionEvent.AXIS_Y,
            MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
            MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y,
            MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS
    };
    private static final String[] AXIS_NAMES = {
            "X (left stick X)", "Y (left stick Y)",
            "RX (right stick X)", "RY (right stick Y)",
            "Z (trigger fallback)", "RZ (trigger fallback)",
            "LTRIGGER", "RTRIGGER", "HAT_X", "HAT_Y", "BRAKE", "GAS"
    };

    private final Set<Integer> pressedKeys = new LinkedHashSet<>();
    private TextView deviceText;
    private TextView eventText;
    private TextView keyText;
    private TextView axisText;
    private InputManager inputManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final InputManager.InputDeviceListener deviceListener =
            new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { refreshDevices(); }
        @Override public void onInputDeviceChanged(int deviceId) { refreshDevices(); }
        @Override public void onInputDeviceRemoved(int deviceId) {
            pressedKeys.clear();
            refreshDevices();
            keyText.setText("Нажатые кнопки: —");
            eventText.setText("Контроллер отключён");
            axisText.setText("Оси: —");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        inputManager = (InputManager) getSystemService(INPUT_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(16, 19, 27));
        root.setPadding(dp(18), dp(18), dp(18), dp(18));

        TextView title = text("WOLVERINE · GAMEPAD TEST", 22, Color.rgb(232, 238, 247), true);
        root.addView(title);

        TextView subtitle = text(
                "Подключи Bluetooth или USB-геймпад. Нажимай кнопки и двигай стики — значения появятся ниже.",
                14, Color.rgb(164, 178, 198), false);
        subtitle.setPadding(0, dp(8), 0, dp(16));
        root.addView(subtitle);

        deviceText = text("", 14, Color.rgb(115, 220, 166), false);
        root.addView(deviceText);

        eventText = text("Ожидание ввода…", 15, Color.rgb(245, 190, 92), true);
        eventText.setPadding(0, dp(18), 0, dp(10));
        root.addView(eventText);

        keyText = text("Нажатые кнопки: —", 14, Color.WHITE, false);
        keyText.setPadding(0, dp(6), 0, dp(14));
        root.addView(keyText);

        axisText = text("Оси: —", 14, Color.rgb(180, 205, 255), false);
        root.addView(axisText);

        TextView mapping = text(
                "\nПроверяемая раскладка игры:\n" +
                "D-pad → направления\nA / B / X / Y → основные кнопки\n" +
                "L1 / R1 → LB / RB\nSTART / SELECT → Start / Back\n" +
                "L3 / R3 → нажатия стиков\nЛевый стик → X / Y\n" +
                "Правый стик → RX / RY (или Z / RZ)\n" +
                "Триггеры → LTRIGGER / RTRIGGER (или Z / RZ)",
                13, Color.rgb(165, 174, 190), false);
        mapping.setPadding(0, dp(22), 0, dp(8));
        root.addView(mapping);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        refreshDevices();
        inputManager.registerInputDeviceListener(deviceListener, mainHandler);
    }

    @Override
    protected void onDestroy() {
        if (inputManager != null) {
            try { inputManager.unregisterInputDeviceListener(deviceListener); }
            catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    private TextView text(String value, int sizeSp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(sizeSp);
        v.setTextColor(color);
        if (bold) v.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        v.setTextIsSelectable(true);
        return v;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private boolean isPhysicalGamepad(InputDevice device, int eventSource) {
        if (device == null || device.isVirtual()) return false;
        int sources = device.getSources() | eventSource;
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

    private boolean isGamepadKey(int code) {
        return (code >= KeyEvent.KEYCODE_BUTTON_A && code <= KeyEvent.KEYCODE_BUTTON_MODE)
                || code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        InputDevice device = InputDevice.getDevice(event.getDeviceId());
        if (isPhysicalGamepad(device, event.getSource()) && isGamepadKey(event.getKeyCode())) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) pressedKeys.add(event.getKeyCode());
            if (event.getAction() == KeyEvent.ACTION_UP) pressedKeys.remove(event.getKeyCode());

            String action = event.getAction() == KeyEvent.ACTION_DOWN ? "нажата" : "отпущена";
            eventText.setText(device.getName() + " · " + keyName(event.getKeyCode()) + " · " + action);
            keyText.setText("Нажатые кнопки: " + pressedKeyList());
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        InputDevice device = InputDevice.getDevice(event.getDeviceId());
        if (isPhysicalGamepad(device, event.getSource())
                && (event.getAction() == MotionEvent.ACTION_MOVE
                    || event.getAction() == MotionEvent.ACTION_HOVER_MOVE)) {
            eventText.setText(device.getName() + " · MotionEvent · source=0x"
                    + Integer.toHexString(event.getSource()));
            axisText.setText(axisValues(device, event));
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private String pressedKeyList() {
        if (pressedKeys.isEmpty()) return "—";
        StringBuilder b = new StringBuilder();
        for (Integer code : pressedKeys) {
            if (b.length() > 0) b.append("  ·  ");
            b.append(keyName(code));
        }
        return b.toString();
    }

    private String axisValues(InputDevice device, MotionEvent event) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < AXES.length; i++) {
            InputDevice.MotionRange range = device.getMotionRange(AXES[i], event.getSource());
            if (range == null) continue;
            if (b.length() > 0) b.append("\n");
            b.append(AXIS_NAMES[i]).append(": ")
                    .append(String.format(Locale.US, "%.3f", event.getAxisValue(AXES[i])));
        }
        return b.length() == 0 ? "Оси не переданы" : b.toString();
    }

    private String keyName(int code) {
        String value = KeyEvent.keyCodeToString(code);
        return value.startsWith("KEYCODE_") ? value.substring(8) : value;
    }

    private void refreshDevices() {
        if (deviceText == null || inputManager == null) return;
        StringBuilder b = new StringBuilder("Устройства ввода:\n");
        int[] ids = inputManager.getInputDeviceIds();
        boolean found = false;
        for (int id : ids) {
            InputDevice device = InputDevice.getDevice(id);
            if (device == null) continue;
            if (found) b.append("\n");
            found = true;
            b.append(device.getName())
                    .append("\nID: ").append(id)
                    .append(" · sources: 0x").append(Integer.toHexString(device.getSources()));
            b.append(isPhysicalGamepad(device, device.getSources())
                    ? "\nСтатус: физический геймпад"
                    : "\nСтатус: обычное устройство ввода");
            b.append("\n");
        }
        if (!found) b.append("Устройства не найдены");
        deviceText.setText(b.toString());
    }
}
