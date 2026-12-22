package com.x360android.port;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.util.SparseArray;
import java.io.File;
import java.io.FileInputStream;
import java.util.Properties;

public class GameActivity extends Activity implements SurfaceHolder.Callback {
    static {
        System.loadLibrary("x360_runtime");
    }

    private static native void nativeStart(String dataDir, Surface surface);
    private static native void nativeSurfaceChanged(Surface surface, int w, int h);
    private static native void nativeSurfaceDestroyed();
    private static native void nativeSetFocused(boolean focused);
    private static native boolean nativeIsRunning();
    private static native void nativeStop();
    private static native int nativeGetFps();
    private static native int[] nativeGetShaderCompileProgress();
    private static native long nativeGetPresentedFrames();
    private static native void nativeButton(int mask, boolean down);
    private static native void nativeStick(int stick, float x, float y);
    private static native void nativeTrigger(int trigger, float value);

    private boolean started = false;
    private File dataDir;
    private TouchControllerView overlay;
    private ShaderLoadingView shaderLoadingView;
    private TextView controlsPill;
    private ControlsEditorHelper editorHelper;
    private TextView fpsOverlay;
    private Handler mainHandler;
    private long phase5SinceMs = -1L;
    private boolean revealedGameUi = false;
    private long lastLayoutMtime = 0L;

    // Physical Bluetooth/USB controllers are forwarded into the same XInput
    // bridge used by the on-screen controller.
    private static final int[] PHYSICAL_BUTTON_MASKS = {
            TouchControllerView.UP, TouchControllerView.DOWN,
            TouchControllerView.LEFT, TouchControllerView.RIGHT,
            TouchControllerView.START, TouchControllerView.BACK,
            TouchControllerView.L3, TouchControllerView.R3,
            TouchControllerView.LB, TouchControllerView.RB,
            TouchControllerView.A, TouchControllerView.B,
            TouchControllerView.X, TouchControllerView.Y
    };

    private static final class PhysicalPadState {
        int keyMask;
        int hatMask;
        float leftX, leftY, rightX, rightY, leftTrigger, rightTrigger;
        boolean leftTriggerKey, rightTriggerKey;
    }

    private final SparseArray<PhysicalPadState> physicalPads = new SparseArray<>();
    private int lastPhysicalButtonMask;
    private int activePhysicalPadId = -1;
    private InputManager inputManager;
    private boolean inputListenerRegistered;

    private final InputManager.InputDeviceListener physicalPadListener =
            new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { }
        @Override public void onInputDeviceChanged(int deviceId) { }
        @Override public void onInputDeviceRemoved(int deviceId) {
            removePhysicalPad(deviceId);
        }
    };

    private final Runnable fpsUpdater = new Runnable() {
        @Override
        public void run() {
            if (fpsOverlay != null && revealedGameUi) {
                int fps = 0;
                try { fps = nativeGetFps(); } catch (Throwable ignored) {}
                fpsOverlay.setText(fps + " FPS");
            }
            if (mainHandler != null) mainHandler.postDelayed(this, 500);
        }
    };

    private final Runnable shaderProgressPoller = new Runnable() {
        @Override
        public void run() {
            if (revealedGameUi || shaderLoadingView == null) return;
            int phase = 0, done = 0, total = 0;
            long frames = 0L;
            try {
                int[] prog = nativeGetShaderCompileProgress();
                if (prog != null && prog.length >= 3) {
                    phase = prog[0];
                    done = prog[1];
                    total = prog[2];
                }
                frames = nativeGetPresentedFrames();
            } catch (Throwable ignored) {}

            shaderLoadingView.updateProgress(phase, done, total);
            if (phase >= 5 && phase5SinceMs < 0L) {
                phase5SinceMs = System.currentTimeMillis();
            }
            boolean ready = (phase >= 5 && frames > 0L)
                    || (phase >= 5 && phase5SinceMs > 0L && (System.currentTimeMillis() - phase5SinceMs) >= 650L)
                    || (frames > 2L);
            if (ready) {
                revealGameHud();
                return;
            }
            if (mainHandler != null) mainHandler.postDelayed(this, 50);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        ensureAppOwnedWGameDirs(getExternalFilesDir(null));
        super.onCreate(savedInstanceState);
        inputManager = (InputManager) getSystemService(INPUT_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        dataDir = getExternalFilesDir(null);
        if (dataDir == null) dataDir = getFilesDir();
        dataDir.mkdirs();
        WolverineTheme.seedShaderCacheIfNeeded(this, dataDir);

        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(new File(dataDir, "settings.properties"))) {
            props.load(fis);
        } catch (Exception ignored) {}
        Ue3ConfigPatcher.apply(dataDir, Ue3ConfigPatcher.fromProperties(props));

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(WolverineTheme.BG_OBSIDIAN);

        SurfaceView sv = new SurfaceView(this);
        sv.getHolder().setFixedSize(960, 540);
        sv.getHolder().addCallback(this);
        frame.addView(sv);

        overlay = new TouchControllerView(this, new TouchControllerView.InputSink() {
            @Override public void onButton(int mask, boolean down) { nativeButton(mask, down); }
            @Override public void onStick(int stick, float x, float y) { nativeStick(stick, x, y); }
            @Override public void onTrigger(int trigger, float value) { nativeTrigger(trigger, value); }
        });

        String camMode = props.getProperty("touch_camera_mode", "swipe_look");
        float camSens = 2.20f;
        try { camSens = Float.parseFloat(props.getProperty("touch_camera_sensitivity", "2.20")); } catch (Exception ignored) {}
        boolean camInvY = "true".equalsIgnoreCase(props.getProperty("touch_camera_invert_y", "false"));
        float ctrlOpacity = 0.80f;
        try { ctrlOpacity = Float.parseFloat(props.getProperty("controls_opacity", "0.80")); } catch (Exception ignored) {}
        overlay.configureCamera(camMode, camSens, camInvY);
        overlay.setControlsOpacity(ctrlOpacity);
        File layoutFile = new File(dataDir, "controls_layout.json");
        if (layoutFile.exists()) lastLayoutMtime = layoutFile.lastModified();
        overlay.loadLayout(layoutFile);
        overlay.setVisibility(View.INVISIBLE);
        frame.addView(overlay);

        // Top-left Weapon-X Controls customize pill
        controlsPill = new TextView(this);
        controlsPill.setText("CONTROLS");
        controlsPill.setTextSize(10.5f);
        controlsPill.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        controlsPill.setTextColor(WolverineTheme.ADAMANTIUM);
        controlsPill.setPadding(WolverineTheme.dp(this, 10), WolverineTheme.dp(this, 5),
                WolverineTheme.dp(this, 10), WolverineTheme.dp(this, 5));
        controlsPill.setBackground(WolverineTheme.makePillDrawable(
                this, Color.argb(175, 16, 20, 30), WolverineTheme.CRIMSON));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        clp.leftMargin = WolverineTheme.dp(this, 175);
        clp.topMargin = WolverineTheme.dp(this, 8);
        controlsPill.setVisibility(View.INVISIBLE);
        controlsPill.setOnClickListener(v -> {
            if (editorHelper != null) {
                controlsPill.setVisibility(View.GONE);
                if (fpsOverlay != null) fpsOverlay.setVisibility(View.GONE);
                editorHelper.openEditor();
            }
        });
        frame.addView(controlsPill, clp);

        editorHelper = new ControlsEditorHelper(this, overlay, layoutFile, saved -> {
            if (controlsPill != null && revealedGameUi) {
                controlsPill.setVisibility(View.VISIBLE);
            }
            if (fpsOverlay != null && revealedGameUi) {
                fpsOverlay.setVisibility(View.VISIBLE);
            }
        });
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        tlp.topMargin = WolverineTheme.dp(this, 8);
        frame.addView(editorHelper.getToolbarView(), tlp);

        // Top-center FPS HUD overlay
        fpsOverlay = new TextView(this);
        fpsOverlay.setText("60 FPS");
        fpsOverlay.setTextColor(WolverineTheme.AMBER_CLAW);
        fpsOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        fpsOverlay.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        fpsOverlay.setShadowLayer(3f, 0f, 1.5f, 0xE6000000);
        fpsOverlay.setClickable(false);
        fpsOverlay.setFocusable(false);
        fpsOverlay.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        flp.topMargin = WolverineTheme.dp(this, 8);
        frame.addView(fpsOverlay, flp);

        // Fullscreen Wolverine Pre-Game Shader Compiler View
        shaderLoadingView = new ShaderLoadingView(this);
        frame.addView(shaderLoadingView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(frame);
        mainHandler = new Handler(Looper.getMainLooper());
        boolean alreadyRunning = false;
        try { alreadyRunning = nativeIsRunning(); } catch (Throwable ignored) {}
        if (alreadyRunning) {
            started = true;
            try {
                if (nativeGetPresentedFrames() > 0L) {
                    revealGameHud();
                }
            } catch (Throwable ignored) {}
        }
        if (!revealedGameUi) {
            mainHandler.postDelayed(shaderProgressPoller, 50);
        }
        mainHandler.postDelayed(fpsUpdater, 500);
    }


    private boolean isPhysicalGamepad(int deviceId, int eventSource) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (device == null || device.isVirtual()) return false;

        int sources = device.getSources() | eventSource;
        if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (sources & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD) {
            return true;
        }

        // Some Bluetooth pads expose their buttons through a non-alphabetic
        // keyboard interface rather than SOURCE_GAMEPAD.
        if ((sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                && device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            boolean[] hasA = device.hasKeys(new int[]{KeyEvent.KEYCODE_BUTTON_A});
            return hasA.length > 0 && hasA[0];
        }
        return false;
    }

    private PhysicalPadState getPhysicalPadState(int deviceId) {
        PhysicalPadState state = physicalPads.get(deviceId);
        if (state == null) {
            state = new PhysicalPadState();
            physicalPads.put(deviceId, state);
        }
        activePhysicalPadId = deviceId;
        return state;
    }

    private int physicalButtonMaskForKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return TouchControllerView.UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return TouchControllerView.DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return TouchControllerView.LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return TouchControllerView.RIGHT;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_1: return TouchControllerView.A;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_2: return TouchControllerView.B;
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_3: return TouchControllerView.X;
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_4: return TouchControllerView.Y;
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_5: return TouchControllerView.LB;
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_6: return TouchControllerView.RB;
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_10:
            case KeyEvent.KEYCODE_MENU: return TouchControllerView.START;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BUTTON_9:
            case KeyEvent.KEYCODE_BACK: return TouchControllerView.BACK;
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
            case KeyEvent.KEYCODE_BUTTON_11: return TouchControllerView.L3;
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
            case KeyEvent.KEYCODE_BUTTON_12: return TouchControllerView.R3;
            default: return 0;
        }
    }

    private float clampAxis(float value) {
        return Math.max(-1.0f, Math.min(1.0f, value));
    }

    private float normalizeStickAxis(MotionEvent event, InputDevice device, int axis, int source) {
        InputDevice.MotionRange range = device.getMotionRange(axis, source);
        float value = event.getAxisValue(axis);
        if (range != null) {
            float span = range.getMax() - range.getMin();
            if (span > 0.0001f) value = ((value - range.getMin()) / span) * 2.0f - 1.0f;
            if (Math.abs(value) < range.getFlat()) value = 0.0f;
        }
        return clampAxis(value);
    }

    private float normalizeTriggerAxis(MotionEvent event, InputDevice device,
                                       int primaryAxis, int fallbackAxis, int source) {
        int axis = device.getMotionRange(primaryAxis, source) != null
                ? primaryAxis : fallbackAxis;
        InputDevice.MotionRange range = device.getMotionRange(axis, source);
        if (range == null) return 0.0f;
        float value = event.getAxisValue(axis);
        float span = range.getMax() - range.getMin();
        if (span > 0.0001f) value = (value - range.getMin()) / span;
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private boolean handlePhysicalKey(KeyEvent event) {
        int deviceId = event.getDeviceId();
        if (!isPhysicalGamepad(deviceId, event.getSource())) return false;

        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        boolean down = action == KeyEvent.ACTION_DOWN;
        int keyCode = event.getKeyCode();
        boolean leftTriggerKey = keyCode == KeyEvent.KEYCODE_BUTTON_L2
                || keyCode == KeyEvent.KEYCODE_BUTTON_7;
        boolean rightTriggerKey = keyCode == KeyEvent.KEYCODE_BUTTON_R2
                || keyCode == KeyEvent.KEYCODE_BUTTON_8;
        int mask = physicalButtonMaskForKey(keyCode);
        if (!leftTriggerKey && !rightTriggerKey && mask == 0) return false;

        PhysicalPadState state = getPhysicalPadState(deviceId);
        if (leftTriggerKey) {
            state.leftTriggerKey = down;
        } else if (rightTriggerKey) {
            state.rightTriggerKey = down;
        } else if (down) {
            state.keyMask |= mask;
        } else {
            state.keyMask &= ~mask;
        }

        publishPhysicalPad();
        return true;
    }

    private boolean handlePhysicalMotion(MotionEvent event) {
        if (event.getAction() != MotionEvent.ACTION_MOVE) return false;
        int deviceId = event.getDeviceId();
        if (!isPhysicalGamepad(deviceId, event.getSource())) return false;

        InputDevice device = event.getDevice();
        if (device == null) return false;
        int source = event.getSource();
        PhysicalPadState state = getPhysicalPadState(deviceId);

        state.leftX = normalizeStickAxis(event, device, MotionEvent.AXIS_X, source);
        // Android reports positive Y downward; the touch stick uses positive Y upward.
        state.leftY = -normalizeStickAxis(event, device, MotionEvent.AXIS_Y, source);

        boolean hasRxRy = device.getMotionRange(MotionEvent.AXIS_RX, source) != null
                && device.getMotionRange(MotionEvent.AXIS_RY, source) != null;
        int rightXAxis = hasRxRy ? MotionEvent.AXIS_RX : MotionEvent.AXIS_Z;
        int rightYAxis = hasRxRy ? MotionEvent.AXIS_RY : MotionEvent.AXIS_RZ;
        state.rightX = normalizeStickAxis(event, device, rightXAxis, source);
        state.rightY = -normalizeStickAxis(event, device, rightYAxis, source);

        state.leftTrigger = normalizeTriggerAxis(event, device,
                MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE, source);
        state.rightTrigger = normalizeTriggerAxis(event, device,
                MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS, source);

        state.hatMask = 0;
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if (hatX < -0.5f) state.hatMask |= TouchControllerView.LEFT;
        if (hatX > 0.5f) state.hatMask |= TouchControllerView.RIGHT;
        if (hatY < -0.5f) state.hatMask |= TouchControllerView.UP;
        if (hatY > 0.5f) state.hatMask |= TouchControllerView.DOWN;

        publishPhysicalPad();
        return true;
    }

    private void publishPhysicalPad() {
        int combinedButtons = 0;
        for (int i = 0; i < physicalPads.size(); i++) {
            PhysicalPadState state = physicalPads.valueAt(i);
            combinedButtons |= state.keyMask | state.hatMask;
        }

        int changed = combinedButtons ^ lastPhysicalButtonMask;
        for (int mask : PHYSICAL_BUTTON_MASKS) {
            if ((changed & mask) != 0) nativeButton(mask, (combinedButtons & mask) != 0);
        }
        lastPhysicalButtonMask = combinedButtons;

        PhysicalPadState active = physicalPads.get(activePhysicalPadId);
        if (active == null && physicalPads.size() > 0) {
            activePhysicalPadId = physicalPads.keyAt(0);
            active = physicalPads.valueAt(0);
        }
        if (active == null) {
            nativeStick(0, 0.0f, 0.0f);
            nativeStick(1, 0.0f, 0.0f);
            nativeTrigger(0, 0.0f);
            nativeTrigger(1, 0.0f);
            return;
        }

        nativeStick(0, active.leftX, active.leftY);
        nativeStick(1, active.rightX, active.rightY);
        nativeTrigger(0, Math.max(active.leftTrigger, active.leftTriggerKey ? 1.0f : 0.0f));
        nativeTrigger(1, Math.max(active.rightTrigger, active.rightTriggerKey ? 1.0f : 0.0f));
    }

    private void removePhysicalPad(int deviceId) {
        if (physicalPads.get(deviceId) == null) return;
        physicalPads.remove(deviceId);
        if (activePhysicalPadId == deviceId) activePhysicalPadId = -1;
        publishPhysicalPad();
    }

    private void releasePhysicalPads() {
        physicalPads.clear();
        activePhysicalPadId = -1;
        publishPhysicalPad();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (handlePhysicalKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (handlePhysicalMotion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    private void registerPhysicalPadListener() {
        if (inputManager != null && !inputListenerRegistered && mainHandler != null) {
            inputManager.registerInputDeviceListener(physicalPadListener, mainHandler);
            inputListenerRegistered = true;
        }
    }

    private void unregisterPhysicalPadListener() {
        if (inputManager != null && inputListenerRegistered) {
            inputManager.unregisterInputDeviceListener(physicalPadListener);
            inputListenerRegistered = false;
        }
    }

    private void revealGameHud() {
        if (revealedGameUi) return;
        revealedGameUi = true;
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        if (controlsPill != null) controlsPill.setVisibility(View.VISIBLE);
        if (fpsOverlay != null) fpsOverlay.setVisibility(View.VISIBLE);
        if (shaderLoadingView != null && !shaderLoadingView.isFadingOut()) {
            shaderLoadingView.fadeOutAndHide(null);
        }
    }

    @SuppressLint("NewApi")
    private void applySurface60HzCadence(Surface surface) {
        if (surface == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            } else if (Build.VERSION.SDK_INT >= 30) {
                surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        Surface s = holder.getSurface();
        applySurface60HzCadence(s);
        boolean runtimeAlive = false;
        try { runtimeAlive = nativeIsRunning(); } catch (Throwable ignored) {}
        if (!started && !runtimeAlive) {
            started = true;
            String dir = dataDir.getAbsolutePath();
            new Thread(() -> nativeStart(dir, s), "x360-main").start();
        } else {
            started = true;
            Rect r = holder.getSurfaceFrame();
            int w = (r != null && r.width() > 0) ? r.width() : 960;
            int h = (r != null && r.height() > 0) ? r.height() : 540;
            nativeSurfaceChanged(s, w, h);
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        Surface s = holder.getSurface();
        applySurface60HzCadence(s);
        nativeSurfaceChanged(s, width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (overlay != null) overlay.releaseAllInputs();
        nativeSurfaceDestroyed();
    }

    @Override
    public void onBackPressed() {
        if (overlay != null && overlay.isEditMode() && editorHelper != null) {
            editorHelper.closeEditor(true);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Exit Game?")
                .setMessage("Return to the Wolverine Launcher? Current progress will stop.")
                .setNegativeButton("Keep Playing", null)
                .setPositiveButton("Exit", (d, w) -> finish())
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerPhysicalPadListener();
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        try { nativeSetFocused(true); } catch (Throwable ignored) {}
        if (overlay != null && !overlay.isEditMode() && dataDir != null) {
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(new File(dataDir, "settings.properties"))) {
                props.load(fis);
            } catch (Exception ignored) {}
            String camMode = props.getProperty("touch_camera_mode", "swipe_look");
            float camSens = 2.20f;
            try { camSens = Float.parseFloat(props.getProperty("touch_camera_sensitivity", "2.20")); } catch (Exception ignored) {}
            boolean camInvY = "true".equalsIgnoreCase(props.getProperty("touch_camera_invert_y", "false"));
            float ctrlOpacity = 0.80f;
            try { ctrlOpacity = Float.parseFloat(props.getProperty("controls_opacity", "0.80")); } catch (Exception ignored) {}
            overlay.configureCamera(camMode, camSens, camInvY);
            overlay.setControlsOpacity(ctrlOpacity);
            File layoutFile = new File(dataDir, "controls_layout.json");
            if (layoutFile.exists() && layoutFile.lastModified() != lastLayoutMtime) {
                lastLayoutMtime = layoutFile.lastModified();
                overlay.loadLayout(layoutFile);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterPhysicalPadListener();
        releasePhysicalPads();
        if (overlay != null) overlay.releaseAllInputs();
        try { nativeSetFocused(false); } catch (Throwable ignored) {}
    }

    @Override
    protected void onDestroy() {
        if (mainHandler != null) mainHandler.removeCallbacksAndMessages(null);
        if (isFinishing()) {
            nativeStop();
        } else {
            try { nativeSurfaceDestroyed(); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    private void ensureAppOwnedWGameDirs(File filesDir) {
        if (filesDir == null) return;
        String[] rels = {
                "WGame",
                "WGame/CookedXenon",
                "WGame/Localization",
                "WGame/Localization/Xenon",
                "WGame/Movies"
        };
        for (String rel : rels) {
            File d = new File(filesDir, rel);
            if (!d.exists()) d.mkdirs();
        }
    }
}
