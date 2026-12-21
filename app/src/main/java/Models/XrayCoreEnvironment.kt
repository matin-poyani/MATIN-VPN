package Models

import android.content.Context
import android.util.Log
import go.Seq
import libv2ray.Libv2ray

/** Extracts and initializes the bundled Xray runtime files required by the native core. */
object XrayCoreEnvironment {
    @Volatile
    private var initialized = false

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return

        val appContext = context.applicationContext
        val filesPath = appContext.filesDir.absolutePath
        Seq.setContext(appContext)
        Libv2ray.initCoreEnv(filesPath, filesPath)
        Log.i("VPN_DIAG", "Xray runtime initialized: ${Libv2ray.checkVersionX()}")
        initialized = true
    }
}
