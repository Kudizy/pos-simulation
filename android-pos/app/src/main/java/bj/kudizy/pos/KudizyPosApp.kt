package bj.kudizy.pos

import android.app.Application

/** Holds the [AppContainer] for the whole process. */
class KudizyPosApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
