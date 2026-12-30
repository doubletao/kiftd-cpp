package com.kiftd.app

import android.app.Application
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.AppDatabase
import com.kiftd.app.data.Downloader
import com.kiftd.app.data.PdfCacheManager
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.data.ReadProgressStore
import com.kiftd.app.data.SessionStore
import com.kiftd.app.data.SyncClient
import com.kiftd.app.util.CrashHandler
import com.kiftd.app.util.Logger

class KiftdApp : Application() {
    lateinit var session: SessionStore
        private set
    lateinit var api: ApiClient
        private set
    lateinit var progressStore: ProgressStore
        private set
    lateinit var readStore: ReadProgressStore
        private set
    lateinit var downloader: Downloader
        private set
    lateinit var pdfCache: PdfCacheManager
        private set
    lateinit var syncClient: SyncClient
        private set

    override fun onCreate() {
        super.onCreate()
        Logger.init(this)
        Thread.setDefaultUncaughtExceptionHandler(CrashHandler(this))
        session = SessionStore(this)
        api = ApiClient(session)
        val db = AppDatabase.get(this)
        progressStore = ProgressStore(db)
        readStore = ReadProgressStore(db)
        downloader = Downloader(api, db, this)
        pdfCache = PdfCacheManager(api, db, this)
        syncClient = SyncClient(api.http) { session.serverUrl }
        Logger.i(
            "App",
            "created server=${session.serverUrl.ifEmpty { "(unset)" }} session=${session.hasSession} " +
                "rememberPwd=${session.rememberPassword}"
        )
    }
}
