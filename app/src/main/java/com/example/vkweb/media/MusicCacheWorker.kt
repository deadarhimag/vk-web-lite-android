package com.example.vkweb.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.vkweb.dev.DumpRecorder
import com.example.vkweb.diag.AppLog
import com.example.vkweb.diag.LogTag
import com.example.vkweb.media.MusicCacheRequests.Outcome
import com.example.vkweb.media.MusicCacheRequests.Request
import com.example.vkweb.settings.AppSettings
import com.example.vkweb.sync.AppVisibility
import com.example.vkweb.web.BlockedResponse
import com.example.vkweb.web.PageBridge
import com.example.vkweb.web.PageScripts
import com.example.vkweb.web.UrlPolicy
import com.example.vkweb.web.WebViewSetup

/**
 * Отдельная невидимая страница для кэша музыки (4.99.7): потоки треков, у которых адреса нет, ищутся не в странице
 * человека, а здесь. Окно открывает свою страницу музыки VK («Мои треки» или нужный плейлист) и по очереди «открывает»
 * треки в своём плеере — без звука; адрес из данных трека уходит в кэш ([MusicDownloadStarter]), трек
 * ставится на паузу, дальше следующий. Музыка, которую слушает человек, и его страница при этом не трогаются.
 *
 * Очередь управляемая: порциями по [GROUP] треков одной страницы; «Остановить кэширование» её очищает
 * ([MusicDownloadStarter.cancelQueued]); страница молчит дольше [SILENCE_MS] — оставшиеся в порции «не удалось», окно
 * перезагружается. Без работы [IDLE_MS] окно уничтожается. Всё — в главном потоке.
 */
object MusicCacheWorker {

    /** Где искать адрес принятого задания. */
    private class Job(val track: MusicTrack, val pageUrl: String, val request: Request, val recovery: MusicDownload? = null) {
        fun isCurrent() = MusicDownloadStarter.recoveryIsCurrent(request.cache, request.cancellation)
        var restartedDocument = false

        fun fail(stop: (Request) -> Boolean) {
            if (!stop(request)) request.finish(Outcome.FAILED, countFailure = true)
        }
    }

    private val epoch = MusicResolveEpoch()
    private val windowRecovery = com.example.vkweb.web.WindowRecoveryBudget()
    private var restoringWindow = false
    private val restoreWindow = Runnable { restoringWindow = false; pump() }

    private const val GROUP = 20
    private const val SILENCE_MS = 45_000L
    private const val PAGE_LOAD_MS = 40_000L
    /** Страница загрузилась — подождать, пока VK разложит список и плеер (как у фонового окна сообщений). */
    private const val PAGE_SETTLE_MS = 3_000L
    private const val IDLE_MS = 60_000L
    private const val WIDTH = 1080
    private const val HEIGHT = 2000

    /** Страница «Мои треки». */
    const val MY_PAGE = "https://m.vk.ru/audio"

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Job>()
    private val inFlight = LinkedHashMap<String, Job>()
    private var app: Context? = null
    private var view: WebView? = null
    private var bridge: PageBridge? = null
    private var pageScripts: PageScripts? = null

    @Volatile var diagnosticState: String = "окно кэша ещё не создавалось"
        private set

    private fun diagnose(stage: String) {
        diagnosticState = "этап=$stage, время=${System.currentTimeMillis()}, окно=${view != null}, готово=$pageReady, очередь=${queue.size}, поиск=${inFlight.size}"
        AppLog.d(LogTag.MEDIA, "кэш: диагностика", "состояние" to diagnosticState)
        bridge?.music("diagnostics", stage)
    }

    /** Применяется и к уже работающему окну при возврате из настроек. */
    fun refreshDiagnostics() {
        val page = view ?: return
        val context = app ?: return
        pageScripts?.setOptions(page, workerOptions(context))
    }

    private fun workerOptions(context: Context) = PageScripts.Options(
        hideAds = true, hideClips = true, collectDump = AppSettings(context).collectDump, cacheWorker = true,
    )
    private var loadedUrl: String? = null
    private var pageReady = false
    private val policy = UrlPolicy()

    private val silence = Runnable {
        diagnose("worker-silence")
        AppLog.w(LogTag.MEDIA, "кэш: страница кэша не ответила", "треков" to inFlight.size)
        val failed = inFlight.values.toList()
        inFlight.clear()
        epoch.invalidate()
        failJobs(failed)
        // Страница могла сбиться (перезагрузка, вход): следующая порция откроет её заново.
        loadedUrl = null
        pump()
    }
    private val pageTimeout = Runnable {
        diagnose("page-timeout")
        val url = loadedUrl
        AppLog.w(LogTag.MEDIA, "кэш: страница кэша не загрузилась")
        val stuck = queue.filter { it.pageUrl == url }
        queue.removeAll(stuck)
        failJobs(stuck)
        loadedUrl = null
        pump()
    }
    private val settle = Runnable {
        pageReady = true
        pump()
    }
    private val idle = Runnable { destroy() }

    init {
        MusicDownloadStarter.addCancelListener(::cancelAll)
    }

    /** Есть ли работа (для «Остановить кэширование» в меню). */
    val isBusy: Boolean get() = queue.isNotEmpty() || inFlight.isNotEmpty()

    /** Треков ждёт потока (для уведомления кэширования); читается и из других потоков. */
    @Volatile var pending: Int = 0
        private set

    private fun changed() {
        pending = queue.size + inFlight.size
        diagnosticState = "время=${System.currentTimeMillis()}, окно=${view != null}, готово=$pageReady, очередь=${queue.size}, поиск=${inFlight.size}"
        MusicDownloadStarter.notifyProgress()
    }

    /** Треки [tracks] со страницы [pageUrl] — найти потоки и сохранить в кэш. */
    internal fun enqueue(context: Context, tracks: List<Pair<MusicTrack, Request>>, pageUrl: String) {
        if (tracks.isEmpty()) return
        app = context.applicationContext
        tracks.forEach { (track, request) -> queue.addLast(Job(track, pageUrl, request)) }
        AppLog.i(LogTag.MEDIA, "кэш: в очередь страницы кэша", "треков" to tracks.size, "в очереди" to queue.size)
        MusicCacheService.ensureRunning(context)
        pump()
    }

    /** Повторный поиск остаётся частью того же задания, с теми же наблюдателями и поколениями. */
    internal fun recover(context: Context, download: MusicDownload, request: Request) {
        if (MusicDownloadStarter.cacheStopper(context)(request)) return
        app = context.applicationContext
        pruneInvalid()
        restartReads()
        val track = MusicTrack(download.id, download.title, download.artist, 0, download.coverUrl, album = download.album)
        queue.addFirst(Job(track, MusicRecovery.page(download.pageUrl), request, download))
        // A paused VK player may keep its expired manifest in memory. Recreate its document, not the visible page.
        loadedUrl = null
        pageReady = false
        MusicCacheService.ensureRunning(context)
        pump()
    }

    private fun restartReads() {
        handler.removeCallbacks(silence)
        epoch.invalidate()
        bridge?.music("resolveStop")
        val old = inFlight.values.toList()
        inFlight.clear()
        old.asReversed().forEach { queue.addFirst(it) }
    }

    private fun pruneInvalid(): Boolean {
        val stale = (queue + inFlight.values).filterNot { it.isCurrent() }.toSet()
        if (stale.isEmpty()) return false
        if (inFlight.values.any { it in stale }) restartReads()
        queue.removeAll(stale)
        stale.forEach { it.request.finish(Outcome.CANCELLED) }
        changed()
        return true
    }

    /** «Остановить кэширование»: очередь и порция в работе снимаются. */
    private fun cancelAll() {
        // Callback выполняется позже смены поколения. Новая просьба уже может стоять в очереди.
        if (!pruneInvalid()) return
        if (!isBusy) {
            handler.removeCallbacks(restoreWindow)
            restoringWindow = false
        }
        AppLog.i(LogTag.MEDIA, "кэш: очередь страницы кэша остановлена")
        pump()
    }

    private fun pump() {
        pruneInvalid()
        changed()
        if (restoringWindow) return
        if (inFlight.isNotEmpty()) return
        val context = app ?: return
        val stop = MusicDownloadStarter.cacheStopper(context)
        val next = nextEligible(stop)
        if (next == null) {
            changed()
            scheduleIdle()
            return
        }
        handler.removeCallbacks(idle)
        val page = ensureView() ?: return
        refreshDiagnostics()
        page.resumeTimers()
        if (loadedUrl != next.pageUrl) {
            load(page, next.pageUrl)
            return
        }
        if (!pageReady) return
        val group = ArrayList<Job>()
        while (group.size < GROUP && nextEligible(stop)?.pageUrl == next.pageUrl) group += queue.removeFirst()
        if (group.isEmpty()) {
            handler.post { pump() }
            return
        }
        group.forEach { inFlight[it.track.id] = it }
        changed()
        AppLog.d(LogTag.MEDIA, "кэш: страница кэша ищет потоки", "треков" to group.size, "осталось" to queue.size)
        diagnose("resolve-batch")
        val operation = epoch.start(group.map { it.track.id })
        bridge?.resolveMusic(group.map { it.track.id }, operation, group.filter { it.recovery != null }.map { it.track.id })
        handler.removeCallbacks(silence)
        handler.postDelayed(silence, SILENCE_MS)
    }

    private fun nextEligible(stop: (Request) -> Boolean): Job? {
        while (true) {
            val job = queue.firstOrNull() ?: return null
            if (!stop(job.request)) return job
            queue.removeFirst()
        }
    }

    /** Сеть или настройки изменились во время поиска порции. */
    fun recheckQueue() {
        val context = app ?: return
        pruneIneligibleReads(MusicDownloadStarter.cacheStopper(context))
        pump()
    }

    private fun pruneIneligibleReads(stop: (Request) -> Boolean): Boolean {
        if (!inFlight.values.removeAll { stop(it.request) }) return false
        restartReads()
        return true
    }

    private fun failJobs(failed: List<Job>) {
        val context = app ?: return
        val stop = MusicDownloadStarter.cacheStopper(context)
        failed.forEach { it.fail(stop) }
    }

    /** Потоки от страницы кэша: найденные — в кэш, без потока — «не удалось». */
    private fun onStreams(streams: MusicStreams) {
        val context = app ?: return
        if (!streams.byPlay || streams.operation != epoch.token) return
        val starter = MusicDownloadStarter(context)
        val stop = MusicDownloadStarter.cacheStopper(context)
        var accepted = false
        streams.sources.forEach { (id, source) ->
            if (epoch.take(streams.operation, id)) inFlight.remove(id)?.let { job ->
                accepted = true
                if (!job.isCurrent()) job.request.finish(Outcome.CANCELLED)
                else {
                    val download = job.recovery?.copy(
                        url = source.url, streamExpiresAt = source.expiresAt, streamObservedAt = source.observedAt,
                    ) ?: MusicDownload.of(job.track, source.url, job.pageUrl, source.expiresAt, source.observedAt)
                    starter.cache(download, job.request)
                }
            }
        }
        streams.missing.forEach { id ->
            if (epoch.take(streams.operation, id)) {
                accepted = true
                inFlight.remove(id)?.fail(stop)
            }
        }
        if (!accepted) return
        changed()
        handler.removeCallbacks(silence)
        if (pruneIneligibleReads(stop) || inFlight.isEmpty()) pump()
        else handler.postDelayed(silence, SILENCE_MS)
    }

    private fun load(page: WebView, url: String) {
        loadedUrl = url
        pageReady = false
        handler.removeCallbacks(settle)
        handler.removeCallbacks(pageTimeout)
        handler.postDelayed(pageTimeout, PAGE_LOAD_MS)
        AppLog.d(LogTag.MEDIA, "кэш: страница кэша открывает список")
        page.loadUrl(url)
    }

    private fun pageLoaded(url: String?) {
        val target = loadedUrl ?: return
        val loaded = url?.let(Uri::parse) ?: return
        if (!policy.isPageHost(loaded.host)) return
        diagnose("page-loaded")
        handler.removeCallbacks(pageTimeout)
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, PAGE_SETTLE_MS)
        if (loaded.path != Uri.parse(target).path) AppLog.d(LogTag.MEDIA, "кэш: страница кэша открылась по другому адресу")
    }

    private fun scheduleIdle() {
        handler.removeCallbacks(idle)
        if (view != null) handler.postDelayed(idle, IDLE_MS)
    }

    private fun ensureView(): WebView? {
        view?.let { return it }
        val context = app ?: return null
        return try {
            build(context).also { check(view === it) { "Cache WebView invalidated during setup" } }
        } catch (e: Exception) {
            AppLog.e(LogTag.MEDIA, "кэш: страницу кэша не создать", e)
            bridge?.dispose(); bridge = null; pageScripts = null
            val broken = view; view = null
            runCatching { broken?.destroy() }
            AppVisibility.cacheRunning = false
            loadedUrl = null; pageReady = false
            val delay = if (isBusy) windowRecovery.nextDelay(android.os.SystemClock.elapsedRealtime()) else null
            if (delay != null) {
                restoringWindow = true
                handler.removeCallbacks(restoreWindow)
                handler.postDelayed(restoreWindow, delay)
            } else {
                val failed = (queue + inFlight.values).toList()
                queue.clear(); inFlight.clear(); epoch.invalidate()
                failJobs(failed)
            }
            changed()
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun build(context: Context): WebView {
        val page = WebView(context)
        view = page // Retain it for cleanup even if setup throws before build() returns.
        val settings = AppSettings(context)
        WebViewSetup.configure(page, settings.hideDeviceInfo)
        val scripts = PageScripts(context, policy)
        scripts.install(page, workerOptions(context))
        pageScripts = scripts
        // Свой мост: состояние плеера и списки этой страницы приложению не нужны — только потоки.
        val channel = PageBridge(onMediaState = {}, quiet = true)
        channel.onRaw(DumpRecorder.TYPE) { record ->
            if (settings.collectDump) DumpRecorder.get(context).appendRaw(record, "кэш музыки")
        }
        channel.on(MusicStreams.TYPE, { MusicStreams.fromJson(it) }, ::onStreams)
        bridge = channel
        channel.install(page)
        page.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (!request.isForMainFrame) return
                AppLog.w(LogTag.MEDIA, "кэш: ошибка загрузки страницы", "код" to error.errorCode)
                diagnose("page-network-error")
            }

            override fun onRenderProcessGone(dead: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                if (view !== dead) {
                    channel.dispose()
                    runCatching { dead.destroy() }
                    return true
                }
                AppLog.w(LogTag.MEDIA, "кэш: процесс WebView завершён", "авария" to detail.didCrash())
                pageScripts = null
                handler.removeCallbacks(silence)
                handler.removeCallbacks(pageTimeout)
                handler.removeCallbacks(settle)
                val interrupted = inFlight.values.toList()
                inFlight.clear()
                epoch.invalidate()
                interrupted.asReversed().forEach { queue.addFirst(it) }
                bridge?.dispose()
                bridge = null
                view = null
                loadedUrl = null
                pageReady = false
                AppVisibility.cacheRunning = false
                (dead.parent as? android.view.ViewGroup)?.removeView(dead)
                dead.destroy()
                pruneInvalid()
                val delay = if (isBusy) windowRecovery.nextDelay(android.os.SystemClock.elapsedRealtime()) else null
                if (delay != null) {
                    restoringWindow = true
                    handler.removeCallbacks(restoreWindow)
                    handler.postDelayed(restoreWindow, delay)
                    AppLog.i(LogTag.MEDIA, "кэш: окно восстановится автоматически", "задержка мс" to delay)
                } else if (isBusy) {
                    val failed = queue.toList()
                    queue.clear()
                    failJobs(failed)
                    AppLog.w(LogTag.MEDIA, "кэш: повторные сбои окна, автоматическое восстановление остановлено")
                }
                changed()
                return true
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host
                // Картинки и счётчики окну кэша не нужны — меньше трафика.
                if (policy.isBlockedResource(host, request.url.path) || host.orEmpty().endsWith("vkuserphoto.ru")) {
                    return BlockedResponse.of(request)
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !policy.isPageHost(request.url.host)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                pageReady = false
                val repeated = inFlight.values.filter { it.restartedDocument }
                repeated.forEach { inFlight.remove(it.track.id) }
                inFlight.values.forEach { it.restartedDocument = true }
                restartReads()
                failJobs(repeated)
                handler.removeCallbacks(settle)
                handler.removeCallbacks(pageTimeout)
                handler.postDelayed(pageTimeout, PAGE_LOAD_MS)
                diagnose("page-started")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                scripts.onPageFinished(view, url)
                pageLoaded(url)
            }
        }
        page.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY),
        )
        page.layout(0, 0, WIDTH, HEIGHT)
        page.onResume()
        page.resumeTimers()
        AppVisibility.cacheRunning = true
        AppLog.i(LogTag.MEDIA, "кэш: страница кэша открыта")
        return page
    }

    private fun destroy() {
        if (isBusy) return
        val page = view ?: return
        view = null
        pageScripts = null
        bridge?.dispose()
        bridge = null
        loadedUrl = null
        pageReady = false
        handler.removeCallbacks(settle)
        handler.removeCallbacks(pageTimeout)
        AppVisibility.cacheRunning = false
        runCatching {
            page.stopLoading()
            page.destroy()
        }
        diagnose("closed")
        AppLog.i(LogTag.MEDIA, "кэш: страница кэша закрыта")
    }
}
