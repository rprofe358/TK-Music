package org.sonora.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaSessionCompat.QueueItem
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.session.MediaButtonReceiver
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.launch
import uniffi.sonora_mobile.PlaybackState
import uniffi.sonora_mobile.Status

/**
 * Mantiene viva la música con la app cerrada: notificación con controles, pantalla de bloqueo,
 * botones de audífonos y Bluetooth, foco de audio (pausa con llamadas) y pausa al desconectar
 * los audífonos. También es lo que ve Android Auto: la biblioteca para navegar (ver
 * [AutoBrowser]), la búsqueda por voz y la cola.
 */
class PlaybackService : MediaBrowserServiceCompat() {
    private val browser = AutoBrowser()
    /** Lo arrancó la app (no solo Android Auto al conectarse), así que puede ir en primer plano. */
    var started = false
        private set
    private var queueKey = ""
    private lateinit var media: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var focus: AudioFocusRequest? = null
    private var foreground = false
    private var resumeAfterFocus = false
    /**
     * La música se pausó por una llamada (normal, de WhatsApp o una videollamada) y vuelve a sonar
     * cuando termine. Algunos teléfonos le quitan el audio a la música del todo al contestar una
     * llamada normal, sin avisar cuando termina, así que se mira el estado del teléfono.
     */
    private var resumeAfterCall = false
    private val main = Handler(Looper.getMainLooper())
    /** Cuántas veces seguidas se vio el teléfono libre, para no volver a sonar en medio de la llamada. */
    private var quietChecks = 0
    private val callWatch = object : Runnable {
        override fun run() {
            if (!resumeAfterCall) return
            if (inCall()) {
                quietChecks = 0
            } else if (++quietChecks >= QUIET_CHECKS) {
                resumeAfterCall = false
                quietChecks = 0
                requestFocus()
                Store.engine.play()
                return
            }
            main.postDelayed(this, CALL_POLL_MS)
        }
    }
    private var artworkUrl: String? = null
    private var artwork: Bitmap? = null

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            // En el carro, una llamada pasa el Bluetooth de música a llamada y Android lo avisa
            // como si se hubiera desconectado: se pausa, pero vuelve al colgar.
            if (inCall()) pauseForCall() else Store.engine.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reproducción", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        media = MediaSessionCompat(this, Brand.name).apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = Store.engine.play()
                override fun onPause() = Store.engine.pause()
                override fun onStop() = Store.engine.pause()
                override fun onSkipToNext() = Store.engine.next()
                override fun onSkipToPrevious() = Store.engine.previous()
                override fun onSeekTo(pos: Long) = Store.engine.seek(pos.coerceAtLeast(0).toULong())
                override fun onSkipToQueueItem(id: Long) = Store.engine.jump(id.toUInt())
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    mediaId?.let { browser.play(it) }
                }
                override fun onPlayFromSearch(query: String?, extras: Bundle?) = browser.playSearch(query.orEmpty())

                // Durante una llamada (o mientras timbra) los botones del carro o de los audífonos
                // son para contestar y colgar, no para la música.
                override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
                    if (inCall() && isMediaKey(mediaButtonEvent)) return true
                    return super.onMediaButtonEvent(mediaButtonEvent)
                }
            })
            isActive = true
        }
        sessionToken = media.sessionToken
        ContextCompat.registerReceiver(
            this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        started = true
        if (intent?.action == ACTION_CLOSE) {
            Store.shutdown()
            return START_NOT_STICKY
        }
        // un botón de música que llega con una llamada en curso no se toca (ver onMediaButtonEvent)
        if (!(inCall() && isMediaKey(intent))) MediaButtonReceiver.handleIntent(media, intent)
        Store.state?.let { show(it, starting = true) } ?: showPlaceholder()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot =
        BrowserRoot(AutoBrowser.ROOT, Bundle().apply { putBoolean("android.media.browse.SEARCH_SUPPORTED", true) })

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        result.detach()
        Store.scope.launch { result.sendResult(browser.children(parentId).toMutableList()) }
    }

    override fun onSearch(query: String, extras: Bundle?, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        result.detach()
        Store.scope.launch { result.sendResult(browser.search(query).toMutableList()) }
    }

    /** Al quitar Sonora de las apps recientes, se cierra del todo. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Store.shutdown()
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacks(callWatch)
        unregisterReceiver(noisy)
        focus?.let { audioManager.abandonAudioFocusRequest(it) }
        media.isActive = false
        media.release()
        super.onDestroy()
    }

    private fun requestFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener { change ->
                val playing = Store.state?.status == Status.PLAYING || Store.state?.status == Status.LOADING
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        // otra app se quedó con el audio: se vuelve a pedir al reproducir
                        focus?.let { audioManager.abandonAudioFocusRequest(it) }
                        focus = null
                        if (inCall()) {
                            // una llamada normal en algunos teléfonos: vuelve al colgar
                            if (playing || resumeAfterFocus) pauseForCall() else Store.engine.pause()
                        } else {
                            resumeAfterFocus = false
                            Store.engine.pause()
                        }
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        // Un audio de WhatsApp, una nota de voz que se graba, el timbre y luego la
                        // llamada: cada uno quita el audio otra vez, ya con la música en pausa, así
                        // que no se olvida que estaba sonando.
                        resumeAfterFocus = resumeAfterFocus || playing
                        Store.engine.pause()
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        if (resumeAfterFocus) Store.engine.play()
                        resumeAfterFocus = false
                    }
                }
            }
            .build()
        focus = request
        audioManager.requestAudioFocus(request)
    }

    /** Si el teléfono está timbrando o en una llamada (normal, de WhatsApp o videollamada). */
    private fun inCall(): Boolean = when (audioManager.mode) {
        AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> true
        else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && audioManager.mode == AudioManager.MODE_CALL_SCREENING
    }

    /** Pausa la música por una llamada y la vuelve a poner cuando el teléfono quede libre. */
    private fun pauseForCall() {
        val playing = Store.state?.status == Status.PLAYING || Store.state?.status == Status.LOADING
        if (!(playing || resumeAfterFocus || resumeAfterCall)) return
        resumeAfterCall = true
        resumeAfterFocus = false
        Store.engine.pause()
        quietChecks = 0
        main.removeCallbacks(callWatch)
        main.postDelayed(callWatch, CALL_POLL_MS)
    }

    private fun isMediaKey(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_MEDIA_BUTTON) return false
        val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
        }
        return event != null
    }

    /** Android exige mostrar la notificación en cuanto arranca el servicio. */
    private fun showPlaceholder() {
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(Brand.name)
            .setSilent(true)
            .build()
        goForeground(notification)
    }

    private fun goForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(ID, notification)
        }
        foreground = true
    }

    fun show(state: PlaybackState, starting: Boolean = false) {
        val track = state.track
        if (track == null) {
            if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            started = false
            stopSelf()
            return
        }
        if (track.cover != artworkUrl) loadArtwork(track.cover)
        val playing = state.status == Status.PLAYING || state.status == Status.LOADING
        if (playing && !state.remote) requestFocus()
        // la música volvió a sonar por otra vía (la persona le dio play): ya no hay nada que reanudar
        if (playing && resumeAfterCall && !inCall()) {
            resumeAfterCall = false
            main.removeCallbacks(callWatch)
        }
        showQueue(state)

        media.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.artists)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, state.durationMs.toLong())
                .apply { artwork?.let { putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) } }
                .build(),
        )
        media.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO or
                        PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
                        PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH or PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM,
                )
                .setActiveQueueItemId(state.index.toLong())
                .setState(
                    if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    state.positionMs.toLong(),
                    if (state.status == Status.PLAYING) 1f else 0f,
                )
                .build(),
        )

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(track.title)
            .setContentText(if (state.remote) "En la sesión · ${track.artists}" else track.artists)
            .setLargeIcon(artwork)
            .setContentIntent(open)
            .setSilent(true)
            .setOngoing(playing)
            .setDeleteIntent(close)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_notification_previous, "Anterior", button(PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS))
            .addAction(
                if (playing) R.drawable.ic_notification_pause else R.drawable.ic_notification_play,
                if (playing) "Pausar" else "Reproducir",
                button(PlaybackStateCompat.ACTION_PLAY_PAUSE),
            )
            .addAction(R.drawable.ic_notification_next, "Siguiente", button(PlaybackStateCompat.ACTION_SKIP_TO_NEXT))
            .addAction(R.drawable.ic_notification_close, "Cerrar ${Brand.name}", close)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(media.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
                    .setShowCancelButton(true)
                    .setCancelButtonIntent(close),
            )
            .build()
        // Android exige pasar a primer plano en cuanto arranca el servicio, aunque esté en pausa.
        if (playing || starting) goForeground(notification)
        if (!playing) {
            // En pausa la notificación se puede quitar (y quitarla cierra Sonora).
            if (foreground) stopForeground(STOP_FOREGROUND_DETACH)
            foreground = false
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notification)
        }
    }

    private val close: PendingIntent
        get() = PendingIntent.getService(
            this, 1, Intent(this, PlaybackService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_IMMUTABLE,
        )

    /** La cola, para la pantalla del carro. Se vuelve a leer solo cuando cambia. */
    private fun showQueue(state: PlaybackState) {
        val key = "${state.provider}/${state.queueLength}/${state.track?.id}"
        if (key == queueKey) return
        queueKey = key
        val queue = runCatching { Store.engine.queue() }.getOrDefault(emptyList())
        media.setQueue(queue.mapIndexed { index, item -> QueueItem(AutoBrowser.describe(item), index.toLong()) })
        media.setQueueTitle("Cola")
    }

    private fun button(action: Long) = MediaButtonReceiver.buildMediaButtonPendingIntent(this, action)

    private fun loadArtwork(url: String?) {
        artworkUrl = url
        artwork = null
        if (url == null) return
        Store.scope.launch {
            val request = ImageRequest.Builder(this@PlaybackService).data(fixUrl(url)).allowHardware(false).build()
            val image = SingletonImageLoader.get(this@PlaybackService).execute(request).image ?: return@launch
            if (artworkUrl != url) return@launch
            artwork = image.toBitmap()
            Store.state?.let { show(it) }
        }
    }

    companion object {
        private const val CHANNEL = "playback"
        private const val ID = 1
        private const val ACTION_CLOSE = "org.sonora.mobile.CLOSE"
        /** Cada cuánto se mira si la llamada terminó. */
        private const val CALL_POLL_MS = 1000L
        /** Cuántas veces seguidas tiene que verse libre el teléfono para volver a poner la música. */
        private const val QUIET_CHECKS = 2
        var instance: PlaybackService? = null
            private set

        /** Arranca el servicio al empezar a sonar algo y lo mantiene al día. */
        fun update(context: Context, state: PlaybackState) {
            val running = instance
            val playing = state.track != null && (state.status == Status.PLAYING || state.status == Status.LOADING)
            if (running != null && (running.started || !playing)) {
                running.show(state)
                return
            }
            if (state.track != null && (state.status == Status.PLAYING || state.status == Status.LOADING)) {
                ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
            }
        }
    }
}

/** Algunos servicios dan direcciones sin esquema o http; Android prefiere https. */
fun fixUrl(url: String): String = when {
    // portadas de las canciones del teléfono: una ruta, que Coil abre como archivo
    url.startsWith("file://") -> url.removePrefix("file://")
    url.startsWith("//") -> "https:$url"
    url.startsWith("http://") -> "https://" + url.removePrefix("http://")
    else -> url
}
