package app.signown

import android.app.Application
import app.signown.data.ClerkAuth

class SignOwnApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ClerkAuth.initialize(this)
    }
}
