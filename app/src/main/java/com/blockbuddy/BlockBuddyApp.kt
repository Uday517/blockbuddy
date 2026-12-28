package com.blockbuddy

import android.app.Application
import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.data.BlockPolicyStore
import com.blockbuddy.data.StatsTracker
import com.blockbuddy.engine.BlockEngine
import com.blockbuddy.service.LocalMuseHttpServer

class BlockBuddyApp : Application() {

    lateinit var adultBlocklist: AdultBlocklist
        private set

    lateinit var policyStore: BlockPolicyStore
        private set

    lateinit var blockEngine: BlockEngine
        private set

    lateinit var statsTracker: StatsTracker
        private set

    lateinit var localMuseHttpServer: LocalMuseHttpServer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        adultBlocklist = try {
            assets.open("adult_domains.txt").use { AdultBlocklist.loadFromStream(it) }
        } catch (_: Exception) {
            AdultBlocklist()
        }
        statsTracker = StatsTracker()
        policyStore = BlockPolicyStore(this, adultBlocklist)
        blockEngine = BlockEngine(adultBlocklist)
        localMuseHttpServer = LocalMuseHttpServer(this)

        if (policyStore.currentSnapshot().museConfig.localApiEnabled) {
            localMuseHttpServer.start()
        }
    }

    companion object {
        lateinit var instance: BlockBuddyApp
            private set
    }
}
