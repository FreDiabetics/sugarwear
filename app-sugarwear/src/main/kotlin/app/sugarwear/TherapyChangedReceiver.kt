package app.sugarwear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.sugarlicious.complications.SugarliciousTherapySource

class TherapyChangedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "app.sugarlicious.action.THERAPY_CHANGED") {
            SugarliciousTherapySource.refresh(context)
        }
    }
}
