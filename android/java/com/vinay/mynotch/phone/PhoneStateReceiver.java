package com.vinay.mynotch.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.TelephonyManager;

public final class PhoneStateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        NoteService s = NoteService.live;
        String state = i.getStringExtra(TelephonyManager.EXTRA_STATE);
        if (s == null) NoteService.revive(c);
        if (s != null && s.calls != null && state != null) s.calls.simState(state);
    }
}
