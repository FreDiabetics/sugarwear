package app.sugarwear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

private var connectionBeepPlayer: MediaPlayer? = null

internal fun stopConnectionBeep() {
    connectionBeepPlayer?.release()
    connectionBeepPlayer = null
}

internal fun playConnectionBeep(context: Context) {
    if (CgmAlarmAudioService.isPlaying() || CgmAlarmCoordinator.pendingNotices(context).any { it.state == SugarWearAlarmState.ACTIVE }) return
    var pendingPlayer: MediaPlayer? = null
    runCatching {
        val player = MediaPlayer()
        stopConnectionBeep()
        connectionBeepPlayer = player
        pendingPlayer = player
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        player.setAudioAttributes(attributes)
        context.assets.openFd("alarms/alerts_sounds_beep.mp4").use {
            player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
        }
        player.setOnCompletionListener { if (connectionBeepPlayer === it) stopConnectionBeep() }
        player.setOnErrorListener { mp, _, _ ->
            if (connectionBeepPlayer === mp) stopConnectionBeep()
            true
        }
        player.setOnPreparedListener {
            if (connectionBeepPlayer === it) {
                if (CgmAlarmAudioService.isPlaying()) stopConnectionBeep() else it.start()
            }
        }
        player.prepareAsync()
    }.onFailure {
        if (connectionBeepPlayer === pendingPlayer) stopConnectionBeep() else pendingPlayer?.release()
        android.util.Log.e("ConnectionBeep", "Failed to play connection sound", it)
    }
}

/** Plays bundled alarms directly: Wear's notification UI substitutes its own notification chime. */
class CgmAlarmAudioService : Service() {
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var activeType: SugarWearAlarmType? = null
    private var activeTest = false
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = intent?.getStringExtra("type")?.let { runCatching { SugarWearAlarmType.valueOf(it) }.getOrNull() }
        val settings = CgmAlarmSettingsStore.read(this)
        if (type == null || settings.globalMuteAll || settings.globalVibrateOnly) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Alarmwiedergabe", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) })
        startForeground(
            7_490,
            Notification
                .Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_cgm_notification)
                .setContentTitle("SugarWear · Alarmton")
                .setContentText(cgmAlarmTitle(type))
                .setSilent(true)
                .build(),
        )
        val test = intent.getBooleanExtra("test", false)
        val requestedLevel = intent.getStringExtra("sound_level")
        val soundLevel = SugarWearAlarmSoundLevel.entries.firstOrNull { it.name == requestedLevel } ?: SugarWearAlarmSoundLevel.NORMAL
        if (!test && CgmAlarmDelivery.mode(this, type) != null) {
            if (activeType == null || activeType == type) stopSelf()
            return START_NOT_STICKY
        }
        val current = activeType
        if (current != null && !activeTest && (test || priority(type) < priority(current))) return START_NOT_STICKY
        stopConnectionBeep()
        releasePlayer()
        activeType = type
        playingType = type
        activeTest = test
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val audio = getSystemService(AudioManager::class.java)
        focus =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { }
                .build()
                .also { audio.requestAudioFocus(it) }
        runCatching {
            val next = MediaPlayer()
            player = next
            next.setAudioAttributes(attributes)
            next.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            openCgmAlarmSoundAsset(this, type, soundLevel).use { next.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            next.setOnCompletionListener { if (player === it) stopSelf() }
            next.setOnErrorListener { _, what, extra ->
                android.util.Log.e("G7AlarmAudio", "Alarm playback failed: $what/$extra")
                stopSelf()
                true
            }
            next.prepare()
            val overrideResult = CgmAlarmVolume.beforeSound(this)
            if (overrideResult == CgmAlarmVolumeResult.SYSTEM_BLOCKED) {
                manager.notify(
                    7_490,
                    Notification
                        .Builder(this, CHANNEL)
                        .setSmallIcon(R.drawable.ic_cgm_notification)
                        .setContentTitle("SugarWear · Alarmton")
                        .setContentText("System blockiert die Alarmüberschreibung")
                        .setSilent(true)
                        .build(),
                )
                android.util.Log.w("G7AlarmAudio", "System blocked requested alarm override")
            }
            next.start()
            val policy = CgmAlarmSystemAccess.snapshot(this)
            android.util.Log.i("G7AlarmAudio", "Bundled playback started ${type.name} level=$soundLevel test=$test systemAllowsAlarmAudio=${policy.dndAllowsAlarmAudio}")
            cgmAlarmAudioWarning(policy)?.let { warning ->
                android.util.Log.w("G7AlarmAudio", warning)
            }
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, 60_000L)
        }.onFailure {
            android.util.Log.e("G7AlarmAudio", "Cannot play bundled alarm", it)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        releasePlayer()
        CgmAlarmVolume.restore(this)
        playingType = null
        super.onDestroy()
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        focus?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
    }

    companion object {
        private const val CHANNEL = "g7_alarm_playback"
        private var playingType: SugarWearAlarmType? = null

        internal fun isPlaying(): Boolean = playingType != null

        internal fun play(context: Context, type: SugarWearAlarmType, soundLevel: SugarWearAlarmSoundLevel, test: Boolean) {
            runCatching {
                context.startForegroundService(
                    Intent(context, CgmAlarmAudioService::class.java)
                        .putExtra("type", type.name)
                        .putExtra("sound_level", soundLevel.name)
                        .putExtra("test", test),
                )
            }.onFailure { android.util.Log.e("G7AlarmAudio", "Alarm service start rejected", it) }
        }

        fun stop(context: Context, type: SugarWearAlarmType? = null) {
            if (type == null || playingType == type) context.stopService(Intent(context, CgmAlarmAudioService::class.java))
        }

        private fun priority(type: SugarWearAlarmType): Int = SugarWearAlarmDefaults.priority(type)
    }
}
