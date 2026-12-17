package com.kiftd.app

import android.app.Application
import com.kiftd.app.data.ApiClient
import com.kiftd.app.data.AppDatabase
import com.kiftd.app.data.ProgressStore
import com.kiftd.app.data.SessionStore

class KiftdApp : Application() {
    lateinit var session: SessionStore
        private set
    lateinit var api: ApiClient
        private set
    lateinit var progressStore: ProgressStore
        private set

    override fun onCreate() {
        super.onCreate()
        session = SessionStore(this)
        api = ApiClient(session)
        progressStore = ProgressStore(AppDatabase.get(this))
    }
}
