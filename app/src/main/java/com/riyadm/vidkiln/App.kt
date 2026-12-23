package com.riyadm.vidkiln

import android.app.Application
import com.riyadm.vidkiln.data.Prefs
import com.riyadm.vidkiln.data.Previews
import com.riyadm.vidkiln.data.Store
import com.riyadm.vidkiln.update.Updater

class App : Application() {
    lateinit var store: Store; private set
    lateinit var prefs: Prefs; private set
    lateinit var previews: Previews; private set
    val updater by lazy { Updater(this, prefs) }
    override fun onCreate() { super.onCreate(); store = Store(this); prefs = Prefs(this); previews = Previews(this) }
}
