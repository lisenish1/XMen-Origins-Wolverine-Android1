package com.x360android.port;

import android.content.Intent;
import android.os.Bundle;

/**
 * Launcher activity with the exact same manifest string length as the stock
 * LauncherActivity entry, so the binary manifest can be patched in-place.
 */
public class InputLauncherAct extends LauncherActivity {
    private Intent redirect(Intent intent) {
        if (intent == null || intent.getComponent() == null) return intent;
        if (GameActivity.class.getName().equals(intent.getComponent().getClassName())) {
            Intent replacement = new Intent(intent);
            replacement.setClass(this, GamepadGameActivity.class);
            return replacement;
        }
        return intent;
    }

    @Override
    public void startActivity(Intent intent) {
        super.startActivity(redirect(intent));
    }

    @Override
    public void startActivity(Intent intent, Bundle options) {
        super.startActivity(redirect(intent), options);
    }
}
