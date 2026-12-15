package com.glasshome.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.audiofx.AudioEffect;

/**
 * Spotify, Poweramp, VLC… announce their audio session here, so the equalizer can follow them.
 * Must be a public top-level class: Android creates it by itself, and a hidden one crashed Glass Home.
 * Never lets anything escape: a problem here must not take the launcher down.
 */
public class AudioSessionReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try {
            int s = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1);
            String pkg = i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME);
            if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(i.getAction())) {
                if (ThemeMode.isActive(c)) AudioFx.open(c, s, pkg);       // switched off: leave the sound alone
            }
            else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(i.getAction())) AudioFx.close(s);
        } catch (Throwable ignored) {}
    }
}
