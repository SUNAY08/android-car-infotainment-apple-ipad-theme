package com.glasshome.launcher;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.media.AudioManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Keeps Android's own volume panel out of the way everywhere. With the key filter on, volume keys are consumed
 * before the system sees them, so SystemUI never opens its white media dialog; instead Glass Home steps the real
 * unit volume and shows its iOS-style card. Reads nothing on screen.
 */
public class VolAccess extends AccessibilityService {
    static volatile VolAccess instance;

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        android.util.Log.i("GlassVol", "key filter connected");
    }

    @Override public boolean onUnbind(Intent i) {
        instance = null;
        return super.onUnbind(i);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}

    @Override public void onInterrupt() {}

    @Override protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) {
            android.util.Log.i("GlassVol", "key filter " + k + " action " + e.getAction());
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                boolean up = k == KeyEvent.KEYCODE_VOLUME_UP;
                if (!MainActivity.volumeKey(up)) {
                    // launcher not running: change media volume directly, still with no system panel
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    if (am != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(0, Math.min(max, cur + (up ? 1 : -1))), 0);
                    }
                }
            }
            return true;                                              // swallow down and up
        }
        if (MainActivity.isMediaKey(k)) {
            android.util.Log.i("GlassHome", "key filter media key " + k + " action " + e.getAction());
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (!MainActivity.mediaKey(k)) return false;          // launcher not running: let Android try
            }
            return true;                                              // down and up consumed: no second launch
        }
        return false;
    }
}
