package com.zuoti.app

import android.app.Application
import com.zuoti.app.data.PracticeRepository
import com.zuoti.app.data.ZuotiDatabase
import com.zuoti.app.transfer.JsonTransfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ZuotiApplication : Application() {
    private val database by lazy { ZuotiDatabase.open(this) }
    val repository by lazy { PracticeRepository(database) }
    val transfer by lazy { JsonTransfer(database) }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        Analytics.initialize(this)
        appScope.launch { repository.monitorExamDeadlines() }
    }
}
