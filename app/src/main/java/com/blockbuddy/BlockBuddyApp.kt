package com.blockbuddy

import android.app.Application
import com.blockbuddy.data.AdultBlocklist
import com.blockbuddy.data.BlockPolicyStore
import com.blockbuddy.engine.BlockEngine

class BlockBuddyApp : Application() {

    lateinit var adultBlocklist: AdultBlocklist
        private set

    lateinit var policyStore: BlockPolicyStore
        private set

    lateinit var blockEngine: BlockEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        adultBlocklist = try {
            assets.open("adult_domains.txt").use { AdultBlocklist.loadFromStream(it) }
        } catch (_: Exception) {
            AdultBlocklist()
        }
        policyStore = BlockPolicyStore(this, adultBlocklist)
        blockEngine = BlockEngine(adultBlocklist)
    }

    companion object {
        lateinit var instance: BlockBuddyApp
            private set
    }
}
