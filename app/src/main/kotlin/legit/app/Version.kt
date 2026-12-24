package legit.app

import legit.app.state.AppState
import java.util.Properties

/** This version of LéGit, which comes from `app/build.gradle.kts`. */
val appVersion: String by lazy {
    val properties = Properties()

    checkNotNull(AppState::class.java.getResourceAsStream("/version.properties")).use(properties::load)
    properties.getProperty("version")
}
