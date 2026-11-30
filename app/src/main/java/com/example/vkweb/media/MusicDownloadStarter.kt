package com.example.vkweb.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.example.vkweb.Background
import com.example.vkweb.config.SafeUrls
import com.example.vkweb.diag.AppLog
import com.example.vkweb.diag.LogTag
import com.example.vkweb.media.MusicCacheRequests.Outcome
import com.example.vkweb.media.MusicCacheRequests.Request
import com.example.vkweb.offline.NetworkMonitor
import com.example.vkweb.settings.AppSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Кэш музыки: трек скачивается, при необходимости перекодируется в mp3, получает ID3-теги и ложится в папку приложения
 * — `VkWebLite/Music` ([MusicCache], 4.99). Оттуда его играет приложение; папку можно открыть из приложения.
 *
 * Итог сохранения поступает наблюдателям общего задания, в том числе после обновления адреса.
 *
 * Источник — mp3 или HLS (сегменты скачиваются [HlsPlaylistDownloader]); всё, что не mp3, перекодируется FFmpeg
 * (только в 64-битном процессе: опубликованные библиотеки — arm64-v8a и x86_64).
 *
 * Треки качаются по одному, в порядке просьб; «Остановить кэширование» ([cancelQueued]) снимает с очереди всё, что ещё
 * не начато. Хранится только контекст приложения — экран не удерживается, пока идёт загрузка.
 */
class MusicDownloadStarter(context: Context) {
    private val app: Context = context.applicationContext

    internal fun cache(download: MusicDownload, request: Request) {
        val id = download.id
        val generation = request.cache
        val cancelGeneration = request.cancellation
        if (id != request.id || !download.ok || SafeUrls.audio(download.url).isEmpty()) {
            request.finish(Outcome.FAILED, countFailure = true)
            return
        }
        val expiresAt = download.streamExpiresAt
        QUEUED.incrementAndGet()
        notifyProgress()
        CACHE.execute {
            val temp = TempFiles()
            var recovery: MusicDownload? = null
            try {
                if (cacheStopper(app)(request)) return@execute
                val now = System.currentTimeMillis()
                if (!StreamLifetime.isFresh(expiresAt, now) || REJECTED.contains(id, download.url, download.streamObservedAt))
                    throw MusicRecovery.Expired()
                val fetched = ReadRetry.run({ recoveryIsCurrent(generation, cancelGeneration) }, { temp.deleteAll() }) {
                    fetchMp3(download, temp)
                }
                if (!publishToCache(download, fetched, generation, cancelGeneration)) throw IllegalStateException("Could not publish MP3 to music cache")
                SAVED.incrementAndGet()
                request.finish(Outcome.SAVED)
                AppLog.i(LogTag.MEDIA, "трек сохранён в кэш", "номер" to id, "источник" to fetched.source, "просьба" to request.manualRequest)
            } catch (error: Throwable) {
                if (error is VirtualMachineError) throw error
                if (error is MusicRecovery.HttpFailure && MusicRecovery.shouldRefresh(error, 0))
                    REJECTED.record(id, download.url, System.currentTimeMillis())
                if (error is ReadRetry.Cancelled || !recoveryIsCurrent(generation, cancelGeneration)) {
                    request.finish(Outcome.CANCELLED)
                } else if (MusicRecovery.shouldRefresh(error, download.refreshAttempt)) {
                    recovery = download.copy(url = "", streamExpiresAt = 0, refreshAttempt = 1)
                    AppLog.i(LogTag.MEDIA, "кэш: автоматически обновляем адрес трека", "номер" to id,
                        "HTTP" to (error as? MusicRecovery.HttpFailure)?.status)
                } else {
                    if (error is Mp3Unavailable) MP3_UNAVAILABLE.set(true)
                    request.finish(Outcome.FAILED, countFailure = true)
                    AppLog.w(LogTag.MEDIA, "трек не сохранён в кэш", "номер" to id,
                        "ошибка" to error.javaClass.simpleName, "причина" to (error as? DashAudioPlan.Failure)?.reason)
                }
            } finally {
                temp.deleteAll()
                fun release() {
                    if (QUEUED.decrementAndGet() == 0 && MusicCacheWorker.pending == 0) SAVED.set(0)
                    notifyProgress()
                }
                val retry = recovery
                if (retry == null) release() else MAIN.post {
                    try {
                        MusicCacheWorker.recover(app, retry, request)
                    } catch (error: Exception) {
                        request.finish(Outcome.FAILED, countFailure = true)
                        AppLog.w(LogTag.MEDIA, "кэш: обновление адреса не запущено", "ошибка" to error.javaClass.simpleName)
                    } finally { release() }
                }
            }
        }
    }

    /** Удалить трек из кэша. */
    fun remove(trackId: String, done: (Boolean) -> Unit) {
        CACHE.execute {
            val ok = MusicCache.remove(trackId)
            MAIN.post { done(ok) }
        }
    }

    /** Очередь кэша: сколько ждёт и сколько сохранено с тех пор, как она начала заполняться. */
    data class Progress(val queued: Int, val saved: Int)

    // ------------------------------------------------------------ получение mp3

    /** Скачанное аудио в mp3 (без своих тегов) и обложка; [source] — для журнала: «mp3» или «перекодировано». */
    private class Fetched(val audio: File, val artwork: ByteArray?, val source: String)

    /** Не mp3 и собрать mp3 на этом устройстве нельзя. */
    private class Mp3Unavailable : IllegalStateException("MP3 conversion is unavailable for this process ABI")

    /** Временные файлы и папки одной задачи: удаляются вместе в конце. */
    private class TempFiles {
        private val files = ArrayList<File>()
        fun <T : File> add(file: T): T = file.also { files += it }
        fun deleteAll() = files.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun fetchMp3(download: MusicDownload, temp: TempFiles): Fetched {
        val artwork = downloadArtwork(download.coverUrl)
        val connection = openConnection(download.url) { SafeUrls.audio(it) }
        val transfer = try {
            val direct = temp.add(File.createTempFile(TEMP_PREFIX, ".bin", app.cacheDir))
            HlsPlaylistDownloader { url, range -> openConnection(url, range) { SafeUrls.audio(it) } }
                .saveResponse(connection, direct, app.cacheDir, allowHls = true)
                .also { it.temporaryDirectory?.let(temp::add) }
        } finally {
            connection.disconnect()
        }
        if (!transfer.isHls && Id3Tag.fileLooksLikeMp3(transfer.playlistOrAudio)) {
            return Fetched(transfer.playlistOrAudio, artwork, "mp3")
        }
        if (!canConvert()) throw Mp3Unavailable()
        val converted = temp.add(File.createTempFile(TEMP_PREFIX, ".mp3", app.cacheDir))
        if (!convertToMp3(transfer.playlistOrAudio, converted)) throw IllegalStateException("MP3 conversion failed")
        return Fetched(converted, artwork, if (transfer.format == "DASH") "DASH → mp3" else if (transfer.isHls) "HLS → mp3" else "перекодировано в mp3")
    }

    /** mp3 с тегами — в хранилище (через `.part`); false — кэш очистили во время загрузки. */
    private fun publishToCache(download: MusicDownload, fetched: Fetched, generation: Long, cancellation: Long): Boolean {
        val part = MusicCache.temporaryFileFor(app, download.id)
        val current = { recoveryIsCurrent(generation, cancellation) }
        return MusicCachePublication.stage(part, current, { out ->
            fetched.audio.inputStream().buffered().use {
                Id3Tag.writeTagged(it, out, download.title, download.artist, download.album, fetched.artwork)
            }
        }) {
            MusicCache.publish(app, download.id, download.artist to download.title, part, generation, current)
        }
    }

    /** Код FFmpeg — только в 64-битном процессе (ABI процесса, а не устройства: 32-битный процесс на 64-битном телефоне). */
    private fun canConvert(): Boolean = android.os.Process.is64Bit()

    private fun convertToMp3(input: File, output: File): Boolean {
        val finished = CountDownLatch(1)
        val successful = AtomicBoolean(false)
        val session = try {
            FFmpegKit.executeWithArgumentsAsync(
                arrayOf(
                    "-y", "-protocol_whitelist", "file,crypto,data", "-i", input.absolutePath,
                    "-map", "0:a:0", "-vn", "-codec:a", "libmp3lame", "-q:a", "2",
                    // Свой тег пишет приложение (Id3Tag): у FFmpeg — ни ID3v2, ни ID3v1.
                    "-id3v2_version", "0", "-write_id3v1", "0",
                    output.absolutePath,
                ),
            ) { result ->
                successful.set(ReturnCode.isSuccess(result.returnCode))
                finished.countDown()
            }
        } catch (error: LinkageError) {
            // Библиотеки FFmpeg нет для этого ABI.
            throw Mp3Unavailable().apply { initCause(error) }
        }
        if (!finished.await(CONVERSION_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            FFmpegKit.cancel(session.sessionId)
            return false
        }
        return successful.get() && output.isFile && output.length() > 0L
    }

    // ------------------------------------------------------------ сеть

    private fun openConnection(initialUrl: String, byteRange: LongRange? = null, allow: (String?) -> String): HttpURLConnection {
        var current = allow(initialUrl)
        repeat(MAX_REDIRECTS + 1) {
            if (current.isEmpty()) throw IllegalArgumentException("Untrusted media URL")
            val host = URI(current).host.orEmpty()
            val cooldown = NETWORK_COOLDOWN.remaining(host, System.currentTimeMillis())
            if (cooldown > 0) throw MusicRecovery.HttpFailure(429, (cooldown / 1000 + 1).toString())
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(app))
            connection.setRequestProperty("Accept", "*/*")
            byteRange?.let { connection.setRequestProperty("Range", "bytes=${it.first}-${it.last}") }
            val status = try { connection.responseCode } catch (error: Exception) { connection.disconnect(); throw error }
            if (status in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                current = if (location.isNullOrBlank()) "" else allow(URI(current).resolve(location).toString())
            } else if (status in 200..299) {
                return connection
            } else {
                val retryAfter = connection.getHeaderField("Retry-After")
                if (ReadRetry.retryableStatus(status)) NETWORK_COOLDOWN.record(host, retryAfter, System.currentTimeMillis())
                connection.disconnect()
                throw MusicRecovery.HttpFailure(status, retryAfter)
            }
        }
        throw IllegalStateException("Too many media redirects")
    }

    private fun downloadArtwork(url: String): ByteArray? {
        val safeUrl = SafeUrls.image(url).takeIf { it.isNotEmpty() } ?: return null
        var connection: HttpURLConnection? = null
        return try {
            val imageConnection = openConnection(safeUrl) { SafeUrls.image(it) }
            connection = imageConnection
            if (imageConnection.contentLengthLong > MAX_COVER_BYTES) return null
            val bytes = imageConnection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_COVER_BYTES) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / MAX_COVER_SIDE)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            try {
                ByteArrayOutputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) null else out.toByteArray()
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    // ------------------------------------------------------------

    companion object {
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 5
        private const val MAX_COVER_BYTES = 4 * 1024 * 1024
        private const val MAX_COVER_SIDE = 512
        private const val CONVERSION_TIMEOUT_MS = 10 * 60 * 1000L
        private const val TEMP_PREFIX = "vk-music-"

        private val MAIN = Handler(Looper.getMainLooper())
        /** Кэш — по одному треку, с низким приоритетом. */
        private val CACHE = Background.serial("music-cache", Thread.MIN_PRIORITY)
        private val REJECTED = MusicRecovery.RejectedSources()
        private val NETWORK_COOLDOWN = RetryAfterGate()
        private val CANCELLED = AtomicLong()
        private val QUEUED = AtomicInteger()
        private val MP3_UNAVAILABLE = AtomicBoolean(false)
        private val prepared = AtomicBoolean(false)

        private val SAVED = AtomicInteger()

        private val progressListeners = java.util.concurrent.CopyOnWriteArraySet<(Progress) -> Unit>()
        private val cancelListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        /** Очередь: треки кэша и треки, для которых страница кэша ещё ищет поток ([MusicCacheWorker.pending]). */
        fun progress() = Progress(QUEUED.get() + MusicCacheWorker.pending, SAVED.get())

        /** Очередь изменилась — в главном потоке ([MusicCacheService]: уведомление). */
        fun addProgressListener(listener: (Progress) -> Unit) { progressListeners += listener }
        fun removeProgressListener(listener: (Progress) -> Unit) { progressListeners -= listener }

        /** «Остановить кэширование» (из меню или уведомления) — в главном потоке: экран снимает свои части списка. */
        fun addCancelListener(listener: () -> Unit) { cancelListeners += listener }
        fun removeCancelListener(listener: () -> Unit) { cancelListeners -= listener }

        /** Очередь изменилась (и у страницы кэша): слушателям — в главном потоке. */
        fun notifyProgress() {
            if (progressListeners.isEmpty()) return
            MAIN.post {
                val state = progress()
                progressListeners.forEach { it(state) }
            }
        }

        /** Треки в очереди кэша или в работе. */
        val queued: Int get() = QUEUED.get()

        /** Была ли неудача из-за 32-битного процесса (mp3 не собрать) — для итога просьбы. */
        fun takeMp3Unavailable(): Boolean = MP3_UNAVAILABLE.getAndSet(false)

        /** Перечитать папку музыки (файлы могли удалить по USB или другим приложением): в фоне. */
        fun refresh(context: Context) {
            val app = context.applicationContext
            CACHE.execute { if (MusicCache.isReady) runCatching { MusicCache.rescan(app) } }
        }

        /** «Остановить кэширование»: всё, что ещё не начато, снимается с очереди (идущая загрузка доделывается). */
        fun recoveryIsCurrent(cache: Long, cancellation: Long): Boolean = MusicRecovery.isCurrent(
            cache, cancellation, MusicCache.currentGeneration(), CANCELLED.get(),
        )
        fun cancellationGeneration(): Long = CANCELLED.get()

        /** Сеть и настройки читаются один раз на проход очереди. */
        internal fun cacheStopper(context: Context): (Request) -> Boolean {
            val settings = AppSettings(context)
            val selection = settings.cacheMusic
            val myMusic = settings.cacheMyMusic
            val online = NetworkMonitor.isOnline(context)
            return { request ->
                when {
                    !recoveryIsCurrent(request.cache, request.cancellation) -> {
                        request.finish(Outcome.CANCELLED)
                        true
                    }
                    MusicCache.isCached(request.id) -> {
                        request.finish(Outcome.ALREADY)
                        true
                    }
                    else -> request.stopIfIneligible(selection, myMusic, online)
                }
            }
        }

        fun cancelQueued() {
            CANCELLED.incrementAndGet()
            MAIN.post { cancelListeners.forEach { it() } }
        }

        /**
         * При запуске процесса, в фоне: папка музыки — в список кэша ([MusicCache.warmUp], с переносом файлов прежних
         * версий); временные файлы прошлых запусков — удалить.
         */
        fun prepare(context: Context) {
            if (!prepared.compareAndSet(false, true)) return
            val app = context.applicationContext
            CACHE.execute {
                app.cacheDir.listFiles()?.filter { it.name.startsWith(TEMP_PREFIX) || it.name.startsWith("vk-hls-") || it.name.startsWith("vk-attachment-") }
                    ?.forEach { runCatching { it.deleteRecursively() } }
                runCatching { MusicCache.warmUp(app) }
                    .onFailure { AppLog.w(LogTag.MEDIA, "кэш музыки не прочитан", "ошибка" to it.javaClass.simpleName) }
                AppLog.i(LogTag.MEDIA, "кэш музыки", "треков" to MusicCache.count(), "байт" to MusicCache.sizeBytes())
            }
        }

    }
}
